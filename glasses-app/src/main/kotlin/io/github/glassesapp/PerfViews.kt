package io.github.glassesapp

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * The Performance Explorer's window: a graphite instrument panel with violet needles. Pages: the dashboard
 * (gauges), Files, Smart Cleanup, Profile, Tracking. Buttons are rectangles the head cursor lands on, as in the
 * Menu; the activity presses them ([press]) and does what crosses the window's edge ([Listener]).
 *
 * Drawing stays light for the glasses: the needles ease to new readings at a modest rate and only while they are
 * moving; nothing else animates. Power Saving turns even that off.
 */
class PerfPanel(context: Context, private val sampler: PerfSampler, private val files: FileBrowser, private val cleanup: Cleanup) : View(context) {
    interface Listener {
        fun close()
        fun profile(index: Int)
        fun openFile(e: FileBrowser.Entry)
        fun deleteFile(e: FileBrowser.Entry)
        fun clear(item: Cleanup.Item)
        fun release()
        /** The dashboard's Boost button: switches the boost on or off. */
        fun boost()
        /** The dashboard's Widgets button: the CPU widgets on the bubble, or not. */
        fun widgets()
        fun shortcut(intent: Intent)
        /** The Files page wants the storage permission: true when it is already there, else the activity asks. */
        fun storageAllowed(): Boolean
        fun trackingLines(): List<String>
    }

    var listener: Listener? = null
    var page = PAGE_DASHBOARD
        private set
    var hover = NONE
        set(value) { if (field != value) { field = value; invalidate() } }
    var flash = NONE
        set(value) { field = value; invalidate() }
    /** 0 Balanced, 1 Performance, 2 Power Saving (the activity keeps and applies it). */
    var profile = 0
        set(value) { field = value; invalidate() }
    /** Needles move smoothly (off in Power Saving). */
    var animate = true
    /** After a draw: a needle is still on its way (the activity redraws a few more times only while this is true). */
    var needlesMoving = false
        private set
    /** The picture being looked at full size on the Files page, or null. */
    private var preview: FileBrowser.Entry? = null
    private var previewBitmap: Bitmap? = null
    private var fileTop = 0  // the first row shown
    /** Boost is on, and what it did (shown under the health lines). */
    var boostOn = false
    /** The CPU widgets are on the bubble (the activity keeps and applies it). */
    var widgetsOn = false
        set(value) { field = value; invalidate() }
    var boostNote = ""
    private var cleanupNote = ""
    private var released = ""

    private val buttons = LinkedHashMap<Int, RectF>()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gauges = Array(4) { Gauge() }

    val widthPx = W
    val heightPx = H

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(W, H)

    init {
        files.onChanged = { invalidate() }
    }

    // ---- buttons ----

    fun buttonAt(x: Float, y: Float, snap: Float): Int {
        for ((id, r) in buttons) if (AiButtons.on(r, x, y, snap)) return id
        return NONE
    }

