package io.github.glassesapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * The app launcher's window: a grid of the glasses' openable apps ([AppList]), each with its own icon, in pages.
 * The head cursor lands on a cell; a tap opens that app (full-screen, the bubble behind it). The title row has
 * the page buttons and Close. Built like the Menu and the Explorer: the activity presses the cell [buttonAt]
 * names, and acts on what [press] hands its [Listener].
 */
class LauncherView(context: Context, private val apps: AppList, private val title: String = "Apps", private val remote: Boolean = false) : View(context) {
    /** What to say in place of "No openable apps found" (the Hub: why the phone's apps can't be shown). */
    var emptyNote = ""
        set(value) { if (field != value) { field = value; invalidate() } }

    interface Listener {
        fun close()
        fun launch(entry: AppList.Entry)
        fun refresh()
        fun uninstall(entry: AppList.Entry)
    }

    /** Uninstall mode: a tap on an app asks Android to remove it instead of opening it. */
    var uninstallMode = false
        set(value) { field = value; invalidate() }

    var listener: Listener? = null
    var hover = NONE
        set(value) { if (field != value) { field = value; invalidate() } }
    var flash = NONE
        set(value) { field = value; invalidate() }
    private var top = 0  // the first app shown

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val buttons = LinkedHashMap<Int, RectF>()

    val widthPx = W
    val heightPx = H

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(W, H)

    init { apps.onChanged = { top = top.coerceAtMost(maxOf(0, apps.entries.size - 1)); invalidate() } }

    /** Call when the window opens: make sure the apps are loaded and the view is laid out. */
    fun opened() { top = 0; apps.load(); layoutButtons(); invalidate() }

    fun buttonAt(x: Float, y: Float, snap: Float): Int {
        for ((id, r) in buttons) if (AiButtons.on(r, x, y, snap)) return id
        return NONE
    }

    fun press(id: Int) {
        when {
            id == NONE -> return
            id == CLOSE -> listener?.close()
            id == REFRESH -> { apps.refresh() }
            id == UNINSTALL -> uninstallMode = !uninstallMode
            id == PAGE_BACK -> top = (top - PER_PAGE).coerceAtLeast(0)
            id == PAGE_NEXT -> if (top + PER_PAGE < apps.entries.size) top += PER_PAGE
            id in APP_FIRST until APP_FIRST + PER_PAGE -> apps.entries.getOrNull(top + id - APP_FIRST)?.let { if (uninstallMode) listener?.uninstall(it) else listener?.launch(it) }
        }
        hover = NONE
        layoutButtons()
        invalidate()
    }

    private fun layoutButtons() {
        buttons.clear()
        val right = (W - PAD).toFloat()
        buttons[CLOSE] = RectF(right - 44f, PAD + 4f, right, PAD + TITLE_H - 12f)
        buttons[PAGE_NEXT] = RectF(right - 44f - 8f - 48f, PAD + 4f, right - 44f - 8f, PAD + TITLE_H - 12f)
        buttons[PAGE_BACK] = RectF(right - 44f - 16f - 96f, PAD + 4f, right - 44f - 16f - 48f, PAD + TITLE_H - 12f)
        buttons[REFRESH] = RectF(PAD.toFloat(), PAD + 4f, PAD + 48f, PAD + TITLE_H - 12f)
        if (!remote) buttons[UNINSTALL] = RectF(right - 44f - 24f - 96f - 120f, PAD + 4f, right - 44f - 24f - 96f, PAD + TITLE_H - 12f)
        val gridTop = (PAD + TITLE_H).toFloat()
        for (i in 0 until PER_PAGE) {
            if (top + i >= apps.entries.size) break
            val col = i % COLS; val rowN = i / COLS
            val x = (PAD + col * (CELL_W + GAP)).toFloat()
            val y = gridTop + rowN * (CELL_H + GAP)
            buttons[APP_FIRST + i] = RectF(x, y, x + CELL_W, y + CELL_H)
        }
    }

