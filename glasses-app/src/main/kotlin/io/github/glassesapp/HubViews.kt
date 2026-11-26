package io.github.glassesapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * The toggles that sit at the top of the view: Walking mode (while you walk, the windows slide out to the sides so
 * the middle stays clear) and Maps arrow (while Google Maps navigates, its window folds away to a small turn arrow
 * under your cursor). Look at one and tap, pinch, or say "walking mode" / "maps arrow" from anywhere. Two taps on
 * the strip pick it up, like the app icons.
 */
class TogglesView(context: Context) : View(context) {
    var walking = false
        set(value) { field = value; invalidate() }
    var arrow = false
        set(value) { field = value; invalidate() }
    /** Walking right now (the switch shows it). */
    var walkingNow = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var hover = NONE
        set(value) { if (field != value) { field = value; invalidate() } }
    var flash = NONE
        set(value) { field = value; invalidate() }
    var carried = false
        set(value) { if (field != value) { field = value; invalidate() } }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val walkRect = RectF()
    private val arrowRect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(W, H)

    override fun onDraw(canvas: Canvas) {
        fill.color = AiButtons.BACKGROUND
        canvas.drawRoundRect(2f, 2f, W - 2f, H - 2f, 14f, 14f, fill)
        edge.color = if (carried) AiButtons.YELLOW else AiButtons.ACCENT
        canvas.drawRoundRect(2f, 2f, W - 2f, H - 2f, 14f, 14f, edge)
        if (carried) {
            text.color = AiButtons.YELLOW
            Fonts.text(text, 22f, isBold = true)
            canvas.drawText("Drop", W / 2f, H / 2f + 8f, text)
            return
        }
        walkRect.set(8f, 8f, W / 2f - 4f, H - 8f)
        arrowRect.set(W / 2f + 4f, 8f, W - 8f, H - 8f)
        switch(canvas, walkRect, "Walking mode", walking, if (walking && walkingNow) "walking" else if (walking) "on" else "off", WALKING)
        switch(canvas, arrowRect, "Maps arrow", arrow, if (arrow) "on" else "off", ARROW)
    }

    private fun switch(canvas: Canvas, r: RectF, label: String, on: Boolean, state: String, id: Int) {
        fill.color = when { flash == id -> AiButtons.WHITE; on -> 0xFF1E6B45.toInt(); hover == id -> 0xFF2E6A7A.toInt(); else -> 0xFF1C2B36.toInt() }
        canvas.drawRoundRect(r, 10f, 10f, fill)
        edge.color = if (hover == id) AiButtons.WHITE else if (on) AiButtons.GREEN else AiButtons.GREY
        canvas.drawRoundRect(r, 10f, 10f, edge)
        val ink = if (flash == id) 0xFF101010.toInt() else AiButtons.WHITE
        text.color = ink
        Fonts.text(text, 19f, isBold = true)
        canvas.drawText(label, r.centerX(), r.top + 28f, text)
        text.color = if (flash == id) ink else if (on) AiButtons.GREEN else AiButtons.GREY
        Fonts.text(text, 16f)
        canvas.drawText(state, r.centerX(), r.bottom - 12f, text)
    }

    fun switchAt(x: Float, y: Float): Int = when {
        walkRect.contains(x, y) -> WALKING
        arrowRect.contains(x, y) -> ARROW
        else -> NONE
    }

    companion object {
        const val W = 320
        const val H = 80
        const val NONE = -1
        const val WALKING = 0
        const val ARROW = 1
    }
}

/** A minimised Hub window on the tab shelf: "Hub 2 · Maps". Tap it, or say "hub two", to bring it back. */
class TabView(context: Context) : View(context) {
    var title = ""
        set(value) { field = value; invalidate() }
    var hover = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var flash = false
        set(value) { field = value; invalidate() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(W, H)

    override fun onDraw(canvas: Canvas) {
        fill.color = if (flash) AiButtons.WHITE else if (hover) 0xFF2E6A7A.toInt() else AiButtons.BACKGROUND
        canvas.drawRoundRect(2f, 2f, W - 2f, H - 2f, 12f, 12f, fill)
        edge.color = if (hover) AiButtons.WHITE else AiButtons.ACCENT
        canvas.drawRoundRect(2f, 2f, W - 2f, H - 2f, 12f, 12f, edge)
        text.color = if (flash) 0xFF101010.toInt() else AiButtons.WHITE
        Fonts.text(text, 19f, isBold = true)
        var t = title
        while (t.length > 1 && text.measureText(t) > W - 20f) t = t.dropLast(2) + "…"
        canvas.drawText(t, W / 2f, H / 2f + 7f, text)
    }

    companion object {
        const val W = 230
        const val H = 52
    }
}

/** The Maps arrow: Google Maps' next turn, small, under the cursor while navigating. */
class NavCardView(context: Context) : View(context) {
    var arrow: Bitmap? = null
        set(value) { field = value; invalidate() }
    var distance = ""
        set(value) { field = value; invalidate() }
    var instruction = ""
        set(value) { field = value; invalidate() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pic = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(W, H)

    override fun onDraw(canvas: Canvas) {
        fill.color = AiButtons.BACKGROUND
        canvas.drawRoundRect(2f, 2f, W - 2f, H - 2f, 16f, 16f, fill)
        val a = arrow
        var left = 16f
        if (a != null) {
            dst.set(12f, 12f, H - 12f, H - 12f)
            // The arrow is drawn white whatever colour Maps gave it (black can't be seen on the glasses).
            pic.colorFilter = android.graphics.PorterDuffColorFilter(AiButtons.WHITE, android.graphics.PorterDuff.Mode.SRC_IN)
            canvas.drawBitmap(a, null, dst, pic)
            left = H.toFloat()
        }
        text.textAlign = Paint.Align.LEFT
        text.color = AiButtons.GREEN
        Fonts.text(text, 28f, isBold = true)
        canvas.drawText(distance.ifEmpty { "Navigating" }, left, 46f, text)
        text.color = AiButtons.WHITE
        Fonts.text(text, 19f)
        var t = instruction
        while (t.length > 1 && text.measureText(t) > W - left - 14f) t = t.dropLast(2) + "…"
        canvas.drawText(t, left, 82f, text)
    }

    companion object {
        const val W = 420
        const val H = 104
    }
}