    /** Presses a button. What changes only this window is done here; the rest goes to the [Listener]. */
    fun press(id: Int) {
        val l = listener
        when {
            id == NONE -> return
            id == CLOSE -> l?.close()
            id == PAGE_NEXT || id == PAGE_BACK -> { page = (page + (if (id == PAGE_NEXT) 1 else PAGES.size - 1)) % PAGES.size; enterPage() }
            id in PLACE_FIRST until PLACE_FIRST + 4 -> { files.place = FileBrowser.Place.values()[id - PLACE_FIRST]; files.folder = null; fileTop = 0; preview = null; files.refresh() }
            id == FILES_UP -> { if (!files.up()) { files.folder = null; files.refresh() }; fileTop = 0 }
            id == FILES_PREV -> fileTop = (fileTop - FILE_ROWS).coerceAtLeast(0)
            id == FILES_NEXT -> if (fileTop + FILE_ROWS < files.entries.size) fileTop += FILE_ROWS
            id == PREVIEW_BACK -> { preview = null; previewBitmap = null }
            id == PREVIEW_OPEN -> preview?.let { l?.openFile(it) }
            id == PREVIEW_DELETE -> preview?.let { l?.deleteFile(it); preview = null; previewBitmap = null }
            id in FILE_FIRST until FILE_FIRST + FILE_ROWS -> files.entries.getOrNull(fileTop + id - FILE_FIRST)?.let { e ->
                if (e.isDir) { files.open(e); fileTop = 0 }
                else if (e.isImage || e.isVideo) { preview = e; previewBitmap = null }
                else l?.openFile(e)
            }
            id in FILE_DELETE_FIRST until FILE_DELETE_FIRST + FILE_ROWS -> files.entries.getOrNull(fileTop + id - FILE_DELETE_FIRST)?.let { if (!it.isDir) l?.deleteFile(it) }
            id == CLEAN_SCAN -> { cleanup.scan(); cleanupNote = if (cleanup.items.isEmpty()) "Nothing to clear: this app's caches are empty" else "${PerfSampler.bytes(cleanup.total)} in this app's own caches, all safe to clear" }
            id == CLEAN_RELEASE -> { l?.release() }
            id == BOOST -> l?.boost()
            id == WIDGETS -> l?.widgets()
            id in CLEAN_FIRST until CLEAN_FIRST + 6 -> cleanup.items.getOrNull(id - CLEAN_FIRST)?.let { l?.clear(it); cleanup.scan(); cleanupNote = "Cleared ${it.name}" }
            id in SHORTCUT_FIRST until SHORTCUT_FIRST + 6 -> cleanup.shortcuts().getOrNull(id - SHORTCUT_FIRST)?.let { l?.shortcut(it.second) }
            id in PROFILE_FIRST until PROFILE_FIRST + 3 -> l?.profile(id - PROFILE_FIRST)
        }
        hover = NONE
        layoutButtons()
        invalidate()
    }

    fun setReleased(words: String) { released = words; invalidate() }

    /** Opens on the dashboard; the sampler is the activity's to start. */
    fun opened() { page = PAGE_DASHBOARD; preview = null; enterPage() }

    private fun enterPage() {
        if (page == PAGE_FILES && listener?.storageAllowed() == true) files.refresh()
        if (page == PAGE_CLEANUP && cleanup.items.isEmpty()) { cleanup.scan(); cleanupNote = if (cleanup.items.isEmpty()) "This app's caches are empty" else "${PerfSampler.bytes(cleanup.total)} in this app's own caches" }
        layoutButtons()
        invalidate()
    }

    private fun layoutButtons() {
        buttons.clear()
        val right = (W - PAD).toFloat()
        buttons[CLOSE] = RectF(right - 44f, PAD + 6f, right, PAD + TITLE_H - 10f)
        buttons[PAGE_NEXT] = RectF(right - 44f - 8f - 56f, PAD + 6f, right - 44f - 8f, PAD + TITLE_H - 10f)
        buttons[PAGE_BACK] = RectF(right - 44f - 16f - 112f, PAD + 6f, right - 44f - 16f - 56f, PAD + TITLE_H - 10f)
        val top = (PAD + TITLE_H).toFloat()
        when (page) {
            PAGE_DASHBOARD -> {
                val radius = (W - 2 * PAD) / 2f * 0.36f
                val y = PAD + TITLE_H + 8f + 2 * (2 * radius + 86f) + 2f
                buttons[BOOST] = RectF(right - 180f, y, right, y + 40f)
                buttons[WIDGETS] = RectF(right - 180f - 8f - 170f, y, right - 188f, y + 40f)
            }
            PAGE_FILES -> {
                if (preview != null) {
                    val y = H - PAD - 48f
                    buttons[PREVIEW_BACK] = RectF(PAD.toFloat(), y, PAD + 120f, y + 44f)
                    buttons[PREVIEW_OPEN] = RectF(PAD + 132f, y, PAD + 132f + 200f, y + 44f)
                    buttons[PREVIEW_DELETE] = RectF(right - 120f, y, right, y + 44f)
                } else {
                    val tabW = (W - 2 * PAD - 3 * 6) / 4f
                    for (i in 0 until 4) buttons[PLACE_FIRST + i] = RectF(PAD + i * (tabW + 6f), top + 4f, PAD + i * (tabW + 6f) + tabW, top + 44f)
                    val navY = top + 52f
                    buttons[FILES_UP] = RectF(PAD.toFloat(), navY, PAD + 72f, navY + 36f)
                    buttons[FILES_PREV] = RectF(right - 152f, navY, right - 80f, navY + 36f)
                    buttons[FILES_NEXT] = RectF(right - 72f, navY, right, navY + 36f)
                    var y = navY + 44f
                    for (i in 0 until FILE_ROWS) {
                        val e = files.entries.getOrNull(fileTop + i) ?: break
                        buttons[FILE_FIRST + i] = RectF(PAD.toFloat(), y, right - (if (e.isDir) 0f else 52f), y + FILE_ROW - 4f)
                        if (!e.isDir) buttons[FILE_DELETE_FIRST + i] = RectF(right - 44f, y + 8f, right, y + FILE_ROW - 12f)
                        y += FILE_ROW
                    }
                }
            }
            PAGE_CLEANUP -> {
                buttons[CLEAN_SCAN] = RectF(PAD.toFloat(), top + 8f, PAD + 150f, top + 52f)
                buttons[CLEAN_RELEASE] = RectF(PAD + 162f, top + 8f, PAD + 162f + 220f, top + 52f)
                var y = top + 120f
                for (i in cleanup.items.indices.take(6)) { buttons[CLEAN_FIRST + i] = RectF(right - 110f, y, right, y + 40f); y += 48f }
                y += 60f
                for (i in cleanup.shortcuts().indices.take(6)) { buttons[SHORTCUT_FIRST + i] = RectF(PAD.toFloat(), y, right, y + 40f); y += 46f }
            }
            PAGE_PROFILE -> {
                var y = top + 16f
                for (i in 0 until 3) { buttons[PROFILE_FIRST + i] = RectF(PAD.toFloat(), y, right, y + 120f); y += 132f }
            }
        }
    }

