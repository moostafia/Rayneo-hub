package io.github.glassesapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View

/**
 * The big "Connect to your phone" card in the middle of your view, shown until the phone's picture arrives.
 * It says what is happening (looking for the phone, wrong PIN, ...) and, when the PIN is needed, shows six large
 * boxes that fill in as you type and its own number pad: look at a number and tap the temple.
 */
class ConnectView(context: Context, private val widthPx: Int, private val heightPx: Int) : View(context) {
    /** The keypad's keys: "0".."9", [BACK], [OK]. */
    var listener: ((String) -> Unit)? = null

    var pinMode = false
        set(value) { field = value; invalidate() }
    var digits = ""
        set(value) { field = value; invalidate() }
    var title = "Connect to your phone"
        set(value) { field = value; invalidate() }
    var message = "Starting…"
        set(value) { field = value; invalidate() }
    /** Small grey help under the message (not while typing the PIN). */
    var hint = DEFAULT_HINT
        set(value) { field = value; invalidate() }
    /** Red message (wrong PIN). */
    var problem = false
        set(value) { field = value; invalidate() }
    /** The key under the cursor, lit. */
    var hover: String? = null
        set(value) { if (field != value) { field = value; invalidate() } }
    /** The key just pressed, flashed. */
    var flash: String? = null
        set(value) { field = value; invalidate() }

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF14202A.toInt() }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f; color = ACCENT }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val r = RectF()
    private val keys = mutableListOf<Pair<String, RectF>>()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(widthPx, heightPx)

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        r.set(2f, 2f, w - 2f, height - 2f)
        canvas.drawRoundRect(r, 22f, 22f, bg)
        canvas.drawRoundRect(r, 22f, 22f, edge)

        var y = 62f
        text(canvas, title, w / 2, y, 40f, 0xFFFFFFFF.toInt(), bold = true)
        y += 50f
        for (line in wrap(message, 30f, w - 60f, if (pinMode) 2 else 5)) {
            text(canvas, line, w / 2, y, 30f, if (problem) 0xFFFF6E6E.toInt() else 0xFFFFD54F.toInt())
            y += 38f
        }
        keys.clear()
        if (!pinMode) {
            y += 20f
            for (line in wrap(hint, 24f, w - 60f)) {
                text(canvas, line, w / 2, y, 24f, 0xFFB0BEC5.toInt())
                y += 32f
            }
            return
        }

        // Six boxes for the PIN.
        val boxW = 58f; val boxH = 74f; val gap = 12f
        val total = 6 * boxW + 5 * gap
        var x = (w - total) / 2
        val top = 196f
        for (i in 0 until 6) {
            r.set(x, top, x + boxW, top + boxH)
            fill.color = if (i == digits.length) 0xFF23414F.toInt() else 0xFF1C2B36.toInt()
            canvas.drawRoundRect(r, 10f, 10f, fill)
            edge.color = if (i == digits.length) 0xFFFFFFFF.toInt() else ACCENT
            canvas.drawRoundRect(r, 10f, 10f, edge)
            if (i < digits.length) text(canvas, digits[i].toString(), x + boxW / 2, top + boxH / 2 + 17f, 48f, 0xFFFFFFFF.toInt(), bold = true)
            x += boxW + gap
        }
        edge.color = ACCENT

        // Number pad: 1 2 3 / 4 5 6 / 7 8 9 / ⌫ 0 OK.
        val labels = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", BACK, "0", OK)
        val kw = 118f; val kh = 64f; val kg = 12f
        val left = (w - (3 * kw + 2 * kg)) / 2
        val padTop = top + boxH + 26f
        for ((i, label) in labels.withIndex()) {
            val kx = left + (i % 3) * (kw + kg)
            val ky = padTop + (i / 3) * (kh + kg)
            val rect = RectF(kx, ky, kx + kw, ky + kh)
            keys += label to rect
            val ready = label == OK && digits.length == 6
            fill.color = when {
                label == flash -> 0xFFFFFFFF.toInt()
                label == hover -> 0xFF2E6A7A.toInt()
                ready -> 0xFF1E6B45.toInt()
                else -> 0xFF1C2B36.toInt()
            }
            canvas.drawRoundRect(rect, 12f, 12f, fill)
            edge.color = if (label == hover) 0xFFFFFFFF.toInt() else if (ready) 0xFF69F0AE.toInt() else ACCENT
            canvas.drawRoundRect(rect, 12f, 12f, edge)
            val color = if (label == flash) 0xFF101010.toInt() else 0xFFFFFFFF.toInt()
            text(canvas, label, rect.centerX(), rect.centerY() + 14f, if (label.length > 1) 30f else 40f, color, bold = true)
        }
        edge.color = ACCENT
    }

    /** The key at ([x], [y]) (view pixels), allowing [slack] pixels around it. */
    fun keyAt(x: Float, y: Float, slack: Float = 6f): String? =
        if (!pinMode) null else keys.firstOrNull { (_, k) -> x >= k.left - slack && x <= k.right + slack && y >= k.top - slack && y <= k.bottom + slack }?.first

    fun tapAt(x: Float, y: Float) { keyAt(x, y)?.let { listener?.invoke(it) } }

    private fun text(canvas: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean = false) {
        Fonts.text(text, size, bold, most = 1.3f)  // the Display panel's face and size (the card is big: capped)
        text.color = color
        canvas.drawText(s, x, y, text)
    }

    private fun wrap(s: String, size: Float, maxWidth: Float, maxLines: Int = 3): List<String> {
        Fonts.text(text, size, most = 1.3f)
        val lines = mutableListOf<String>()
        var line = ""
        for (word in s.split(' ')) {
            val next = if (line.isEmpty()) word else "$line $word"
            if (text.measureText(next) > maxWidth && line.isNotEmpty()) { lines += line; line = word } else line = next
        }
        if (line.isNotEmpty()) lines += line
        return lines.take(maxLines)
    }

    companion object {
        const val DEFAULT_HINT = "On your phone: open Phone App and tap Start mirroring. Both on the same Wi-Fi or the phone's hotspot."
        const val BACK = "⌫"
        const val OK = "OK"
        private const val ACCENT = 0xFF4DD0E1.toInt()
    }
}
