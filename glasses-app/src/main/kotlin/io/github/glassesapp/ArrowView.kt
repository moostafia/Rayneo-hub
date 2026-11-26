package io.github.glassesapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/**
 * The mouse arrow over the phone's picture, for pocket mode: the dark phone is a trackpad, a finger sliding on it
 * moves this, a dab on it taps where this points. The arrow's point is the view's top-left corner.
 */
class ArrowView(context: Context, private val sizePx: Int) : View(context) {
    var flash = false
        set(value) { field = value; invalidate() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f }
    private val path = Path()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(sizePx, sizePx)

    override fun onDraw(canvas: Canvas) {
        val s = sizePx.toFloat()
        path.reset()
        path.moveTo(2f, 2f)
        path.lineTo(2f, s * 0.78f)
        path.lineTo(s * 0.24f, s * 0.6f)
        path.lineTo(s * 0.4f, s * 0.92f)
        path.lineTo(s * 0.52f, s * 0.86f)
        path.lineTo(s * 0.37f, s * 0.55f)
        path.lineTo(s * 0.62f, s * 0.55f)
        path.close()
        fill.color = if (flash) AiButtons.GREEN else AiButtons.WHITE
        canvas.drawPath(path, fill)
        edge.color = 0xFF101418.toInt()
        canvas.drawPath(path, edge)
    }
}