    // ---- drawing ----

    override fun onDraw(canvas: Canvas) {
        // The panel: graphite with a blue-grey cast, a thin silver edge.
        fill.shader = LinearGradient(0f, 0f, 0f, H.toFloat(), GRAPHITE_TOP, GRAPHITE, Shader.TileMode.CLAMP)
        val r = RectF(1f, 1f, W - 1f, H - 1f)
        canvas.drawRoundRect(r, 18f, 18f, fill)
        fill.shader = null
        stroke.strokeWidth = 2f; stroke.color = SILVER_DIM
        canvas.drawRoundRect(r, 18f, 18f, stroke)

        // Title row.
        text.color = WHITE; text.textAlign = Paint.Align.LEFT; Fonts.text(text, 26f, true)
        canvas.drawText("Performance Explorer", PAD.toFloat(), PAD + 36f, text)
        text.color = LAVENDER; Fonts.text(text, 17f)
        canvas.drawText(PAGES[page] + "  ·  ${page + 1}/${PAGES.size}", PAD.toFloat(), PAD + 62f, text)
        button(canvas, PAGE_BACK, "◀"); button(canvas, PAGE_NEXT, "▶"); button(canvas, CLOSE, "✕")

        when (page) {
            PAGE_DASHBOARD -> drawDashboard(canvas)
            PAGE_FILES -> if (preview != null) drawPreview(canvas) else drawFiles(canvas)
            PAGE_CLEANUP -> drawCleanup(canvas)
            PAGE_PROFILE -> drawProfile(canvas)
            PAGE_TRACKING -> drawTracking(canvas)
        }
    }

    private fun button(canvas: Canvas, id: Int, label: String, on: Boolean = false, dim: Boolean = false) {
        val b = buttons[id] ?: return
        fill.color = when { flash == id -> WHITE; on -> VIOLET; hover == id -> VIOLET_DIM; else -> BUTTON }
        canvas.drawRoundRect(b, 10f, 10f, fill)
        stroke.strokeWidth = 2f; stroke.color = when { hover == id || on -> LAVENDER; else -> SILVER_DIM }
        canvas.drawRoundRect(b, 10f, 10f, stroke)
        text.color = when { flash == id -> GRAPHITE; dim -> SILVER_DIM; else -> WHITE }
        text.textAlign = Paint.Align.CENTER; Fonts.text(text, 18f, on)
        canvas.drawText(label, b.centerX(), b.centerY() + 7f, text)
    }

    private fun line(canvas: Canvas, x: Float, y: Float, s: String, size: Float = 17f, colour: Int = SILVER, bold: Boolean = false) {
        text.color = colour; text.textAlign = Paint.Align.LEFT; Fonts.text(text, size, bold)
        canvas.drawText(s, x, y, text)
    }

