package io.github.glassesapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.View
import java.io.File

/**
 * What the CPU is really doing, read from the glasses' own counters.
 *
 * - Usage: Android hides /proc/stat from apps, but each core's idle states keep a running total of the time spent
 *   in them (/sys/devices/system/cpu/cpuN/cpuidle/stateK/time, microseconds), and those files are readable. Busy
 *   share = 1 - (idle time gained) / (time passed), per core, averaged over the cores. A core that has been asleep
 *   the whole interval only reports it when it wakes, so a core whose idle time and idle entries both stand still
 *   is taken to be doing what it did last time (asleep stays asleep), rather than shown as flat out.
 * - Speed: each core's current clock (scaling_cur_freq) against the chip's top clock (cpuinfo_max_freq). A fast
 *   clock is not a busy CPU: the glasses' governor keeps the clock high even when the cores are mostly idle.
 * - This app's own share, from its CPU time.
 */
class CpuReader {
    class Reading(
        /** Busy share of all the cores, 0..100, or -1 when the counters can't be read. */
        val usage: Float,
        /** Each core's busy share, 0..100 (-1 for one that couldn't be read). */
        val perCore: FloatArray,
        /** The cores' average clock and the chip's top clock, MHz (0 when hidden). */
        val clockMHz: Float,
        val topMHz: Float,
        /** This app's share of all the cores, 0..100, or -1 on the first reading. */
        val appUsage: Float,
        val cores: Int,
    ) {
        val usageOk get() = usage >= 0f
        val speedOk get() = clockMHz > 0f && topMHz > 0f
        /** The clock as a share of the top clock, 0..100. */
        val speedPercent get() = if (speedOk) (clockMHz * 100f / topMHz).coerceIn(0f, 100f) else 0f
    }

    private val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    private val lastIdle = LongArray(cores) { -1L }
    private val lastEntries = LongArray(cores) { -1L }
    private val lastCore = FloatArray(cores) { 0f }
    private var lastAt = 0L
    private var lastAppCpu = 0L
    private val stateFiles: Array<List<Pair<File, File>>> = Array(cores) { c ->
        val dir = File("/sys/devices/system/cpu/cpu$c/cpuidle")
        (dir.listFiles { f -> f.name.startsWith("state") }?.sortedBy { it.name } ?: emptyList())
            .map { File(it, "time") to File(it, "usage") }
    }
    private val topMHz: Float = (0 until cores).maxOfOrNull { c ->
        (readLong(File("/sys/devices/system/cpu/cpu$c/cpufreq/cpuinfo_max_freq")) ?: 0L) / 1000f
    } ?: 0f

    /** Takes a reading; usage is measured since the previous call (the first call's usage is -1). */
    fun read(): Reading {
        val now = SystemClock.elapsedRealtimeNanos() / 1000L  // microseconds, like the idle counters
        val wall = if (lastAt == 0L) 0L else now - lastAt
        val perCore = FloatArray(cores) { -1f }
        var sum = 0f; var n = 0
        for (c in 0 until cores) {
            var idle = 0L; var entries = 0L; var ok = stateFiles[c].isNotEmpty()
            for ((timeFile, usageFile) in stateFiles[c]) {
                val t = readLong(timeFile); val u = readLong(usageFile)
                if (t == null) { ok = false; break }
                idle += t; entries += u ?: 0L
            }
            if (!ok) { lastIdle[c] = -1L; continue }
            if (wall > 0 && lastIdle[c] >= 0) {
                val gained = idle - lastIdle[c]
                val busy = if (gained == 0L && entries == lastEntries[c]) lastCore[c]  // no word from the core: as it was
                    else (100f * (1f - gained.toFloat() / wall)).coerceIn(0f, 100f)
                perCore[c] = busy
                lastCore[c] = busy
                sum += busy; n++
            }
            lastIdle[c] = idle; lastEntries[c] = entries
        }
        var clock = 0f; var clocks = 0
        for (c in 0 until cores) {
            val f = readLong(File("/sys/devices/system/cpu/cpu$c/cpufreq/scaling_cur_freq")) ?: continue
            clock += f / 1000f; clocks++
        }
        val appCpu = Process.getElapsedCpuTime()  // milliseconds
        val app = if (wall > 0) ((appCpu - lastAppCpu) * 1000f * 100f / wall / cores).coerceIn(0f, 100f) else -1f
        lastAppCpu = appCpu
        lastAt = now
        return Reading(if (n > 0) sum / n else -1f, perCore, if (clocks > 0) clock / clocks else 0f, topMHz, app, cores)
    }

