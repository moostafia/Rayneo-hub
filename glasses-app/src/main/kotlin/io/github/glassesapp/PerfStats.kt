package io.github.glassesapp

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import java.io.File

/**
 * What the Performance Explorer's instruments show, read from the glasses themselves. Nothing here is made up: a
 * reading Android keeps from apps is reported as unavailable ([Reading.ok] false) and the instrument says so.
 *
 * - CPU: Android has hidden /proc/stat from apps since Android 8, so system-wide use is worked out from the
 *   cores' idle counters instead ([CpuReader]); the clock speed is shown beside it, as a speed and not as a load
 *   (the glasses keep the clock high even when the cores are mostly idle). This app's own share too.
 * - RAM: the system's total, available and low-memory threshold ([ActivityManager.getMemoryInfo]) and this app's own.
 * - Battery: level, charging, temperature, from the sticky battery broadcast.
 * - Storage: the data partition.
 * - Thermal: [PowerManager.getCurrentThermalStatus].
 * - GPU: Android gives apps no load figure for it; only its name (from the renderer) could be shown.
 *
 * Sampling runs on its own thread at the interval the profile sets, and stops when the window is closed.
 */
class PerfSampler(private val context: Context) {
    class Reading(val value: Float, val ok: Boolean = true, val note: String = "") {
        companion object { val NONE = Reading(0f, false, "unavailable") }
    }

    class Snapshot(
        val at: Long,
        /** This app's share of the processor, 0..100 (all cores = 100). */
        val appCpu: Reading,
        /** The cores' clock speed as a share of their top speed, 0..100, averaged over the cores. */
        val clock: Reading,
        /** System-wide CPU use, 0..100, from the idle counters ([CpuReader]). */
        val cpuUse: Reading,
        /** The cores' average clock and the chip's top clock, MHz (0 when hidden). */
        val clockMHz: Float,
        val topMHz: Float,
        val cores: Int,
        val ramTotal: Long, val ramAvail: Long, val ramThreshold: Long, val lowMemory: Boolean,
        /** This app's memory (PSS), bytes. */
        val appRam: Long,
        val batteryPercent: Reading, val charging: Boolean, val batteryTempC: Reading, val plugged: String,
        val storageTotal: Long, val storageAvail: Long,
        /** [PowerManager.THERMAL_STATUS_NONE] .. SHUTDOWN, or -1 when unknown. */
        val thermal: Int,
    ) {
        val ramUsedPercent: Float get() = if (ramTotal > 0) (ramTotal - ramAvail) * 100f / ramTotal else 0f
        val storageUsedPercent: Float get() = if (storageTotal > 0) (storageTotal - storageAvail) * 100f / storageTotal else 0f
        /** Memory pressure in words: how close the system is to killing background apps. */
        val pressure: String get() = when {
            lowMemory -> "high: Android is short of memory"
            ramThreshold > 0 && ramAvail < ramThreshold * 2 -> "rising: near the low-memory line"
            else -> "normal"
        }
        val thermalWords: String get() = when (thermal) {
            PowerManager.THERMAL_STATUS_NONE -> "cool"
            PowerManager.THERMAL_STATUS_LIGHT -> "light throttling"
            PowerManager.THERMAL_STATUS_MODERATE -> "moderate throttling"
            PowerManager.THERMAL_STATUS_SEVERE -> "severe throttling"
            PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutting down"
            else -> "unavailable"
        }
    }