    private fun drawDashboard(canvas: Canvas) {
        val s = sampler.latest
        val top = PAD + TITLE_H + 8f
        val cell = (W - 2 * PAD) / 2f
        val radius = cell * 0.36f
        val still = animate
        // Four instruments: CPU use (with its speed under it), RAM, battery, storage.
        val readings = listOf(
            Triple("CPU USE", s?.cpuUse ?: PerfSampler.Reading.NONE, s?.let {
                val speed = if (it.clockMHz > 0f && it.topMHz > 0f) "speed %.1f of %.1f GHz".format(it.clockMHz / 1000f, it.topMHz / 1000f) else "speed hidden"
                if (it.cpuUse.ok) speed else it.cpuUse.note + " · " + speed
            } ?: "reading…"),
            Triple("RAM", s?.let { PerfSampler.Reading(it.ramUsedPercent) } ?: PerfSampler.Reading.NONE,
                s?.let { "${PerfSampler.bytes(it.ramTotal - it.ramAvail)} of ${PerfSampler.bytes(it.ramTotal)}" } ?: "reading…"),
            Triple("BATTERY", s?.batteryPercent ?: PerfSampler.Reading.NONE,
                s?.let { (if (it.batteryPercent.ok) "%.0f%%".format(it.batteryPercent.value) else "?") + (if (it.charging) " · charging" else " · ${it.plugged}") + (if (it.batteryTempC.ok) " · %.1f°C".format(it.batteryTempC.value) else "") } ?: "reading…"),
            Triple("STORAGE", s?.let { PerfSampler.Reading(it.storageUsedPercent) } ?: PerfSampler.Reading.NONE,
                s?.let { "${PerfSampler.bytes(it.storageAvail)} free of ${PerfSampler.bytes(it.storageTotal)}" } ?: "reading…"),
        )
        var moving = false
        for (i in 0 until 4) {
            val cx = PAD + cell * (i % 2) + cell / 2
            val cy = top + radius + 30f + (i / 2) * (2 * radius + 86f)
            val (label, reading, words) = readings[i]
            val g = gauges[i]
            g.target = if (reading.ok) reading.value else 0f
            if (still) { if (g.step()) moving = true } else g.shown = g.target
            g.draw(canvas, cx, cy, radius, label, if (reading.ok) "%.0f".format(g.shown) else "—", words, reading.ok, i == 2 && reading.ok && reading.value < 20f)
        }
        // System health, under the instruments.
        var y = top + 2 * (2 * radius + 86f) + 26f
        line(canvas, PAD.toFloat(), y, "SYSTEM HEALTH", 15f, LAVENDER, true); y += 26f
        button(canvas, BOOST, if (boostOn) "Boost on · undo" else "Boost", on = boostOn)
        button(canvas, WIDGETS, if (widgetsOn) "Widgets on" else "Widgets off", on = widgetsOn)
        if (s == null) line(canvas, PAD.toFloat(), y, "Reading the instruments…")
        else {
            line(canvas, PAD.toFloat(), y, "This app's processor share: " + (if (s.appCpu.ok) "%.0f%%".format(s.appCpu.value) else s.appCpu.note) + " of ${s.cores} cores · its memory ${PerfSampler.bytes(s.appRam)}"); y += 24f
            line(canvas, PAD.toFloat(), y, "Memory pressure: ${s.pressure}", 17f, if (s.lowMemory) AMBER else SILVER); y += 24f
            line(canvas, PAD.toFloat(), y, "Thermal: ${s.thermalWords}", 17f, if (s.thermal >= android.os.PowerManager.THERMAL_STATUS_SEVERE) RED else if (s.thermal >= android.os.PowerManager.THERMAL_STATUS_LIGHT) AMBER else SILVER); y += 24f
            line(canvas, PAD.toFloat(), y, "GPU load: unavailable (Android keeps it from apps)", 15f, SILVER_DIM); y += 22f
            line(canvas, PAD.toFloat(), y, boostNote.ifEmpty { "Boost: frees memory, drops other apps' idle processes, puts this app's drawing first" }, 14f, if (boostOn) GREEN_DIM else SILVER_DIM)
        }
        needlesMoving = moving  // the activity redraws the panel a few more times while a needle moves
    }

