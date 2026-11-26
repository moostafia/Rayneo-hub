package io.github.xrlink.phone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import io.github.xrlink.protocol.Link

/**
 * Carries out what the glasses send: taps and scrolls as touch gestures on the screen, typing into the focused
 * text box, and Back / Home / Recents. Also reports the focused text box (so the glasses can open their keyboard
 * and show what is typed). Switched on by the user in Settings > Accessibility > XR Link input.
 *
 * Positions arrive as 0..1 across and down the screen, so they work whatever the video size.
 */
class InputService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        instance = this
        Log.i(TAG, "input service on")
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    // ---- the focused text box, for the glasses' keyboard ----

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED, AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> reportField()
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) screenChanged?.invoke()
    }

    private var lastReport = ""

    private fun reportField() {
        val l = fieldListener ?: return
        val node = focusedField()
        val editable = node?.isEditable == true
        val text = if (editable) fieldText(node!!) else ""
        val caret = if (editable) node!!.textSelectionEnd.takeIf { it >= 0 } ?: text.length else 0
        val key = "$editable|$caret|$text"
        if (key == lastReport) return
        lastReport = key
        l(editable, caret, text)
    }

    private fun focusedField(): AccessibilityNodeInfo? =
        runCatching { rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()

    // The box's real text: not its hint, and dots for passwords.
    private fun fieldText(node: AccessibilityNodeInfo): String {
        val text = node.text?.toString() ?: return ""
        if (node.isShowingHintText) return ""
        return if (node.isPassword) "•".repeat(text.length) else text
    }

    // ---- touches ----

    fun tap(u: Float, v: Float) = main.post {
        val (x, y) = toScreen(u, v)
        val path = Path().apply { moveTo(x, y) }
        dispatch(GestureDescription.StrokeDescription(path, 0, TAP_MS))
    }

    /*
     * Scrolling follows the finger on the glasses live: the stroke is sent in short pieces, each continuing the last
     * (Android cancels a gesture if a new one starts before it finishes, so the next piece waits for the previous
     * one and takes all movement since). The finger lifts at the end, so a quick swipe still flings.
     */
    private var stroke: GestureDescription.StrokeDescription? = null
    private var strokeBusy = false
    private var strokeAt = floatArrayOf(0f, 0f)
    private var strokeTarget = floatArrayOf(0f, 0f)
    private var strokeEnding = false

    fun dragStart(u: Float, v: Float) = main.post {
        val (x, y) = toScreen(u, v)
        strokeAt = floatArrayOf(x, y)
        strokeTarget = floatArrayOf(x, y)
        strokeEnding = false
        stroke = null
        strokeBusy = false
        sendPiece()
    }

    fun dragMove(u: Float, v: Float) = main.post {
        val (x, y) = toScreen(u, v)
        strokeTarget = floatArrayOf(x, y)
        if (!strokeBusy) sendPiece()
    }

    fun dragEnd(u: Float, v: Float) = main.post {
        val (x, y) = toScreen(u, v)
        strokeTarget = floatArrayOf(x, y)
        strokeEnding = true
        if (!strokeBusy) sendPiece()
    }

    private fun sendPiece() {
        val from = strokeAt
        val to = strokeTarget
        val path = Path().apply { moveTo(from[0], from[1]); lineTo(to[0], to[1]) }
        val last = strokeEnding
        val previous = stroke
        val piece = try {
            if (previous == null) GestureDescription.StrokeDescription(path, 0, PIECE_MS, !last)
            else previous.continueStroke(path, 0, PIECE_MS, !last)
        } catch (e: Exception) { Log.w(TAG, "scroll piece: $e"); stroke = null; return }
        stroke = if (last) null else piece
        strokeAt = to.copyOf()
        strokeBusy = true
        val done = {
            strokeBusy = false
            val moved = strokeTarget[0] != strokeAt[0] || strokeTarget[1] != strokeAt[1]
            if (stroke != null && (moved || strokeEnding)) sendPiece()
        }
        dispatch(piece, onDone = done, onCancel = { strokeBusy = false; stroke = null })
    }

    private fun dispatch(s: GestureDescription.StrokeDescription, onDone: () -> Unit = {}, onCancel: () -> Unit = {}) {
        val gesture = GestureDescription.Builder().addStroke(s).build()
        val ok = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription) { onDone() }
            override fun onCancelled(g: GestureDescription) { onCancel() }
        }, main)
        if (!ok) onCancel()
    }

    // 0..1 positions to screen pixels of the current rotation.
    private fun toScreen(u: Float, v: Float): Pair<Float, Float> {
        val bounds: Rect = (getSystemService(WINDOW_SERVICE) as WindowManager).currentWindowMetrics.bounds
        val x = (u.coerceIn(0f, 1f) * bounds.width()).coerceIn(0f, bounds.width() - 1f)
        val y = (v.coerceIn(0f, 1f) * bounds.height()).coerceIn(0f, bounds.height() - 1f)
        return x to y
    }

    // ---- typing ----

    /** Inserts [text] at the caret (replacing a selection) in the focused text box. */
    fun typeText(text: String) = main.post {
        val node = focusedField()?.takeIf { it.isEditable } ?: run { Log.i(TAG, "typing: no text box focused"); return@post }
        val current = fieldText(node).takeIf { !node.isPassword } ?: (node.text?.toString() ?: "")
        val start = node.textSelectionStart.takeIf { it in 0..current.length } ?: current.length
        val end = node.textSelectionEnd.takeIf { it in start..current.length } ?: start
        setText(node, current.substring(0, start) + text + current.substring(end), start + text.length)
    }

    fun key(key: Int) = main.post {
        val node = focusedField()?.takeIf { it.isEditable } ?: return@post
        when (key) {
            Link.KEY_BACKSPACE -> {
                val current = node.text?.toString()?.takeIf { !node.isShowingHintText } ?: ""
                val start = node.textSelectionStart.takeIf { it in 0..current.length } ?: current.length
                val end = node.textSelectionEnd.takeIf { it in start..current.length } ?: start
                when {
                    end > start -> setText(node, current.removeRange(start, end), start)
                    start > 0 -> setText(node, current.removeRange(start - 1, start), start - 1)
                }
            }
            // The text box's "done / send / search" action, as the keyboard's Enter key would trigger.
            Link.KEY_ENTER -> {
                val ok = node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                if (!ok) typeText("\n")
            }
        }
    }

    private fun setText(node: AccessibilityNodeInfo, text: String, caret: Int) {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) { Log.w(TAG, "this text box refused typing"); return }
        val sel = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, caret)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, caret)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
        reportField()
    }

    // ---- numbered tap targets, for voice tapping ----

    /** A tappable thing on screen: its number and its box as 0..1 of the screen (left, top, right, bottom). */
    class Mark(val number: Int, val left: Float, val top: Float, val right: Float, val bottom: Float, val label: String)

    /** The current numbered targets (from the last [findMarks]); tapping a number taps the middle of its box. */
    @Volatile var marks: List<Mark> = emptyList()
        private set

    /**
     * Numbers every tappable thing on screen (buttons, links, app icons, text boxes), top to bottom, left to right.
     * Main thread.
     */
    fun findMarks(): List<Mark> {
        val bounds = (getSystemService(WINDOW_SERVICE) as WindowManager).currentWindowMetrics.bounds
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val found = ArrayList<Pair<Rect, String>>()
        val seen = HashSet<String>()
        val roots = runCatching { windows.mapNotNull { it.root } }.getOrDefault(emptyList()).ifEmpty { listOfNotNull(rootInActiveWindow) }
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40 || found.size >= MAX_MARKS * 2) return
            if (!node.isVisibleToUser) return
            if (node.isClickable || node.isLongClickable || node.isEditable || node.isCheckable) {
                val r = Rect()
                node.getBoundsInScreen(r)
                r.intersect(0, 0, bounds.width(), bounds.height())
                val key = r.flattenToString()
                if (r.width() >= MIN_MARK_PX && r.height() >= MIN_MARK_PX && seen.add(key)) {
                    val label = (node.text ?: node.contentDescription ?: node.viewIdResourceName?.substringAfter('/') ?: "").toString()
                    found += r to label
                }
            }
            for (i in 0 until node.childCount) visit(node.getChild(i), depth + 1)
        }
        roots.forEach { visit(it, 0) }
        // Reading order: rows of similar height first, then left to right.
        val ordered = found.sortedWith(compareBy({ it.first.top / ROW_PX }, { it.first.left })).take(MAX_MARKS)
        marks = ordered.mapIndexed { i, (r, label) -> Mark(i + 1, r.left / w, r.top / h, r.right / w, r.bottom / h, label) }
        return marks
    }

    /** Taps the middle of target [number]; false when there is no such number. */
    fun tapMark(number: Int): Boolean {
        val m = marks.firstOrNull { it.number == number } ?: return false
        tap((m.left + m.right) / 2f, (m.top + m.bottom) / 2f)
        return true
    }

    /** A quick swipe to scroll the screen down (content moves up) or up. */
    fun scroll(down: Boolean) = main.post {
        val bounds = (getSystemService(WINDOW_SERVICE) as WindowManager).currentWindowMetrics.bounds
        val x = bounds.width() / 2f
        val (y0, y1) = if (down) bounds.height() * 0.7f to bounds.height() * 0.3f else bounds.height() * 0.3f to bounds.height() * 0.7f
        dispatch(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y0); lineTo(x, y1) }, 0, 250))
    }

    fun global(action: Int) = main.post {
        performGlobalAction(when (action) {
            Link.GLOBAL_HOME -> GLOBAL_ACTION_HOME
            Link.GLOBAL_RECENTS -> GLOBAL_ACTION_RECENTS
            else -> GLOBAL_ACTION_BACK
        })
    }

    companion object {
        private const val TAG = "XrLink"
        private const val TAP_MS = 40L
        private const val PIECE_MS = 16L
        private const val MAX_MARKS = 60
        private const val MIN_MARK_PX = 24
        private const val ROW_PX = 48

        /** Called when what is on screen changed (to renumber the tap targets). Set by [MirrorService]. */
        @Volatile var screenChanged: (() -> Unit)? = null

        /** Called with (editable, caret, text) when the focused text box changes. Set by [MirrorService]. */
        @Volatile var fieldListener: ((Boolean, Int, String) -> Unit)? = null

        /** The running service, or null while it is switched off in Accessibility settings. */
        @Volatile var instance: InputService? = null
            private set
    }
}
