package io.github.glassesapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View

/**
 * The Move button beside the phone screen. Tap it once and the whole view (screen, buttons and keyboard) sticks
 * to your cursor: turn your head to carry it where you want it, then tap again (anywhere) to put it down there.
 */
class MovePad(context: Context, private val widthPx: Int, private val heightPx: Int) : View(context) {
    /** True while the view is being carried (the button reads "Drop"). */
    var moving = false
        set(value) { field = value; invalidate() }
    var hover = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var flash = false
        set(value) { field = value; invalidate() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val r = RectF()
    private val path = Path()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(widthPx, heightPx)

    /** Whether ([x], [y]) (view pixels) is on the button. */
    fun contains(x: Float, y: Float) = x >= 0 && y >= 0 && x < widthPx && y < heightPx

    override fun onDraw(canvas: Canvas) {
        r.set(3f, 3f, width - 3f, height - 3f)
        fill.color = when {
            flash -> 0xFFFFFFFF.toInt()
            moving -> 0xFF1E6B45.toInt()
            hover -> 0xFF2E6A7A.toInt()
            else -> 0xFF14202A.toInt()
        }
        canvas.drawRoundRect(r, 12f, 12f, fill)
        edge.color = if (moving) 0xFF69F0AE.toInt() else if (hover) 0xFFFFFFFF.toInt() else ACCENT
        canvas.drawRoundRect(r, 12f, 12f, edge)
        val ink = if (flash) 0xFF101010.toInt() else if (moving || hover) 0xFFFFFFFF.toInt() else ACCENT
        icon.color = ink
        label.color = ink

        // A four-way arrow.
        val cx = width / 2f
        val cy = height * 0.40f
        val a = minOf(width, height) * 0.26f
        val h = a * 0.32f
        icon.strokeWidth = a * 0.16f
        icon.style = Paint.Style.STROKE
        canvas.drawLine(cx - a, cy, cx + a, cy, icon)
        canvas.drawLine(cx, cy - a, cx, cy + a, icon)
        icon.style = Paint.Style.FILL
        fun head(tx: Float, ty: Float, dx: Float, dy: Float) {
            path.reset()
            path.moveTo(tx, ty)
            path.lineTo(tx - dx * h - dy * h, ty - dy * h - dx * h)
            path.lineTo(tx - dx * h + dy * h, ty - dy * h + dx * h)
            path.close()
            canvas.drawPath(path, icon)
        }
        head(cx + a, cy, 1f, 0f); head(cx - a, cy, -1f, 0f); head(cx, cy + a, 0f, 1f); head(cx, cy - a, 0f, -1f)

        Fonts.text(label, height * 0.17f, isBold = true, most = 1.2f)
        canvas.drawText(if (moving) "Drop" else "Move", cx, height * 0.88f, label)
    }

    private companion object { const val ACCENT = 0xFF4DD0E1.toInt() }
}
