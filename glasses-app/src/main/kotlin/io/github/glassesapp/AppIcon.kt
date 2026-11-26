package io.github.glassesapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/**
 * One of the three app icons: Phone, A Eye, Menu. Each sits above its window on the bubble and is the whole
 * of the app while the window is closed. Tap it (or pinch, or say its word) and the window opens underneath or
 * closes; two-finger tap it (or say "move") and it is picked up with its window, riding with your gaze until the
 * next tap puts it down. Where it is put is remembered.
 */
class AppIcon(context: Context, private val kind: Int, private val sizePx: Int) : View(context) {
    /** The window is open. */
    var open = false
        set(value) { if (field != value) { field = value; invalidate() } }
    /** Being carried (the label says Drop). */
    var carried = false
        set(value) { if (field != value) { field = value; invalidate() } }
    /** The phone: connected (the dot in the corner). */
    var connected = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var hover = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var flash = false
        set(value) { field = value; invalidate() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val r = RectF()
    private val path = Path()

    val label: String get() = when (kind) { PHONE -> "Phone"; EYE -> "A Eye"; EXPLORER -> "Explorer"; APPS -> "Apps"; HUB -> "Hub"; else -> "Menu" }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(sizePx, sizePx)

    override fun onDraw(canvas: Canvas) {
        r.set(3f, 3f, width - 3f, height - 3f)
        fill.color = when {
            flash -> AiButtons.WHITE
            carried -> 0xFF7A5A1E.toInt()
            open -> 0xFF1E6B45.toInt()
            hover -> 0xFF2E6A7A.toInt()
            else -> AiButtons.BACKGROUND
        }
        canvas.drawRoundRect(r, 12f, 12f, fill)
        edge.color = when {
            carried -> AiButtons.YELLOW
            open -> AiButtons.GREEN
            hover -> AiButtons.WHITE
            else -> AiButtons.ACCENT
        }
        canvas.drawRoundRect(r, 12f, 12f, edge)
        val colour = if (flash) 0xFF101010.toInt() else if (open || hover || carried) AiButtons.WHITE else AiButtons.ACCENT
        val w = r.width()
        val cx = r.centerX()
        val cy = r.top + w * 0.4f
        ink.color = colour
        if (carried) {
            // Arrows out from the middle: it goes where you look.
            ink.style = Paint.Style.STROKE
            val a = w * 0.22f
            for ((dx, dy) in listOf(1f to 0f, -1f to 0f, 0f to 1f, 0f to -1f)) {
                canvas.drawLine(cx, cy, cx + dx * a, cy + dy * a, ink)
                val hx = cx + dx * a; val hy = cy + dy * a
                canvas.drawLine(hx, hy, hx - dx * a * 0.35f + dy * a * 0.3f, hy - dy * a * 0.35f + dx * a * 0.3f, ink)
                canvas.drawLine(hx, hy, hx - dx * a * 0.35f - dy * a * 0.3f, hy - dy * a * 0.35f - dx * a * 0.3f, ink)
            }
        } else when (kind) {
            PHONE -> {
                ink.style = Paint.Style.STROKE
                val pw = w * 0.26f; val ph = w * 0.46f
                canvas.drawRoundRect(cx - pw / 2, cy - ph / 2, cx + pw / 2, cy + ph / 2, 5f, 5f, ink)
                canvas.drawLine(cx - pw * 0.2f, cy + ph / 2 - 7f, cx + pw * 0.2f, cy + ph / 2 - 7f, ink)
            }
            EYE -> {
                ink.style = Paint.Style.STROKE
                val ew = w * 0.3f; val eh = w * 0.17f
                path.reset()
                path.moveTo(cx - ew, cy)
                path.quadTo(cx, cy - eh * 2, cx + ew, cy)
                path.quadTo(cx, cy + eh * 2, cx - ew, cy)
                canvas.drawPath(path, ink)
                ink.style = Paint.Style.FILL
                canvas.drawCircle(cx, cy, eh * 0.75f, ink)
            }
            APPS -> {
                // Four rounded squares: a grid of apps.
                ink.style = Paint.Style.FILL
                val s = w * 0.17f; val g = w * 0.05f
                for (ix in 0..1) for (iy in 0..1) {
                    val lx = cx - s - g / 2 + ix * (s + g)
                    val ty = cy - s - g / 2 + iy * (s + g)
                    canvas.drawRoundRect(lx, ty, lx + s, ty + s, 3f, 3f, ink)
                }
            }
            HUB -> {
                // Three windows side by side, the middle one nearest: the phone's apps around you.
                ink.style = Paint.Style.STROKE
                val ww = w * 0.17f; val wh = w * 0.3f; val g = w * 0.04f
                for (i in -1..1) {
                    val lx = cx + i * (ww + g) - ww / 2
                    val drop = if (i == 0) 0f else w * 0.035f
                    canvas.drawRoundRect(lx, cy - wh / 2 + drop, lx + ww, cy + wh / 2 - drop, 4f, 4f, ink)
                }
            }
            EXPLORER -> {
                // A gauge: an arc with a needle, violet-tinged.
                ink.style = Paint.Style.STROKE
                val gr = w * 0.26f
                r.set(cx - gr, cy - gr * 0.7f, cx + gr, cy + gr * 1.3f)
                canvas.drawArc(r, 160f, 220f, false, ink)
                val a = Math.toRadians(250.0)
                canvas.drawLine(cx, cy + gr * 0.3f, cx + (gr * 0.75f * Math.cos(a)).toFloat(), cy + gr * 0.3f + (gr * 0.75f * Math.sin(a)).toFloat(), ink)
                ink.style = Paint.Style.FILL
                canvas.drawCircle(cx, cy + gr * 0.3f, 4f, ink)
            }
            else -> {
                val knobs = floatArrayOf(-0.1f, 0.13f, -0.02f)
                for (i in 0..2) {
                    val yy = r.top + w * (0.22f + 0.13f * i)
                    ink.style = Paint.Style.STROKE
                    canvas.drawLine(cx - w * 0.22f, yy, cx + w * 0.22f, yy, ink)
                    ink.style = Paint.Style.FILL
                    canvas.drawCircle(cx + w * knobs[i], yy, 4f, ink)
                }
            }
        }
        text.color = colour
        Fonts.text(text, w * 0.19f, isBold = true, most = 1.2f)
        canvas.drawText(if (carried) "Drop" else label, cx, r.bottom - w * 0.1f, text)
        if (kind == PHONE && connected && !carried) {
            fill.color = AiButtons.GREEN
            canvas.drawCircle(r.right - 11f, r.top + 11f, 5f, fill)
        }
    }

    companion object {
        const val PHONE = 0
        const val EYE = 1
        const val DISPLAY = 2
        const val EXPLORER = 3
        const val APPS = 4
        const val HUB = 5
    }
}
