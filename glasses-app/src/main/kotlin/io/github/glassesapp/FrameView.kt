package io.github.glassesapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** The border round the phone's screen: a dark violet frame, drawn once, sitting just behind the picture. */
class FrameView(context: Context, private val widthPx: Int, private val heightPx: Int, private val borderPx: Float) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val r = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(widthPx, heightPx)

    override fun onDraw(canvas: Canvas) {
        // The frame itself, then a thin lighter line at its inner edge so the picture has a crisp rim.
        paint.strokeWidth = borderPx
        paint.color = 0xFF3A1D8A.toInt()
        r.set(borderPx / 2, borderPx / 2, widthPx - borderPx / 2, heightPx - borderPx / 2)
        canvas.drawRoundRect(r, borderPx, borderPx, paint)
        paint.strokeWidth = 2f
        paint.color = 0xFF7C4DFF.toInt()
        r.set(borderPx - 1f, borderPx - 1f, widthPx - borderPx + 1f, heightPx - borderPx + 1f)
        canvas.drawRect(r, paint)
    }
}
