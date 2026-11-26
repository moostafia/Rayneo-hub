package io.github.glassesapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View

/**
 * The numbers for voice tapping, drawn over the phone's screen: a faint outline around each tappable thing and
 * a bright numbered badge at its top-left corner. Transparent elsewhere (black is see-through on the glasses).
 */
class MarksView(context: Context, private val widthPx: Int, private val heightPx: Int) : View(context) {
    /** A target: its number and its box as 0..1 of the phone screen. */
    class Mark(val number: Int, val left: Float, val top: Float, val right: Float, val bottom: Float)

    var marks: List<Mark> = emptyList()

    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = 0x99FFD54F.toInt() }
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFD54F.toInt() }
    private val badgeEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = 0xFF000000.toInt() }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF101010.toInt(); textSize = 24f; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
    }
    private val box = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(widthPx, heightPx)

    override fun onDraw(canvas: Canvas) {
        Fonts.text(label, 24f, isBold = true, most = 1.3f)
        for (m in marks) {
            box.set(m.left * width, m.top * height, m.right * width, m.bottom * height)
            canvas.drawRoundRect(box, 6f, 6f, outline)
            val text = m.number.toString()
            val w = maxOf(30f, label.measureText(text) + 14f)
            val h = 30f
            // Inside the box's top-left corner, kept on screen.
            val l = box.left.coerceIn(0f, width - w)
            val t = box.top.coerceIn(0f, height - h)
            box.set(l, t, l + w, t + h)
            canvas.drawRoundRect(box, 8f, 8f, badge)
            canvas.drawRoundRect(box, 8f, 8f, badgeEdge)
            canvas.drawText(text, box.centerX(), box.centerY() - (label.descent() + label.ascent()) / 2f, label)
        }
    }
}
