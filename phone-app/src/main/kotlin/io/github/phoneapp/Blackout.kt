package io.github.phoneapp

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import io.github.xrlink.protocol.ViewLink
import kotlin.math.hypot

/**
 * Pocket mode: a see-through sheet over the phone's whole screen, bars and all, that eats every touch, with the
 * screen turned down as far as Android lets an app turn it (its lowest brightness). The glasses go on seeing
 * what is under it, and the phone goes on working. Taps sent from the glasses have to reach the screen too, so
 * the sheet steps aside ([aside]) for the moments a gesture is being played.
 *
 * Why not black? Everything an app draws goes into the screen capture the glasses watch, a black sheet included;
 * and a "secure" window, which capture leaves out, is drawn as black in the capture instead. Brightness is the one
 * thing that doesn't go into the capture.
 *
 * Three two-finger taps in a row on the sheet lift it (a bump in a pocket is one finger, or a long press).
 *
 * The dark screen is also a trackpad for the glasses (one finger slides an arrow, a dab taps), switched on and off
 * by a double tap on it; the sheet says "Trackpad on" / "Trackpad off" for a moment. Off, a finger on the screen
 * does nothing at all, which is the point of a pocket.
 *
 * The window is the accessibility service's (TYPE_ACCESSIBILITY_OVERLAY sits above the system bars and needs no
 * further permission), so this only works while Phone App input is on.
 */
class Blackout(private val service: AccessibilityService, private val onLifted: (byTaps: Boolean) -> Unit) {
    /**
     * The dark screen as a trackpad: (what, dx, dy) with what one of [io.github.xrlink.protocol.ViewLink]'s
     * TRACKPAD_ kinds and dx, dy as fractions of the screen (a move), for the glasses to move an arrow by and tap with.
     */
    @Volatile var trackpad: ((Int, Float, Float) -> Unit)? = null
    /** The trackpad is on (a double tap on the sheet switches it); kept for the life of the app. */
    val trackpadOn: Boolean get() = Companion.mode == MODE_PAD
    private val wm by lazy { service.getSystemService(WindowManager::class.java) }  // lazily: this is made before the service is attached
    private val main = Handler(Looper.getMainLooper())
    private var sheet: Sheet? = null
    private var params: WindowManager.LayoutParams? = null
    private var asideUntil = 0L

    val isOn: Boolean get() = sheet != null