    private fun drawFiles(canvas: Canvas) {
        if (listener?.storageAllowed() != true) {
            line(canvas, PAD.toFloat(), PAD + TITLE_H + 60f, "The storage permission is needed to show the glasses' files.", 18f, WHITE)
            line(canvas, PAD.toFloat(), PAD + TITLE_H + 90f, "Allow it in the dialog, or in Settings > Apps > Glasses App.", 16f, SILVER)
            return
        }
        for (i in 0 until 4) button(canvas, PLACE_FIRST + i, FileBrowser.Place.values()[i].title.substringBefore(" &"), on = files.place.ordinal == i)
        button(canvas, FILES_UP, "▲ Up", dim = files.place != FileBrowser.Place.FOLDERS)
        button(canvas, FILES_PREV, "◀", dim = fileTop == 0)
        button(canvas, FILES_NEXT, "▶", dim = fileTop + FILE_ROWS >= files.entries.size)
        val navY = PAD + TITLE_H + 52f
        line(canvas, PAD + 84f, navY + 25f, if (files.loading) "Reading…" else files.note.ifEmpty { "${files.entries.size} items · ${fileTop + 1}–${minOf(fileTop + FILE_ROWS, files.entries.size)}" }, 14f, SILVER_DIM)
        var y = navY + 44f
        val right = (W - PAD).toFloat()
        for (i in 0 until FILE_ROWS) {
            val e = files.entries.getOrNull(fileTop + i) ?: break
            val id = FILE_FIRST + i
            val r = RectF(PAD.toFloat(), y, right - (if (e.isDir) 0f else 52f), y + FILE_ROW - 4f)
            fill.color = if (hover == id) VIOLET_DIM else if (flash == id) WHITE else ROW
            canvas.drawRoundRect(r, 8f, 8f, fill)
            // Thumbnail, or a glyph.
            val tr = RectF(r.left + 6f, r.top + 4f, r.left + 6f + FILE_ROW - 12f, r.bottom - 4f)
            val bmp = files.thumbnail(e)
            if (bmp != null) canvas.drawBitmap(bmp, null, tr, null)
            else {
                fill.color = if (e.isDir) VIOLET_DIM else BUTTON
                canvas.drawRoundRect(tr, 6f, 6f, fill)
                text.color = LAVENDER; text.textAlign = Paint.Align.CENTER; Fonts.text(text, 20f, true)
                canvas.drawText(if (e.isDir) "▰" else if (e.isVideo) "▶" else if (e.isImage) "▣" else "≡", tr.centerX(), tr.centerY() + 8f, text)
            }
            text.textAlign = Paint.Align.LEFT
            text.color = WHITE; Fonts.text(text, 17f)
            canvas.drawText(ellipsize(e.name, r.width() - FILE_ROW - 20f, text), tr.right + 10f, r.top + 26f, text)
            text.color = SILVER_DIM; Fonts.text(text, 14f)
            canvas.drawText(e.detail, tr.right + 10f, r.top + 48f, text)
            if (!e.isDir) button(canvas, FILE_DELETE_FIRST + i, "✕")
            y += FILE_ROW
        }
        if (files.entries.isEmpty() && !files.loading) line(canvas, PAD.toFloat(), y + 30f, "Nothing here", 17f, SILVER_DIM)
    }

    private fun drawPreview(canvas: Canvas) {
        val e = preview ?: return
        val top = PAD + TITLE_H + 8f
        val area = RectF(PAD.toFloat(), top, W - PAD.toFloat(), H - PAD - 64f)
        fill.color = Color.BLACK
        canvas.drawRoundRect(area, 10f, 10f, fill)
        val bmp = previewBitmap ?: files.thumbnail(e)?.also { previewBitmap = it }
        if (bmp != null) {
            val scale = minOf((area.width() - 16f) / bmp.width, (area.height() - 60f) / bmp.height)
            val w = bmp.width * scale; val h = bmp.height * scale
            val dst = RectF(area.centerX() - w / 2, area.top + 8f, area.centerX() + w / 2, area.top + 8f + h)
            canvas.drawBitmap(bmp, null, dst, null)
        } else line(canvas, area.centerX() - 40f, area.centerY(), "Loading…", 16f, SILVER_DIM)
        text.color = WHITE; text.textAlign = Paint.Align.LEFT; Fonts.text(text, 16f)
        canvas.drawText(ellipsize(e.name, area.width() - 20f, text), area.left + 10f, area.bottom - 30f, text)
        line(canvas, area.left + 10f, area.bottom - 10f, e.detail + (if (e.isVideo) " · video: Open plays it in the glasses' player" else ""), 13f, SILVER_DIM)
        button(canvas, PREVIEW_BACK, "◀ Back"); button(canvas, PREVIEW_OPEN, if (e.isVideo) "▶ Play" else "Open"); button(canvas, PREVIEW_DELETE, "Delete")
    }

