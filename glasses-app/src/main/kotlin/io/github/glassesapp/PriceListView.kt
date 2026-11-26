package io.github.glassesapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import io.github.xrlink.protocol.ShopLink

/**
 * "Check the price": one list of nearby stores and online shops, cheapest first, each marked Nearby or Online. A
 * nearby store shows how far it is and a Maps button (Google Maps opens in a Hub window with the route to it); an
 * online shop has an Open button (its page in a Hub window). Look at a row and tap, pinch, or say "maps" / "open".
 * Again brings the next five of each; OK closes the list.
 */
class PriceListView(context: Context) : View(context) {
    var item = ""
    var place = ""
    var page = 1
    var rows: List<ShopLink.Row> = emptyList()
        set(value) { field = value; requestLayout(); invalidate() }
    /** The row under the cursor (what "maps" and "open" act on), or -1. */
    var hoverRow = -1
        set(value) { if (field != value) { field = value; invalidate() } }
    /** AGAIN / OK under the cursor, or [NONE]. */
    var hoverButton = NONE
        set(value) { if (field != value) { field = value; invalidate() } }
    var flashRow = -1
        set(value) { field = value; invalidate() }
    var flashButton = NONE
        set(value) { field = value; invalidate() }
    /** Waiting for the next five (Again pressed). */
    var loading = false
        set(value) { field = value; invalidate() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val rowRects = ArrayList<RectF>()
    private val again = RectF()
    private val ok = RectF()

    val heightPx get() = TOP + rows.size.coerceAtLeast(1) * ROW_H + DETAIL_H + FOOT_H

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(W, heightPx)

    override fun onDraw(canvas: Canvas) {
        val w = W.toFloat()
        r.set(2f, 2f, w - 2f, height - 2f)
        fill.color = AiButtons.BACKGROUND
        canvas.drawRoundRect(r, 18f, 18f, fill)
        edge.color = AiButtons.ACCENT
        canvas.drawRoundRect(r, 18f, 18f, edge)

        text.textAlign = Paint.Align.LEFT
        text.color = AiButtons.WHITE
        Fonts.text(text, 26f, isBold = true)
        canvas.drawText(cut(item.ifEmpty { "Prices" }, w - 220f), 22f, 40f, text)
        text.color = AiButtons.GREY
        Fonts.text(text, 18f)
        canvas.drawText(cut("Nearby $place · and online · " + if (page > 1) "page $page" else "cheapest first", w - 44f), 22f, 66f, text)
        text.textAlign = Paint.Align.RIGHT
        canvas.drawText(if (loading) "finding more…" else "look at one: \"maps\" / \"open\"", w - 22f, 40f, text)

        rowRects.clear()
        var y = TOP.toFloat()
        if (rows.isEmpty()) {
            text.textAlign = Paint.Align.LEFT
            canvas.drawText("Nothing found", 22f, y + 32f, text)
        }
        for ((i, row) in rows.withIndex()) {
            val rect = RectF(10f, y + 3f, w - 10f, y + ROW_H - 3f)
            rowRects += rect
            val hot = i == hoverRow
            fill.color = when { i == flashRow -> AiButtons.WHITE; hot -> 0xFF23414F.toInt(); else -> 0xFF1C2B36.toInt() }
            canvas.drawRoundRect(rect, 10f, 10f, fill)
            val ink = if (i == flashRow) 0xFF101010.toInt() else AiButtons.WHITE
            // Nearby / Online
            val local = row.kind == ShopLink.LOCAL
            val chip = RectF(rect.left + 8f, rect.top + 8f, rect.left + 98f, rect.bottom - 8f)
            fill.color = if (local) 0xFF1E6B45.toInt() else 0xFF1F4E79.toInt()
            canvas.drawRoundRect(chip, 8f, 8f, fill)
            text.textAlign = Paint.Align.CENTER
            text.color = AiButtons.WHITE
            Fonts.text(text, 15f, isBold = true)
            canvas.drawText(if (local) "NEARBY" else "ONLINE", chip.centerX(), chip.centerY() + 5f, text)
            // The button at the right: Maps or Open.
            val button = RectF(rect.right - 96f, rect.top + 6f, rect.right - 8f, rect.bottom - 6f)
            fill.color = if (hot) AiButtons.ACCENT else 0xFF2E6A7A.toInt()
            canvas.drawRoundRect(button, 8f, 8f, fill)
            text.color = if (hot) 0xFF101010.toInt() else AiButtons.WHITE
            Fonts.text(text, 18f, isBold = true)
            canvas.drawText(if (local) "Maps" else "Open", button.centerX(), button.centerY() + 6f, text)
            // Price, distance, store.
            text.textAlign = Paint.Align.RIGHT
            text.color = if (row.price.isEmpty()) AiButtons.GREY else AiButtons.YELLOW
            Fonts.text(text, 22f, isBold = true)
            val priceRight = button.left - 14f
            canvas.drawText(row.price.ifEmpty { "no price" }, priceRight, rect.centerY() + 8f, text)
            val priceW = maxOf(text.measureText(row.price.ifEmpty { "no price" }), 70f)
            var storeRight = priceRight - priceW - 14f
            if (row.km >= 0f) {
                text.color = AiButtons.GREY
                Fonts.text(text, 17f)
                val km = if (row.km < 10f) "%.1f km".format(row.km) else "%.0f km".format(row.km)
                canvas.drawText(km, storeRight, rect.centerY() + 7f, text)
                storeRight -= text.measureText(km) + 14f
            }
            text.textAlign = Paint.Align.LEFT
            text.color = ink
            Fonts.text(text, 20f, isBold = hot)
            canvas.drawText(cut(row.store, storeRight - chip.right - 14f), chip.right + 12f, rect.centerY() + 7f, text)
            y += ROW_H
        }

        // The row under the cursor, in full: what it is and where.
        text.textAlign = Paint.Align.LEFT
        text.color = AiButtons.GREY
        Fonts.text(text, 17f)
        val detail = rows.getOrNull(hoverRow)?.let { listOf(it.store, it.detail).filter { s -> s.isNotEmpty() }.joinToString(" · ") }.orEmpty()
        canvas.drawText(cut(detail, w - 44f), 22f, y + 28f, text)
        y += DETAIL_H

        // Again and OK.
        again.set(w / 2 - 230f, y + 8f, w / 2 - 20f, y + FOOT_H - 12f)
        ok.set(w / 2 + 20f, y + 8f, w / 2 + 230f, y + FOOT_H - 12f)
        button(canvas, again, if (loading) "Finding…" else "Again: 5 more", AGAIN)
        button(canvas, ok, "OK", OK)
    }

    private fun button(canvas: Canvas, rect: RectF, label: String, id: Int) {
        fill.color = when { flashButton == id -> AiButtons.WHITE; hoverButton == id -> 0xFF2E6A7A.toInt(); else -> 0xFF1C2B36.toInt() }
        canvas.drawRoundRect(rect, 12f, 12f, fill)
        edge.color = if (hoverButton == id) AiButtons.WHITE else AiButtons.ACCENT
        canvas.drawRoundRect(rect, 12f, 12f, edge)
        text.textAlign = Paint.Align.CENTER
        text.color = if (flashButton == id) 0xFF101010.toInt() else AiButtons.WHITE
        Fonts.text(text, 22f, isBold = true)
        canvas.drawText(label, rect.centerX(), rect.centerY() + 8f, text)
    }

    private fun cut(s: String, max: Float): String {
        if (text.measureText(s) <= max) return s
        var t = s
        while (t.length > 1 && text.measureText("$t…") > max) t = t.dropLast(1)
        return "$t…"
    }

    /** The row at ([x], [y]) (view pixels), or -1. */
    fun rowAt(x: Float, y: Float, slack: Float = 4f): Int =
        rowRects.indexOfFirst { x >= it.left - slack && x <= it.right + slack && y >= it.top - slack && y <= it.bottom + slack }

    /** AGAIN or OK at ([x], [y]), or [NONE]. */
    fun buttonAt(x: Float, y: Float, slack: Float = 4f): Int = when {
        x >= again.left - slack && x <= again.right + slack && y >= again.top - slack && y <= again.bottom + slack -> AGAIN
        x >= ok.left - slack && x <= ok.right + slack && y >= ok.top - slack && y <= ok.bottom + slack -> OK
        else -> NONE
    }

    companion object {
        const val W = 760
        private const val TOP = 84
        private const val ROW_H = 50
        private const val DETAIL_H = 40
        private const val FOOT_H = 70
        const val NONE = -1
        const val AGAIN = 1
        const val OK = 2
    }
}