    @Volatile var latest: Snapshot? = null
        private set
    /** Called on the main thread with each new snapshot. */
    @Volatile var onSample: ((Snapshot) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    @Volatile private var intervalMs = 1000L
    private var lastCpuMs = 0L
    private var lastWallMs = 0L
    private var pssCount = 0
    private var lastPss = 0L
    private val cpu = CpuReader()
    private var cpuReads = 0

    fun start(intervalMs: Long) {
        this.intervalMs = intervalMs
        if (thread != null) return
        val t = HandlerThread("perf-sampler", Process.THREAD_PRIORITY_BACKGROUND).also { it.start() }
        thread = t
        handler = Handler(t.looper).also { it.post(tick) }
        Log.i(TAG, "performance explorer: sampling every $intervalMs ms")
    }

    fun setInterval(ms: Long) { intervalMs = ms }

    fun stop() {
        handler?.removeCallbacksAndMessages(null)
        thread?.quitSafely()
        thread = null; handler = null
        lastCpuMs = 0L
        Log.i(TAG, "performance explorer: sampling stopped")
    }

    private val tick = object : Runnable {
        override fun run() {
            val s = runCatching { sample() }.onFailure { Log.w(TAG, "performance explorer: sample failed: $it") }.getOrNull()
            if (s != null) { latest = s; main.post { onSample?.invoke(s) } }
            handler?.postDelayed(this, intervalMs)
        }
    }

    private fun sample(): Snapshot {
        val now = SystemClock.elapsedRealtime()
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        // This app's processor share: its CPU time over the wall time since the last sample, over the cores.
        val cpuMs = Process.getElapsedCpuTime()
        val appCpu = if (lastWallMs == 0L) Reading(0f, false, "measuring…") else {
            val wall = (now - lastWallMs).coerceAtLeast(1L)
            Reading(((cpuMs - lastCpuMs) * 100f / wall / cores).coerceIn(0f, 100f))
        }
        lastCpuMs = cpuMs; lastWallMs = now
        val clock = clockShare(cores)
        val c = cpu.read()
        val cpuUse = if (c.usageOk) Reading(c.usage) else Reading(0f, false, if (cpuReads++ == 0) "measuring…" else "idle counters hidden")

        val am = context.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        // This app's own memory: Debug.getPss walks the process's memory maps, the one costly reading here, so
        // it is taken every fifth sample and remembered between.
        if (pssCount++ % 5 == 0) lastPss = Debug.getPss() * 1024L
        val appRam = lastPss

        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val percent = if (level >= 0 && scale > 0) Reading(level * 100f / scale) else Reading.NONE
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val temp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val tempC = if (temp != Int.MIN_VALUE && temp > -1000) Reading(temp / 10f) else Reading.NONE
        val plugged = when (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) {
            BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            BatteryManager.BATTERY_PLUGGED_AC -> "charger"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
            0 -> "unplugged"
            else -> "plugged in"
        }

        val fs = StatFs(Environment.getDataDirectory().path)
        val thermal = runCatching { context.getSystemService(PowerManager::class.java).currentThermalStatus }.getOrDefault(-1)

        return Snapshot(now, appCpu, clock, cpuUse, c.clockMHz, c.topMHz, cores, mi.totalMem, mi.availMem, mi.threshold, mi.lowMemory, appRam,
            percent, charging, tempC, plugged, fs.totalBytes, fs.availableBytes, thermal)
    }

    // The cores' current clock over their top clock, averaged; unavailable where the files can't be read.
    private fun clockShare(cores: Int): Reading {
        var sum = 0f; var n = 0
        for (i in 0 until cores) {
            val dir = File("/sys/devices/system/cpu/cpu$i/cpufreq")
            val cur = readLong(File(dir, "scaling_cur_freq")) ?: continue
            val max = readLong(File(dir, "cpuinfo_max_freq")) ?: readLong(File(dir, "scaling_max_freq")) ?: continue
            if (max > 0) { sum += cur * 100f / max; n++ }
        }
        return if (n == 0) Reading(0f, false, "clock speeds hidden by this device") else Reading((sum / n).coerceIn(0f, 100f), true, "$n of $cores cores read")
    }

    private fun readLong(f: File): Long? = runCatching { f.readText().trim().toLong() }.getOrNull()

    companion object {
        private const val TAG = "XrPhone"
        fun bytes(b: Long): String = when {
            b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
            b >= 1L shl 20 -> "%.0f MB".format(b / (1L shl 20).toDouble())
            b >= 1L shl 10 -> "%.0f kB".format(b / 1024.0)
            else -> "$b B"
        }
    }
}