    private fun drawCleanup(canvas: Canvas) {
        val s = sampler.latest
        val top = PAD + TITLE_H
        button(canvas, CLEAN_SCAN, "Scan"); button(canvas, CLEAN_RELEASE, "Release resources")
        var y = top + 80f
        line(canvas, PAD.toFloat(), y, if (s == null) "Memory: reading…" else "Memory: ${PerfSampler.bytes(s.ramAvail)} free of ${PerfSampler.bytes(s.ramTotal)} · pressure ${s.pressure}", 16f, if (s?.lowMemory == true) AMBER else SILVER); y += 22f
        line(canvas, PAD.toFloat(), y, cleanupNote.ifEmpty { "Scan looks at the caches this app controls; nothing is deleted until you choose." }, 15f, SILVER_DIM)
        y = top + 120f
        if (cleanup.items.isEmpty()) { line(canvas, PAD.toFloat(), y + 26f, "Nothing of this app's to clear.", 16f, SILVER_DIM); y += 48f }
        for ((i, item) in cleanup.items.withIndex().take(6)) {
            line(canvas, PAD.toFloat(), y + 18f, item.name + " · " + PerfSampler.bytes(item.bytes), 17f, WHITE)
            line(canvas, PAD.toFloat(), y + 36f, item.safe, 13f, GREEN_DIM)
            button(canvas, CLEAN_FIRST + i, "Clear")
            y += 48f
        }
        y += 14f
        line(canvas, PAD.toFloat(), y, if (released.isEmpty()) "Release lets go of this app's own spare memory (thumbnails, caches). Android manages the rest itself." else released, 14f, SILVER_DIM); y += 20f
        line(canvas, PAD.toFloat(), y, "Other apps' caches, force-stopping and system memory need Android's own screens (no root on these glasses):", 14f, SILVER_DIM); y += 26f
        for ((i, sc) in cleanup.shortcuts().withIndex().take(6)) { button(canvas, SHORTCUT_FIRST + i, sc.first); y += 46f }
    }

    private fun drawProfile(canvas: Canvas) {
        val names = listOf("Balanced", "Performance", "Power Saving")
        val words = listOf(
            listOf("Instruments read once a second, needles ease.", "Everything else as you set it."),
            listOf("Instruments read every 2 s; the picture comes first.", "Needles ease; the app does nothing it needn't. Suggested: Hand tracking off while you don't pinch."),
            listOf("Instruments read every 5 s, needles jump, no easing.", "Suggested: Phone detail Normal, Hand off, Steady on. Battery saver is in Android's settings (Cleanup page)."),
        )
        for (i in 0 until 3) {
            val b = buttons[PROFILE_FIRST + i] ?: continue
            val on = profile == i
            fill.color = when { flash == PROFILE_FIRST + i -> WHITE; on -> VIOLET_DEEP; hover == PROFILE_FIRST + i -> VIOLET_DIM; else -> ROW }
            canvas.drawRoundRect(b, 12f, 12f, fill)
            stroke.strokeWidth = if (on) 3f else 2f; stroke.color = if (on) LAVENDER else SILVER_DIM
            canvas.drawRoundRect(b, 12f, 12f, stroke)
            line(canvas, b.left + 16f, b.top + 34f, names[i] + if (on) "  ·  in use" else "", 21f, WHITE, true)
            line(canvas, b.left + 16f, b.top + 64f, words[i][0], 15f, SILVER)
            line(canvas, b.left + 16f, b.top + 88f, words[i][1], 14f, SILVER_DIM)
        }
        line(canvas, PAD.toFloat(), H - PAD - 40f, "A profile changes only what this app controls. The suggestions are yours to set in the Menu.", 14f, SILVER_DIM)
    }

    private fun drawTracking(canvas: Canvas) {
        var y = PAD + TITLE_H + 34f
        line(canvas, PAD.toFloat(), y, "TRACKING DIAGNOSTICS", 15f, LAVENDER, true); y += 30f
        for (l in listener?.trackingLines() ?: emptyList()) {
            val bold = l.endsWith(":")
            line(canvas, PAD.toFloat(), y, l, if (bold) 17f else 16f, if (bold) WHITE else SILVER, bold); y += 26f
        }
        line(canvas, PAD.toFloat(), H - PAD - 40f, "Read-only: this page changes nothing about the tracking.", 14f, SILVER_DIM)
    }