    private fun readLong(f: File): Long? = runCatching { f.readText().trim().toLong() }.getOrNull()
}

/**
 * Reads the CPU every [intervalMs] on its own thread while started, and hands each reading to [onReading] on the
 * main thread. Keeps the last [HISTORY] usage readings for the widgets' trace.
 */
class CpuMeter(private val onReading: (CpuReader.Reading) -> Unit) {
    @Volatile var intervalMs = 1000L
    @Volatile var latest: CpuReader.Reading? = null
        private set
    /** The last [HISTORY] usage readings, oldest first (main thread). */
    val history = ArrayDeque<Float>()
    private val main = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private val reader = CpuReader()
    val running get() = thread != null

    private val tick = object : Runnable {
        override fun run() {
            val r = runCatching { reader.read() }.getOrNull()
            if (r != null) {
                latest = r
                main.post {
                    if (r.usageOk) { history.addLast(r.usage); while (history.size > HISTORY) history.removeFirst() }
                    onReading(r)
                }
            }
            handler?.postDelayed(this, intervalMs)
        }
    }

    fun start() {
        if (thread != null) return
        val t = HandlerThread("cpu-meter", Process.THREAD_PRIORITY_BACKGROUND).also { it.start() }
        thread = t
        handler = Handler(t.looper).also { it.post(tick) }
    }

    fun stop() {
        handler?.removeCallbacksAndMessages(null)
        thread?.quitSafely()
        thread = null; handler = null
    }

    companion object { const val HISTORY = 40 }
}

/**
 * A widget on the bubble: CPU usage or CPU speed. Open, it is a small instrument (an arc, the reading, a line
 * under it, and for usage a trace of the last forty readings); minimised, a slim label with the reading. Tap it
 * to switch between the two; tap twice quickly (or say "move") to pick it up. Two views are made per widget, one
 * of each size, and the activity shows one or the other.
 */
class CpuWidget(context: Context, val kind: Int, val mini: Boolean, private val meter: CpuMeter) : View(context) {
    var hover = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var flash = false
        set(value) { field = value; invalidate() }
    var carried = false
        set(value) { if (field != value) { field = value; invalidate() } }

    val widthPx = W
    val heightPx = if (mini) MINI_H else H

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val arc = RectF()
    private val trace = Path()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(widthPx, heightPx)

    val title: String get() = if (kind == USAGE) "CPU use" else "CPU speed"

    private fun reading(r: CpuReader.Reading?): Pair<Float, Boolean> = when {
        r == null -> 0f to false
        kind == USAGE -> r.usage.coerceAtLeast(0f) to r.usageOk
        else -> r.speedPercent to r.speedOk
    }

    private fun big(r: CpuReader.Reading?): String = when {
        r == null -> "…"
        kind == USAGE -> if (r.usageOk) "%.0f%%".format(r.usage) else "—"
        else -> if (r.speedOk) "%.1f GHz".format(r.clockMHz / 1000f) else "—"
    }

    // Green while there is room, amber when busy, red when flat out (for speed: violet, since a high clock is normal).
    private fun colour(value: Float): Int = when {
        kind == SPEED -> PerfPanel.VIOLET
        value >= 85f -> PerfPanel.RED
        value >= 60f -> PerfPanel.AMBER
        else -> PerfPanel.GREEN_DIM
    }

