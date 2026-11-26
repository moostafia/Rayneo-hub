package io.github.phoneapp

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
import android.view.accessibility.AccessibilityWindowInfo
import io.github.xrlink.protocol.Link

/**
 * Carries out what the glasses send: taps and scrolls as touch gestures on the screen, typing into the focused
 * text box, and Back / Home / Recents. Also reports the focused text box (so the glasses can open their keyboard
 * and show what is typed). Switched on by the user in Settings > Accessibility > Phone App input.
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
        blackout.off()
        super.onDestroy()
    }

    // ---- pocket mode ----

    /** The black sheet over the phone's screen (see [Blackout]); it says when it was lifted by taps on the phone. */
    private val blackout = Blackout(this) { byTaps -> blackoutListener?.invoke(false, byTaps) }.also { b -> b.trackpad = { what, dx, dy -> trackpadListener?.invoke(what, dx, dy) } }

    /** Puts the sheet up or takes it down. False when it couldn't be put up. */
    fun blackout(on: Boolean): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { blackout(on) }; return true }
        return if (on) blackout.on().also { ok -> if (ok) blackoutListener?.invoke(true, false) } else { blackout.off(); true }
    }

    val isBlackedOut: Boolean get() = blackout.isOn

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
        if (pressNavButton(x.toInt(), y.toInt())) return@post
        val path = Path().apply { moveTo(x, y) }
        // Every tap goes to the log: where it landed, what the phone has there, and whether the phone took it.
        // That is how a tap that "does nothing" or "lands in the wrong place" gets found.
        val what = "tap at ${x.toInt()},${y.toInt()} (${(u * 100).toInt()}% across, ${(v * 100).toInt()}% down), ${describeAt(x.toInt(), y.toInt())}"
        dispatch(GestureDescription.StrokeDescription(path, 0, TAP_MS),
            onDone = { Log.i(TAG, "$what: done") },
            onCancel = { Log.w(TAG, "$what: REFUSED or cancelled by the phone") })
    }

    // What is under (x, y), for the log: the front-most window there and its innermost tappable thing.
    private fun describeAt(x: Int, y: Int): String = runCatching {
        val r = Rect()
        val window = windows.filter { it.getBoundsInScreen(r); r.contains(x, y) }.maxByOrNull { it.layer }
            ?: return@runCatching "no window there"
        val node = window.root?.let { buttonAt(it, x, y, 0) }
        val label = (node?.text ?: node?.contentDescription ?: node?.viewIdResourceName?.substringAfter('/') ?: "").toString().take(40)
        "in window '${window.title ?: ""}', " + if (node == null) "nothing tappable there" else "on '$label'"
    }.getOrDefault("?")

    /*
     * The navigation bar (Back, Home, Recents) ignores touches made by an accessibility service on Samsung phones,
     * so a tap that lands on one of its buttons presses that button directly instead: Back / Home / Recents as the
     * system actions, anything else there (the keyboard switcher, a rotate button) as a click on the button.
     */
    private fun pressNavButton(x: Int, y: Int): Boolean {
        val screen = (getSystemService(WINDOW_SERVICE) as WindowManager).currentWindowMetrics.bounds
        val all = runCatching { windows }.getOrNull() ?: return false
        val r = Rect()
        for (w in all) {
            if (w.type != AccessibilityWindowInfo.TYPE_SYSTEM) continue
            w.getBoundsInScreen(r)
            if (!r.contains(x, y)) continue
            // The navigation bar: named so, or a system strip along the bottom (or a side, in landscape).
            val title = w.title?.toString().orEmpty()
            val strip = (r.bottom >= screen.bottom - 2 && r.height() < screen.height() / 4) ||
                ((r.left <= screen.left + 2 || r.right >= screen.right - 2) && r.width() < screen.width() / 4 && r.height() > screen.height() / 2)
            if (!title.contains("navigation", ignoreCase = true) && !strip) continue
            val root = w.root ?: continue
            val node = buttonAt(root, x, y, 0)
            val id = node?.viewIdResourceName.orEmpty().substringAfter('/').lowercase()
            val desc = (node?.contentDescription ?: node?.text ?: "").toString().lowercase()
            val global = when {
                id == "back" || id.startsWith("back_") || desc.startsWith("back") -> GLOBAL_ACTION_BACK
                id == "home" || id.startsWith("home_") || desc.startsWith("home") -> GLOBAL_ACTION_HOME
                "recent" in id || "recent" in desc || "overview" in desc -> GLOBAL_ACTION_RECENTS
                else -> 0
            }
            val ok = when {
                global != 0 -> performGlobalAction(global)
                node != null -> node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                else -> false
            }
            Log.i(TAG, "tap on the navigation bar ('$title' at $x,$y): button '${desc.ifEmpty { id }}' -> " +
                (if (global != 0) "system action" else "click") + if (ok) "" else " FAILED")
            return ok
        }
        return false
    }

    // The innermost clickable thing under (x, y).
    private fun buttonAt(node: AccessibilityNodeInfo, x: Int, y: Int, depth: Int): AccessibilityNodeInfo? {
        if (depth > 20 || !node.isVisibleToUser) return null
        val r = Rect()
        node.getBoundsInScreen(r)
        if (!r.contains(x, y)) return null
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            buttonAt(child, x, y, depth + 1)?.let { return it }
        }
        return node.takeIf { it.isClickable || it.isLongClickable }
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
        // In pocket mode the black sheet would swallow the gesture: it steps aside for the gesture's length and a
        // little over (a scroll comes in pieces that follow on). The first time, the window manager gets a moment
        // to take the change before the gesture is played.
        val changed = blackout.aside(s.duration + ASIDE_EXTRA_MS)
        if (changed) { main.postDelayed({ play(s, onDone, onCancel) }, ASIDE_SETTLE_MS); return }
        play(s, onDone, onCancel)
    }

    private fun play(s: GestureDescription.StrokeDescription, onDone: () -> Unit, onCancel: () -> Unit) {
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
        Log.i(TAG, "voice: tapping number $number ('${m.label.take(40)}')")
        tap((m.left + m.right) / 2f, (m.top + m.bottom) / 2f)
        return true
    }

    /**
     * A quick full swipe across the screen, the finger moving [dx] / [dy] (-1, 0 or 1) from the middle: left (-1, 0)
     * goes to the next home screen page, like flicking a finger from right to left.
     */
    fun swipe(dx: Int, dy: Int) = main.post {
        val bounds = (getSystemService(WINDOW_SERVICE) as WindowManager).currentWindowMetrics.bounds
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val path = Path().apply {
            moveTo(w / 2 - dx * w * 0.35f, h / 2 - dy * h * 0.25f)
            lineTo(w / 2 + dx * w * 0.35f, h / 2 + dy * h * 0.25f)
        }
        dispatch(GestureDescription.StrokeDescription(path, 0, 200))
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
        private const val ASIDE_EXTRA_MS = 400L   // the sheet lets touches through this long after a gesture should have ended
        private const val ASIDE_SETTLE_MS = 40L   // the window manager's moment to take the change before the gesture plays
        private const val MIN_MARK_PX = 24
        private const val ROW_PX = 48

        /** Called when what is on screen changed (to renumber the tap targets). Set by [MirrorService]. */
        @Volatile var screenChanged: (() -> Unit)? = null

        /** Called with (editable, caret, text) when the focused text box changes. Set by [MirrorService]. */
        @Volatile var fieldListener: ((Boolean, Int, String) -> Unit)? = null

        /** Called with (on, liftedByTaps) when pocket mode goes on or off. Set by [MirrorService]. */
        @Volatile var blackoutListener: ((Boolean, Boolean) -> Unit)? = null
        /** The dark screen used as a trackpad (see [Blackout.trackpad]). Set by [MirrorService]. */
        @Volatile var trackpadListener: ((Int, Float, Float) -> Unit)? = null

        /** The running service, or null while it is switched off in Accessibility settings. */
        @Volatile var instance: InputService? = null
            private set
    }
}
