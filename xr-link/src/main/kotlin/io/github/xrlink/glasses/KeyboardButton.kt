package io.github.xrlink.glasses

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * The small keyboard button at the lower left of the page: tap it to bring the keyboard up, tap again to put it
 * away. Lit while the keyboard is open.
 */
class KeyboardButtonView(context: Context, private val widthPx: Int, private val heightPx: Int) : View(context) {
    var open = false

    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val box = RectF()

    init { isClickable = true }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(widthPx, heightPx)

    override fun onDraw(canvas: Canvas) {
        val accent = 0xFF4DD0E1.toInt()
        box.set(2f, 2f, width - 2f, height - 2f)
        if (open) { fill.color = 0x704DD0E1; canvas.drawRoundRect(box, 8f, 8f, fill) }
        edge.color = if (open) 0xFFFFFFFF.toInt() else accent
        canvas.drawRoundRect(box, 8f, 8f, edge)
        // A tiny keyboard: two rows of keys and a space bar.
        fill.color = if (open) 0xFFFFFFFF.toInt() else accent
        val cols = 5
        val kw = (width - 20f) / cols
        val kh = (height - 20f) / 3.6f
        for (row in 0..1) for (col in 0 until cols) {
            val l = 10f + col * kw
            val t = 9f + row * (kh * 1.25f)
            canvas.drawRoundRect(l + 1.5f, t, l + kw - 1.5f, t + kh, 2f, 2f, fill)
        }
        val t = 9f + 2 * kh * 1.25f
        canvas.drawRoundRect(10f + kw, t, 10f + kw * 4, t + kh, 2f, 2f, fill)
    }
}