    override fun onDraw(canvas: Canvas) {
        fill.color = AiButtons.BACKGROUND
        canvas.drawRoundRect(RectF(1f, 1f, W - 1f, H - 1f), 18f, 18f, fill)
        // Title.
        text.color = AiButtons.WHITE; text.textAlign = Paint.Align.LEFT; Fonts.text(text, 26f, isBold = true)
        canvas.drawText(title, (PAD + 56).toFloat(), PAD + 36f, text)
        text.color = AiButtons.GREY; Fonts.text(text, 15f)
        val n = apps.entries.size
        val sub = when { apps.loading && n == 0 -> "Reading…"; n == 0 -> emptyNote.ifEmpty { "No openable apps found" }
            else -> "$n apps · ${top + 1}–${minOf(top + PER_PAGE, n)}" }
        canvas.drawText(sub, (PAD + 56).toFloat(), PAD + 58f, text)
        button(canvas, UNINSTALL, if (uninstallMode) "Removing" else "Uninstall")
        button(canvas, REFRESH, "⟳"); button(canvas, PAGE_BACK, "◀"); button(canvas, PAGE_NEXT, "▶"); button(canvas, CLOSE, "✕")

        // The grid.
        for (i in 0 until PER_PAGE) {
            val e = apps.entries.getOrNull(top + i) ?: break
            val id = APP_FIRST + i
            val r = buttons[id] ?: continue
            fill.color = if (flash == id) AiButtons.ACCENT else if (uninstallMode) (if (hover == id) 0xFF5A2020.toInt() else 0xFF3A1A1A.toInt()) else if (hover == id) 0xFF24323E.toInt() else 0xFF1B2832.toInt()
            canvas.drawRoundRect(r, 12f, 12f, fill)
            if (hover == id) { edge.color = AiButtons.ACCENT; canvas.drawRoundRect(r, 12f, 12f, edge) }
            // Icon.
            val bmp = e.icon
            val iconSize = AppList.ICON.toFloat()
            val ix = r.centerX() - iconSize / 2; val iy = r.top + 16f
            if (bmp != null) canvas.drawBitmap(bmp, ix, iy, null)
            else {
                fill.color = 0xFF33444F.toInt()
                canvas.drawRoundRect(RectF(ix, iy, ix + iconSize, iy + iconSize), 16f, 16f, fill)
            }
            // Label, one line, ellipsized.
            text.color = if (flash == id) AiButtons.BACKGROUND else AiButtons.WHITE
            text.textAlign = Paint.Align.CENTER; Fonts.text(text, 16f)
            canvas.drawText(ellipsize(e.label, CELL_W - 12f, text), r.centerX(), r.bottom - 14f, text)
            // A small dot marks your sideloaded apps (not RayNeo's).
            if (!e.rayneo) {
                fill.color = AiButtons.GREEN
                canvas.drawCircle(r.right - 14f, r.top + 14f, 5f, fill)
            }
        }
        if (n > 0) {
            text.color = AiButtons.GREY; text.textAlign = Paint.Align.LEFT; Fonts.text(text, 13f)
            canvas.drawText(if (remote) "These run on your phone · tap one to open it in a window here (up to three)" else if (uninstallMode) "Tap an app to remove it (Android asks to confirm; RayNeo's own can't be removed)" else "● your apps · others are RayNeo's · tap one to open it in a window here", PAD.toFloat(), (H - 14).toFloat(), text)
        }
    }

    private fun button(canvas: Canvas, id: Int, label: String) {
        val b = buttons[id] ?: return
        fill.color = if (flash == id) AiButtons.ACCENT else if (hover == id) 0xFF24323E.toInt() else 0xFF1B2832.toInt()
        canvas.drawRoundRect(b, 10f, 10f, fill)
        edge.color = if (hover == id) AiButtons.ACCENT else 0xFF3A4A54.toInt()
        canvas.drawRoundRect(b, 10f, 10f, edge)
        text.color = if (id == UNINSTALL && uninstallMode) 0xFFFF8A80.toInt() else AiButtons.WHITE
        text.textAlign = Paint.Align.CENTER; Fonts.text(text, if (label.length > 2) 15f else 20f)
        canvas.drawText(label, b.centerX(), b.centerY() + 7f, text)
    }

    private fun ellipsize(s: String, width: Float, p: Paint): String {
        if (p.measureText(s) <= width) return s
        var k = s.length
        while (k > 1 && p.measureText(s.substring(0, k) + "…") > width) k--
        return s.substring(0, k) + "…"
    }

    companion object {
        const val COLS = 3
        const val ROWS = 3
        const val PER_PAGE = COLS * ROWS
        const val PAD = 16
        const val TITLE_H = 72
        const val CELL_W = 168
        const val CELL_H = 150
        const val GAP = 12
        const val W = PAD * 2 + COLS * CELL_W + (COLS - 1) * GAP
        const val H = PAD + TITLE_H + ROWS * CELL_H + (ROWS - 1) * GAP + 36

        const val NONE = -1
        const val CLOSE = 1
        const val PAGE_BACK = 2
        const val PAGE_NEXT = 3
        const val REFRESH = 4
        const val UNINSTALL = 5
        const val APP_FIRST = 100
    }
}