    override fun onDraw(canvas: Canvas) {
        val r = meter.latest
        val (value, ok) = reading(r)
        // The card: graphite like the Explorer, a coloured edge for hover / carried / flash.
        box.set(2f, 2f, width - 2f, height - 2f)
        fill.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), PerfPanel.GRAPHITE_TOP, PerfPanel.GRAPHITE, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(box, 14f, 14f, fill)
        fill.shader = null
        if (flash) { fill.color = 0x55FFFFFF; canvas.drawRoundRect(box, 14f, 14f, fill) }
        stroke.strokeWidth = if (hover || carried) 3f else 2f
        stroke.color = when { carried -> AiButtons.YELLOW; hover -> PerfPanel.LAVENDER; else -> PerfPanel.SILVER_DIM }
        canvas.drawRoundRect(box, 14f, 14f, stroke)
        if (mini) drawMini(canvas, r, value, ok) else drawFull(canvas, r, value, ok)
    }

    private fun drawMini(canvas: Canvas, r: CpuReader.Reading?, value: Float, ok: Boolean) {
        val pad = 14f
        text.textAlign = Paint.Align.LEFT
        text.color = PerfPanel.LAVENDER; Fonts.text(text, 17f, true)
        canvas.drawText(title.uppercase(), pad, height / 2f + 6f, text)
        text.textAlign = Paint.Align.RIGHT
        text.color = if (ok) PerfPanel.WHITE else PerfPanel.SILVER_DIM; Fonts.text(text, 22f, true)
        canvas.drawText(big(r), width - pad, height / 2f + 8f, text)
        // A thin bar along the bottom edge.
        val y = height - 9f
        stroke.strokeWidth = 4f; stroke.color = PerfPanel.BUTTON
        canvas.drawLine(pad, y, width - pad, y, stroke)
        if (ok) { stroke.color = colour(value); canvas.drawLine(pad, y, pad + (width - 2 * pad) * value / 100f, y, stroke) }
    }

    private fun drawFull(canvas: Canvas, r: CpuReader.Reading?, value: Float, ok: Boolean) {
        val pad = 14f
        text.textAlign = Paint.Align.LEFT
        text.color = PerfPanel.LAVENDER; Fonts.text(text, 17f, true)
        canvas.drawText(title.uppercase(), pad, pad + 18f, text)
        text.textAlign = Paint.Align.RIGHT
        text.color = PerfPanel.SILVER_DIM; Fonts.text(text, 14f)
        canvas.drawText("tap: minimise", width - pad, pad + 16f, text)

        // The arc: 240 degrees, the reading's share of it lit.
        val cx = width / 2f
        val cy = pad + 30f + ARC_R + 6f
        arc.set(cx - ARC_R, cy - ARC_R, cx + ARC_R, cy + ARC_R)
        stroke.strokeWidth = 12f; stroke.color = PerfPanel.BUTTON
        canvas.drawArc(arc, START, SWEEP, false, stroke)
        if (ok) { stroke.color = colour(value); canvas.drawArc(arc, START, SWEEP * value / 100f, false, stroke) }
        text.textAlign = Paint.Align.CENTER
        text.color = if (ok) PerfPanel.WHITE else PerfPanel.SILVER_DIM; Fonts.text(text, 30f, true)
        canvas.drawText(big(r), cx, cy + 12f, text)

        // The line under it.
        text.color = PerfPanel.SILVER; Fonts.text(text, 15f)
        val words = when {
            r == null -> "reading…"
            kind == USAGE && !r.usageOk -> "the glasses hide the idle counters"
            kind == USAGE -> if (r.appUsage >= 0f) "this app %.0f%% · %d cores".format(r.appUsage, r.cores) else "${r.cores} cores"
            !r.speedOk -> "clock speeds hidden"
            else -> "%.0f%% of %.1f GHz top".format(r.speedPercent, r.topMHz / 1000f)
        }
        canvas.drawText(words, cx, cy + ARC_R * 0.62f + 22f, text)

        // Usage: a trace of the last readings. Speed: one bar per core.
        val top = height - pad - TRACE_H
        val left = pad; val right = width - pad
        fill.color = PerfPanel.ROW
        canvas.drawRoundRect(left, top, right, height - pad, 6f, 6f, fill)
        if (kind == USAGE) {
            val h = meter.history
            if (h.size >= 2) {
                trace.reset()
                val step = (right - left) / (CpuMeter.HISTORY - 1)
                val x0 = right - step * (h.size - 1)
                h.forEachIndexed { i, v ->
                    val x = x0 + step * i
                    val y = height - pad - 3f - (TRACE_H - 6f) * v / 100f
                    if (i == 0) trace.moveTo(x, y) else trace.lineTo(x, y)
                }
                stroke.strokeWidth = 2.5f; stroke.color = colour(h.last())
                canvas.drawPath(trace, stroke)
            }
        } else if (r != null) {
            val n = r.perCore.size
            val gap = 6f
            val bw = (right - left - gap * (n + 1)) / n
            for (i in 0 until n) {
                val busy = r.perCore[i]
                val x = left + gap + i * (bw + gap)
                if (busy >= 0f) {
                    fill.color = PerfPanel.VIOLET_DIM
                    val bh = (TRACE_H - 8f) * busy / 100f
                    canvas.drawRoundRect(x, height - pad - 4f - bh, x + bw, height - pad - 4f, 3f, 3f, fill)
                }
            }
            text.color = PerfPanel.SILVER_DIM; Fonts.text(text, 12f)
            canvas.drawText("busy per core", cx, top + 14f, text)
        }
    }

    companion object {
        const val USAGE = 0
        const val SPEED = 1
        const val W = 260
        const val H = 236
        const val MINI_H = 56
        private const val ARC_R = 58f
        private const val TRACE_H = 44f
        private const val START = 150f
        private const val SWEEP = 240f
    }
}
