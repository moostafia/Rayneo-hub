package io.github.glassesapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/**
 * One of the two bars that fence in your head-turning space: an upright line with "bar" under it. Put both where
 * you like (two taps pick one up, as with the app icons). Close together they are off. Apart, each shows an
 * arrow pointing in at the space between them: turn your head inside it and everything stays where it is; turn
 * past a bar and the whole view is drawn along with you, that bar staying at the middle of your sight, so the
 * view is never left behind as you walk about. Turn back and it stays where it was drawn to.
 */
class BarView(context: Context, private val flat: Boolean = false) : View(context) {
    /**
     * 0: off (the pair is close together). Upright bars: 1 is the left bar of the pair (its arrow points right),
     * -1 the right one. Flat bars (the top and bottom pair): 1 is the top bar (its arrow points down), -1 the bottom.
     */
    var arrow = 0
        set(value) { if (field != value) { field = value; invalidate() } }
    /** The view is being drawn along past this bar right now. */
    var pulling = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var carried = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var hover = false
        set(value) { if (field != value) { field = value; invalidate() } }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val path = Path()

    val widthPx get() = if (flat) FLAT_W else W
    private val heightPx get() = if (flat) FLAT_H else H

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(widthPx, heightPx)

    override fun onDraw(canvas: Canvas) {
        if (flat) { drawFlat(canvas); return }
        val colour = when {
            carried -> AiButtons.YELLOW
            pulling -> AiButtons.GREEN
            hover -> AiButtons.WHITE
            arrow != 0 -> AiButtons.ACCENT
            else -> AiButtons.GREY
        }
        val cx = W / 2f
        // A dark plate behind, so the line reads against a bright room (never black: black is see-through).
        paint.style = Paint.Style.FILL
        paint.color = AiButtons.BACKGROUND
        canvas.drawRoundRect(2f, 2f, W - 2f, H - 2f, 12f, 12f, paint)
        // The line.
        paint.color = colour
        canvas.drawRoundRect(cx - 4f, 10f, cx + 4f, LINE_BOTTOM, 4f, 4f, paint)
        // The arrow, pointing in at the turning space.
        if (arrow != 0 && !carried) {
            val y = (10f + LINE_BOTTOM) / 2
            val tip = cx + arrow * 30f
            val base = cx + arrow * 10f
            path.reset()
            path.moveTo(tip, y)
            path.lineTo(base, y - 14f)
            path.lineTo(base, y + 14f)
            path.close()
            canvas.drawPath(path, paint)
        }
        text.color = colour
        Fonts.text(text, 17f, isBold = true)
        canvas.drawText(if (carried) "Drop" else "bar", cx, H - 12f, text)
    }

    // The flat bar: a level line with the arrow through its middle, "bar" at its right end.
    private fun drawFlat(canvas: Canvas) {
        val colour = when {
            carried -> AiButtons.YELLOW
            pulling -> AiButtons.GREEN
            hover -> AiButtons.WHITE
            arrow != 0 -> AiButtons.ACCENT
            else -> AiButtons.GREY
        }
        val cy = FLAT_H / 2f
        paint.style = Paint.Style.FILL
        paint.color = AiButtons.BACKGROUND
        canvas.drawRoundRect(2f, 2f, FLAT_W - 2f, FLAT_H - 2f, 12f, 12f, paint)
        paint.color = colour
        canvas.drawRoundRect(10f, cy - 4f, FLAT_LINE_RIGHT, cy + 4f, 4f, 4f, paint)
        if (arrow != 0 && !carried) {
            val x = (10f + FLAT_LINE_RIGHT) / 2
            val tip = cy + arrow * 30f
            val base = cy + arrow * 10f
            path.reset()
            path.moveTo(x, tip)
            path.lineTo(x - 14f, base)
            path.lineTo(x + 14f, base)
            path.close()
            canvas.drawPath(path, paint)
        }
        text.color = colour
        Fonts.text(text, 17f, isBold = true)
        canvas.drawText(if (carried) "Drop" else "bar", (FLAT_LINE_RIGHT + FLAT_W) / 2f, cy + 6f, text)
    }

    companion object {
        const val FLAT_W = 150
        const val FLAT_H = 84
        private const val FLAT_LINE_RIGHT = 98f
        const val W = 76
        const val H = 132
        private const val LINE_BOTTOM = 98f
    }
}