    private fun ellipsize(s: String, width: Float, p: Paint): String {
        if (p.measureText(s) <= width) return s
        var n = s.length
        while (n > 1 && p.measureText(s.substring(0, n) + "…") > width) n--
        return s.substring(0, n) + "…"
    }

    /** One round instrument: a recessed graphite face with a metallic rim, ticks, a violet arc and an illuminated needle. */
    private class Gauge {
        var target = 0f
        var shown = 0f
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val needle = Path()
        private val arc = RectF()
        // The rim, face and ticks never change: drawn once into a bitmap, then copied each frame.
        private var face: Bitmap? = null
        private var faceR = 0f

        private var capShader: RadialGradient? = null
        private var capKey = 0f
        private fun cap(cx: Float, cy: Float, r: Float): RadialGradient {
            val key = cx * 7919f + cy * 104729f + r
            capShader?.let { if (capKey == key) return it }
            return RadialGradient(cx, cy, r * 0.12f, 0xFFC9CFD6.toInt(), 0xFF5B6570.toInt(), Shader.TileMode.CLAMP).also { capShader = it; capKey = key }
        }

        /** Eases the needle toward the reading; true while it is still moving. */
        fun step(): Boolean {
            val gap = target - shown
            if (abs(gap) < 0.15f) { shown = target; return false }
            shown += gap * 0.22f
            return true
        }

        // The unchanging part of the instrument, drawn once: the brushed rim, the dark gap, the recessed face, the
        // ticks and the scale's groove, in a bitmap just big enough for the dial.
        private fun face(r: Float): Bitmap {
            face?.let { if (faceR == r) return it }
            val size = (2 * r + 4).toInt()
            val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val cx = size / 2f; val cy = size / 2f
            fill.shader = SweepGradient(cx, cy, intArrayOf(0xFF9AA3AD.toInt(), 0xFF4A525B.toInt(), 0xFFB9C2CC.toInt(), 0xFF5B6570.toInt(), 0xFF9AA3AD.toInt()), null)
            c.drawCircle(cx, cy, r, fill)
            fill.shader = null
            fill.color = 0xFF14171C.toInt()
            c.drawCircle(cx, cy, r * 0.93f, fill)
            fill.shader = RadialGradient(cx - r * 0.25f, cy - r * 0.3f, r * 1.3f, intArrayOf(0xFF3A3F4A.toInt(), 0xFF22262E.toInt(), 0xFF171A20.toInt()), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, r * 0.89f, fill)
            fill.shader = null
            arc.set(cx - r * 0.74f, cy - r * 0.74f, cx + r * 0.74f, cy + r * 0.74f)
            stroke.strokeWidth = r * 0.06f; stroke.color = 0xFF2E333C.toInt()
            c.drawArc(arc, START, SWEEP, false, stroke)
            stroke.strokeWidth = 2f
            for (i in 0..10) {  // ticks every 10, longer every 50
                val a = Math.toRadians((START + SWEEP * i / 10f).toDouble())
                val long = i % 5 == 0
                val r1 = r * (if (long) 0.60f else 0.64f); val r2 = r * 0.68f
                stroke.color = if (long) SILVER else SILVER_DIM
                c.drawLine(cx + (r1 * cos(a)).toFloat(), cy + (r1 * sin(a)).toFloat(), cx + (r2 * cos(a)).toFloat(), cy + (r2 * sin(a)).toFloat(), stroke)
            }
            // The cap's shading is fixed too.
            fill.shader = RadialGradient(cx, cy, r * 0.12f, 0xFFC9CFD6.toInt(), 0xFF5B6570.toInt(), Shader.TileMode.CLAMP)
            face = b; faceR = r
            return b
        }

