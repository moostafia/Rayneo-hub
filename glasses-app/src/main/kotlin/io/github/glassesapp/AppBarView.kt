package io.github.glassesapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * The strip above an app's floating window: Back, scroll up and down, the app's name, Close.
 *
 * A Hub window's bar ([hub]) is two rows: on top a drag strip with its name ("Hub 2 · Maps": tap it, or look at it
 * and say "move", to carry the window off and put it anywhere), and under it Back, scroll up and down, Minimise,
 * Wide / Tall and Close.
 */
class AppBarView(context: Context, private val widthPx: Int, private val hub: Boolean = false) : View(context) {
    /** A Hub window's: whether it is the wide shape now (the button offers the other). */
    var wide = false
        set(value) { field = value; invalidate() }
    var title = ""
        set(value) { field = value; invalidate() }
    var hover = NONE
        set(value) { if (field != value) { field = value; invalidate() } }
    var flash = NONE
        set(value) { field = value; invalidate() }
    /** Being carried (the drag strip says where it goes). */
    var carried = false
        set(value) { if (field != value) { field = value; invalidate() } }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grip = RectF(4f, 4f, widthPx - 4f, GRIP_H - 2f)
    private val buttons = LinkedHashMap<Int, RectF>().apply {
        if (hub) {
            val t = GRIP_H + 4f
            val b = t + H - 12f
            put(BACK, RectF(8f, t, 88f, b))
            put(UP, RectF(94f, t, 144f, b))
            put(DOWN, RectF(150f, t, 200f, b))
            put(CLOSE, RectF(widthPx - 8f - 50f, t, widthPx - 8f, b))
            put(SHAPE, RectF(widthPx - 8f - 50f - 6f - 64f, t, widthPx - 8f - 50f - 6f, b))
            put(MIN, RectF(widthPx - 8f - 50f - 6f - 64f - 6f - 50f, t, widthPx - 8f - 50f - 6f - 64f - 6f, b))
        } else {
            val h = H - 12f
            put(BACK, RectF(8f, 6f, 8f + 96f, 6f + h))
            put(UP, RectF(112f, 6f, 112f + 56f, 6f + h))
            put(DOWN, RectF(176f, 6f, 176f + 56f, 6f + h))
            put(CLOSE, RectF(widthPx - 8f - 56f, 6f, widthPx - 8f, 6f + h))
        }
    }
    val heightPx = if (hub) HUB_H else H

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(widthPx, heightPx)

    fun buttonAt(x: Float, y: Float, snap: Float): Int {
        for ((id, r) in buttons) if (AiButtons.on(r, x, y, snap)) return id
        if (hub && grip.contains(x, y)) return MOVE
        return NONE
    }

    override fun onDraw(canvas: Canvas) {
        fill.color = 0xFF2A1766.toInt()  // dark violet, with the phone's border
        canvas.drawRoundRect(RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat()), 12f, 12f, fill)
        if (hub) {
            fill.color = when { carried -> 0xFF6B5A1E.toInt(); flash == MOVE -> AiButtons.ACCENT; hover == MOVE -> 0xFF4A3B7A.toInt(); else -> 0xFF221255.toInt() }
            canvas.drawRoundRect(grip, 10f, 10f, fill)
            text.color = if (carried) AiButtons.YELLOW else AiButtons.WHITE
            text.textAlign = Paint.Align.CENTER
            Fonts.text(text, 18f, isBold = true)
            var shown = if (carried) "Look where it goes · tap to drop" else "⋮⋮  $title  ⋮⋮"
            while (shown.length > 1 && text.measureText(shown) > widthPx - 24f) shown = shown.dropLast(2) + "…"
            canvas.drawText(shown, widthPx / 2f, grip.centerY() + 7f, text)
        }
        for ((id, r) in buttons) {
            fill.color = if (flash == id) AiButtons.ACCENT else if (hover == id) 0xFF4A3B7A.toInt() else 0xFF3A2A80.toInt()
            canvas.drawRoundRect(r, 10f, 10f, fill)
            text.color = AiButtons.WHITE; text.textAlign = Paint.Align.CENTER; Fonts.text(text, 18f, isBold = true)
            val label = when (id) {
                BACK -> if (hub) "◀" else "◀ Back"
                UP -> "▲"; DOWN -> "▼"; MIN -> "—"
                SHAPE -> if (wide) "Tall" else "Wide"
                else -> "✕"
            }
            canvas.drawText(label, r.centerX(), r.centerY() + 7f, text)
        }
        if (!hub) {
            text.color = AiButtons.WHITE; text.textAlign = Paint.Align.LEFT; Fonts.text(text, 18f)
            // The name, cut short where the buttons on the right begin.
            val room = widthPx - 8f - 56f - 248f - 10f
            var shown = title
            while (shown.length > 1 && text.measureText(shown) > room) shown = shown.dropLast(2) + "…"
            canvas.drawText(shown, 248f, H / 2f + 7f, text)
        }
    }

    companion object {
        const val H = 52
        const val GRIP_H = 42
        const val HUB_H = GRIP_H + H
        const val NONE = -1
        const val BACK = 1
        const val UP = 2
        const val DOWN = 3
        const val CLOSE = 4
        const val SHAPE = 5
        const val MIN = 6
        /** A Hub window's drag strip. */
        const val MOVE = 7
    }
}