    fun on(): Boolean {
        if (sheet != null) return true
        val v = Sheet(service)
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or        // the phone must not sleep: the glasses are using it
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or     // keys and typing go on underneath
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
            PixelFormat.TRANSLUCENT)
        p.gravity = Gravity.TOP or Gravity.START
        p.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF  // the screen as dark as it goes
        p.buttonBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        p.title = "Phone App pocket mode"
        try {
            wm.addView(v, p)
        } catch (e: Exception) {
            Log.w(TAG, "pocket mode: the sheet couldn't be put up: $e")
            return false
        }
        sheet = v
        params = p
        Log.i(TAG, "pocket mode on: the screen as dark as it goes and deaf to touches (three two-finger taps lift it); touch mode " + Companion.mode)
        trackpad?.invoke(ViewLink.TRACKPAD_MODE, Companion.mode.toFloat(), 0f)
        return true
    }

    fun off(byTaps: Boolean = false) {
        val v = sheet ?: return
        sheet = null
        params = null
        main.removeCallbacks(stepBack)
        runCatching { wm.removeView(v) }
        Log.i(TAG, "pocket mode off" + if (byTaps) " (three two-finger taps)" else "")
        onLifted(byTaps)
    }

    /**
     * Lets touches through for the next [ms] milliseconds (a gesture from the glasses is about to be played; the
     * sheet would otherwise swallow it). Stretches an earlier call rather than cutting it short. Returns true when
     * the sheet had to change, so the caller gives the window manager a moment before playing.
     */
    fun aside(ms: Long): Boolean {
        val p = params ?: return false
        val v = sheet ?: return false
        val until = SystemClock.uptimeMillis() + ms
        if (until > asideUntil) asideUntil = until
        main.removeCallbacks(stepBack)
        main.postDelayed(stepBack, asideUntil - SystemClock.uptimeMillis())
        if (p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0) return false
        p.flags = p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        runCatching { wm.updateViewLayout(v, p) }
        return true
    }

    private val stepBack = Runnable {
        val p = params ?: return@Runnable
        val v = sheet ?: return@Runnable
        if (SystemClock.uptimeMillis() < asideUntil) return@Runnable
        if (p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0) return@Runnable
        p.flags = p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        runCatching { wm.updateViewLayout(v, p) }
    }

    /** The sheet: see-through, with a faint hint for a moment after a two-finger tap, counting them. */
    private inner class Sheet(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2A2A2A.toInt(); textSize = 40f; textAlign = Paint.Align.CENTER }
        private var hintUntil = 0L
        private var taps = 0
        private var lastTapAt = 0L
        private var downAt = 0L
        private var mostPointers = 0
        private var downX = 0f
        private var downY = 0f
        private var moved = false
        private var lastX = 0f
        private var lastY = 0f
        private var lastDabAt = 0L     // one-finger quick taps, counted in runs: one taps, two switch the trackpad, four look-and-tap
        private var dabs = 0
        private var word = ""          // "Trackpad on" / "Trackpad off", shown for a moment
        private val wordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF9E9E9E.toInt(); textSize = 52f; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
        // A run of dabs has ended (no further one came in time): what it was.
        private val dab = Runnable {
            val n = dabs
            dabs = 0
            when {
                n == 1 -> if (Companion.mode != MODE_OFF) trackpad?.invoke(ViewLink.TRACKPAD_TAP, 0f, 0f)  // a tap: at the arrow, or where the wearer looks
                n == 2 -> switchMode(if (Companion.mode == MODE_PAD) MODE_OFF else MODE_PAD)
                n >= 4 -> switchMode(if (Companion.mode == MODE_CLICK) MODE_OFF else MODE_CLICK)
            }  // three: nothing (a miscount either way)
        }
        // Finger moves come at the touch panel's rate (up to 240 a second): they are summed and sent at most
        // sixty times a second, one small message instead of four.
        private var moveDx = 0f
        private var moveDy = 0f
        private var moveQueued = false
        private val flushMove = Runnable {
            moveQueued = false
            if (moveDx != 0f || moveDy != 0f) { trackpad?.invoke(ViewLink.TRACKPAD_MOVE, moveDx, moveDy); moveDx = 0f; moveDy = 0f }
        }

        init { setBackgroundColor(Color.TRANSPARENT) }

        private fun switchMode(to: Int) {
            Companion.mode = to
            word = when (to) { MODE_PAD -> "Trackpad on"; MODE_CLICK -> "Look & tap on"; else -> "Touch off" }
            hintUntil = SystemClock.uptimeMillis() + 1500
            invalidate()
            Log.i(TAG, "pocket mode: " + when (to) { MODE_PAD -> "trackpad (slide moves the arrow, a dab taps)"; MODE_CLICK -> "look and tap (a dab taps where the glasses' cursor is)"; else -> "touches ignored" })
            trackpad?.invoke(ViewLink.TRACKPAD_MODE, to.toFloat(), 0f)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            // While the sheet is standing aside, a touch that reaches it anyway is a gesture played from the
            // glasses, not a finger: it is nobody's tap and nobody's slide.
            if (SystemClock.uptimeMillis() < asideUntil) return true
            val pad = Companion.mode == MODE_PAD
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downAt = e.eventTime; mostPointers = 1; moved = false
                    downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
                    if (pad) trackpad?.invoke(ViewLink.TRACKPAD_DOWN, 0f, 0f)
                }
                MotionEvent.ACTION_POINTER_DOWN -> mostPointers = maxOf(mostPointers, e.pointerCount)
                MotionEvent.ACTION_MOVE -> {
                    if (hypot(e.x - downX, e.y - downY) > 60f) moved = true
                    // One finger sliding: the arrow on the glasses follows.
                    if (pad && mostPointers == 1 && width > 0 && height > 0) {
                        moveDx += (e.x - lastX) / width
                        moveDy += (e.y - lastY) / height
                        if (!moveQueued) { moveQueued = true; postDelayed(flushMove, 16) }
                    }
                    lastX = e.x; lastY = e.y
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(flushMove); flushMove.run()  // the last of the slide goes before the lift
                    val quick = e.eventTime - downAt < 350
                    if (e.actionMasked == MotionEvent.ACTION_UP && mostPointers == 2 && quick && !moved) {
                        taps = if (e.eventTime - lastTapAt < 1200) taps + 1 else 1
                        lastTapAt = e.eventTime
                        hintUntil = e.eventTime + 900
                        word = ""
                        invalidate()
                        if (taps >= 3) { taps = 0; off(byTaps = true); return true }
                    } else if (mostPointers == 1 && quick && !moved && e.actionMasked == MotionEvent.ACTION_UP) {
                        // One finger, a quick dab. Two of them close together switch the trackpad; one alone is a
                        // tap where the arrow is, sent once it is clear no second dab is coming.
                        removeCallbacks(dab)
                        dabs = if (e.eventTime - lastDabAt < DOUBLE_DAB_MS) dabs + 1 else 1
                        lastDabAt = e.eventTime
                        postDelayed(dab, DOUBLE_DAB_MS)
                    }
                    // Anything else (a bump, a slide) is nothing: a bump between two-finger taps shouldn't spoil them.
                    if (pad) trackpad?.invoke(ViewLink.TRACKPAD_UP, 0f, 0f)
                }
            }
            return true  // everything is swallowed
        }

        override fun onDraw(canvas: Canvas) {
            if (SystemClock.uptimeMillis() > hintUntil) { word = ""; return }
            if (word.isNotEmpty()) canvas.drawText(word, width / 2f, height / 2f, wordPaint)
            else {
                val dots = "● ".repeat(taps).trim() + " ○ ".repeat(3 - taps).trimEnd()
                canvas.drawText(dots, width / 2f, height / 2f, paint)
            }
            postInvalidateDelayed(hintUntil - SystemClock.uptimeMillis() + 20)
        }
    }

    companion object {
        private const val TAG = "XrLink"
        /** Two one-finger dabs this close together switch the trackpad (a lone dab waits this long to be a tap). */
        private const val DOUBLE_DAB_MS = 320L
        /** What a finger on the dark screen does: nothing, a trackpad for the glasses' arrow, or look-and-tap (a dab taps where the glasses' cursor is). */
        const val MODE_OFF = 0
        const val MODE_PAD = 1
        const val MODE_CLICK = 2
        @Volatile var mode = MODE_PAD
    }
}