        fun draw(canvas: Canvas, cx: Float, cy: Float, r: Float, label: String, big: String, words: String, ok: Boolean, warn: Boolean) {
            val f = face(r)
            canvas.drawBitmap(f, cx - f.width / 2f, cy - f.height / 2f, null)
            // Scale: 240 degrees from 150 (lower left) round to 30 (lower right).
            arc.set(cx - r * 0.74f, cy - r * 0.74f, cx + r * 0.74f, cy + r * 0.74f)
            if (ok) {
                stroke.strokeWidth = r * 0.06f; stroke.color = if (warn) AMBER else VIOLET
                canvas.drawArc(arc, START, SWEEP * (shown / 100f).coerceIn(0f, 1f), false, stroke)
            }
            // Needle with a soft glow (a wide translucent stroke under it: cheaper than a shadow), and its cap.
            if (ok) {
                val a = Math.toRadians((START + SWEEP * (shown / 100f).coerceIn(0f, 1f)).toDouble())
                val tipX = cx + (r * 0.62f * cos(a)).toFloat(); val tipY = cy + (r * 0.62f * sin(a)).toFloat()
                stroke.strokeWidth = r * 0.09f; stroke.color = 0x33B388FF
                canvas.drawLine(cx, cy, tipX, tipY, stroke)
                val side = Math.toRadians(90.0)
                val bx = (r * 0.05f * cos(a + side)).toFloat(); val by = (r * 0.05f * sin(a + side)).toFloat()
                needle.reset()
                needle.moveTo(tipX, tipY); needle.lineTo(cx + bx, cy + by); needle.lineTo(cx - bx, cy - by); needle.close()
                fill.shader = null; fill.color = LAVENDER
                canvas.drawPath(needle, fill)
            }
            fill.shader = cap(cx, cy, r)
            canvas.drawCircle(cx, cy, r * 0.11f, fill)
            fill.shader = null
            // Reading and label.
            text.color = if (ok) WHITE else SILVER_DIM; Fonts.text(text, r * 0.30f, true)
            canvas.drawText(big + if (ok) "%" else "", cx, cy + r * 0.46f, text)
            text.color = LAVENDER; Fonts.text(text, r * 0.13f, true)
            canvas.drawText(label, cx, cy - r * 0.28f, text)
            text.color = SILVER; Fonts.text(text, 14f)
            canvas.drawText(words, cx, cy + r + 24f, text)
        }
    }

    companion object {
        private const val START = 150f
        private const val SWEEP = 240f
        const val W = 560
        const val H = 820
        const val PAD = 16
        const val TITLE_H = 72
        const val FILE_ROW = 64f
        const val FILE_ROWS = 8

        const val PAGE_DASHBOARD = 0
        const val PAGE_FILES = 1
        const val PAGE_CLEANUP = 2
        const val PAGE_PROFILE = 3
        const val PAGE_TRACKING = 4
        val PAGES = listOf("Dashboard", "Files", "Smart Cleanup", "Profile", "Tracking")

        const val NONE = -1
        const val CLOSE = 1
        const val PAGE_BACK = 2
        const val PAGE_NEXT = 3
        const val PLACE_FIRST = 10       // 10..13
        const val FILES_UP = 20
        const val FILES_PREV = 21
        const val FILES_NEXT = 22
        const val PREVIEW_BACK = 23
        const val PREVIEW_OPEN = 24
        const val PREVIEW_DELETE = 25
        const val FILE_FIRST = 100        // 100..107
        const val FILE_DELETE_FIRST = 120 // 120..127
        const val CLEAN_SCAN = 30
        const val CLEAN_RELEASE = 31
        const val CLEAN_FIRST = 40        // 40..45
        const val SHORTCUT_FIRST = 50     // 50..55
        const val PROFILE_FIRST = 60      // 60..62
        const val BOOST = 70
        const val WIDGETS = 71

        // The palette: graphite with a blue-grey cast, violet, lavender, silver; restrained status colours.
        const val GRAPHITE = 0xFF1C2027.toInt()
        const val GRAPHITE_TOP = 0xFF262B34.toInt()
        const val ROW = 0xFF252A33.toInt()
        const val BUTTON = 0xFF2E3440.toInt()
        const val VIOLET = 0xFF7C4DFF.toInt()
        const val VIOLET_DEEP = 0xFF4527A0.toInt()
        const val VIOLET_DIM = 0xFF4A3B7A.toInt()
        const val LAVENDER = 0xFFB388FF.toInt()
        const val SILVER = 0xFFB8C0CA.toInt()
        const val SILVER_DIM = 0xFF7A838F.toInt()
        const val WHITE = 0xFFF5F7FA.toInt()
        const val GREEN_DIM = 0xFF66BB6A.toInt()
        const val AMBER = 0xFFFFB74D.toInt()
        const val RED = 0xFFEF5350.toInt()
    }
}
