package io.github.glassesapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import kotlin.math.hypot
import kotlin.math.max

/**
 * The floating keyboard, drawn by hand (it is a texture in space, not a real window). It does not take touches:
 * the app asks [keyAt] with the pointer's pixel and calls [press].
 *
 * Black is transparent on the glasses, so keys are outlines that fill in when the pointer is on them.
 */
class KeyboardView(context: Context, private val widthPx: Int) : View(context) {
    interface Listener {
        fun onText(text: String)
        fun onBackspace()
        fun onEnter()
        fun onHide()
    }

    enum class Action { BACKSPACE, ENTER, SHIFT, SYMBOLS, LETTERS, SPACE, HIDE }

    /** A key: types [text] (or [shifted] with shift on), or does [action]. [weight] is its width in key units. */
    class Key(val text: String? = null, val action: Action? = null, val label: String = text ?: "",
              val weight: Float = 1f, val shifted: String? = text?.uppercase())

    private class Cell(val key: Key, val rect: RectF)

    var listener: Listener? = null

    private var symbols = false
    private var shift = false
    private var cells: List<Cell> = emptyList()
    private var hovered: Key? = null
    private var flashed: Key? = null

    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f; color = KEY_EDGE
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); textSize = 26f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
    }
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = 0xFFFFFFFF.toInt()
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    val heightPx: Int get() = PAD * 2 + ROWS * ROW_HEIGHT + (ROWS - 1) * GAP

    init { relayout() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(widthPx, heightPx)

    /**
     * The key at ([x], [y]) in keyboard pixels, or the nearest one within [snap] pixels (so aiming between two
     * keys still types the closer one). Null when nothing is that close.
     */
    fun keyAt(x: Float, y: Float, snap: Float): Key? {
        var best: Cell? = null
        var bestDistance = Float.MAX_VALUE
        for (c in cells) {
            val d = distance(c.rect, x, y)
            if (d < bestDistance) { best = c; bestDistance = d }
        }
        return best?.takeIf { bestDistance <= snap }?.key
    }

    /** 2: on a key (or close enough to snap to it), 1: within [near] pixels of one, 0: nothing near. */
    fun proximity(x: Float, y: Float, snap: Float, near: Float): Int {
        val d = cells.minOfOrNull { distance(it.rect, x, y) } ?: return 0
        return when { d <= snap -> 2; d <= near -> 1; else -> 0 }
    }

    /** Highlights [key] (null: none). True when that changed, so the panel must be redrawn. */
    fun setHover(key: Key?): Boolean {
        if (key === hovered) return false
        hovered = key
        return true
    }

    /** Lights [key] up brightly for a moment after it is pressed (null: none). Redraw the panel after. */
    fun flash(key: Key?) { flashed = key }

    /** Shows the letters again with shift off; for when the keyboard is opened. */
    fun reset() {
        symbols = false
        shift = false
        hovered = null
        relayout()
    }

    fun press(key: Key) {
        val l = listener
        when (key.action) {
            null -> {
                val typed = if (shift) key.shifted ?: key.text else key.text
                if (typed != null) l?.onText(typed)
                if (shift) shift = false  // one-shot, like a phone keyboard
            }
            Action.SPACE -> l?.onText(" ")
            Action.BACKSPACE -> l?.onBackspace()
            Action.ENTER -> l?.onEnter()
            Action.HIDE -> l?.onHide()
            Action.SHIFT -> shift = !shift
            Action.SYMBOLS -> { symbols = true; shift = false; relayout() }
            Action.LETTERS -> { symbols = false; relayout() }
        }
    }

    private fun relayout() {
        val rows = if (symbols) SYMBOL_ROWS else LETTER_ROWS
        val usable = widthPx - PAD * 2f
        val out = ArrayList<Cell>()
        rows.forEachIndexed { r, row ->
            val units = row.sumOf { it.weight.toDouble() }.toFloat()
            val unit = (usable - GAP * (row.size - 1)) / UNITS_PER_ROW
            // Rows narrower than a full row (none at the moment) are centred.
            var x = PAD + (usable - (unit * units + GAP * (row.size - 1))) / 2f
            val top = (PAD + r * (ROW_HEIGHT + GAP)).toFloat()
            for (k in row) {
                val w = unit * k.weight
                out += Cell(k, RectF(x, top, x + w, top + ROW_HEIGHT))
                x += w + GAP
            }
        }
        cells = out
        hovered = null
        flashed = null
    }

    override fun onDraw(canvas: Canvas) {
        for (c in cells) {
            val k = c.key
            val r = c.rect
            val lit = k === hovered
            val pressed = k === flashed
            val active = k.action == Action.SHIFT && shift
            if (lit || active || pressed) {
                fill.color = when { pressed -> KEY_PRESSED_FILL; lit -> KEY_HOVER_FILL; else -> KEY_ACTIVE_FILL }
                canvas.drawRoundRect(r, RADIUS, RADIUS, fill)
            }
            outline.color = if (lit) 0xFFFFFFFF.toInt() else KEY_EDGE
            canvas.drawRoundRect(r, RADIUS, RADIUS, outline)
            when (k.action) {
                Action.BACKSPACE -> drawBackspace(canvas, r)
                Action.ENTER -> drawEnter(canvas, r)
                Action.SHIFT -> drawShift(canvas, r, shift)
                Action.HIDE -> drawHide(canvas, r)
                else -> {
                    val label = if (k.action == null && shift) k.shifted ?: k.label else k.label
                    Fonts.text(text, if (label.length > 2) 21f else 26f, isBold = true, most = 1.25f)
                    canvas.drawText(label, r.centerX(), r.centerY() - (text.descent() + text.ascent()) / 2f, text)
                }
            }
        }
    }

    // ---- icons (drawn, so they do not depend on which symbols the glasses' fonts have) ----

    private fun drawBackspace(c: Canvas, r: RectF) {
        val cx = r.centerX(); val cy = r.centerY()
        path.reset()
        path.moveTo(cx - 16f, cy); path.lineTo(cx - 7f, cy - 10f); path.lineTo(cx + 15f, cy - 10f)
        path.lineTo(cx + 15f, cy + 10f); path.lineTo(cx - 7f, cy + 10f); path.close()
        c.drawPath(path, icon)
        c.drawLine(cx - 1f, cy - 5f, cx + 9f, cy + 5f, icon)
        c.drawLine(cx + 9f, cy - 5f, cx - 1f, cy + 5f, icon)
    }

    private fun drawEnter(c: Canvas, r: RectF) {
        val cx = r.centerX(); val cy = r.centerY()
        path.reset()
        path.moveTo(cx + 13f, cy - 11f); path.lineTo(cx + 13f, cy + 4f); path.lineTo(cx - 13f, cy + 4f)
        c.drawPath(path, icon)
        c.drawLine(cx - 13f, cy + 4f, cx - 6f, cy - 3f, icon)
        c.drawLine(cx - 13f, cy + 4f, cx - 6f, cy + 11f, icon)
    }

    private fun drawShift(c: Canvas, r: RectF, on: Boolean) {
        val cx = r.centerX(); val cy = r.centerY()
        path.reset()
        path.moveTo(cx, cy - 13f); path.lineTo(cx + 13f, cy + 1f); path.lineTo(cx + 6f, cy + 1f)
        path.lineTo(cx + 6f, cy + 12f); path.lineTo(cx - 6f, cy + 12f); path.lineTo(cx - 6f, cy + 1f)
        path.lineTo(cx - 13f, cy + 1f); path.close()
        icon.style = if (on) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
        c.drawPath(path, icon)
        icon.style = Paint.Style.STROKE
    }

    private fun drawHide(c: Canvas, r: RectF) {
        val cx = r.centerX(); val cy = r.centerY()
        c.drawLine(cx - 11f, cy - 5f, cx, cy + 6f, icon)
        c.drawLine(cx, cy + 6f, cx + 11f, cy - 5f, icon)
    }

    private fun distance(r: RectF, x: Float, y: Float): Float {
        val dx = max(max(r.left - x, 0f), x - r.right)
        val dy = max(max(r.top - y, 0f), y - r.bottom)
        return hypot(dx, dy)
    }

    private companion object {
        const val PAD = 8
        const val GAP = 6
        const val ROW_HEIGHT = 52
        const val ROWS = 4
        const val UNITS_PER_ROW = 10f
        const val RADIUS = 8f
        const val KEY_EDGE = 0xA04DD0E1.toInt()
        const val KEY_HOVER_FILL = 0x804DD0E1.toInt()
        const val KEY_PRESSED_FILL = 0xF04DD0E1.toInt()
        const val KEY_ACTIVE_FILL = 0x50FFD54F

        fun keys(s: String) = s.map { Key(it.toString()) }

        // Every row is 10 key units wide.
        val LETTER_ROWS = listOf(
            keys("qwertyuiop"),
            keys("asdfghjkl") + Key(action = Action.BACKSPACE),
            listOf(Key(action = Action.SHIFT, weight = 1.5f)) + keys("zxcvbnm") + Key(action = Action.ENTER, weight = 1.5f),
            listOf(
                Key(action = Action.SYMBOLS, label = "?123", weight = 1.5f),
                Key(",", shifted = "!"),
                Key(action = Action.SPACE, label = "space", weight = 4f),
                Key(".", shifted = "?"),
                Key(".com", weight = 1.5f, shifted = ".com"),
                Key(action = Action.HIDE),
            ),
        )
        val SYMBOL_ROWS = listOf(
            keys("1234567890"),
            keys("@#\$%&-+()") + Key(action = Action.BACKSPACE),
            keys("!?'\":;_/") + Key(action = Action.ENTER, weight = 2f),
            listOf(
                Key(action = Action.LETTERS, label = "ABC", weight = 1.5f),
                Key("*"),
                Key(action = Action.SPACE, label = "space", weight = 4f),
                Key("="),
                Key("www.", weight = 1.5f, shifted = "www."),
                Key(action = Action.HIDE),
            ),
        )
    }
}
