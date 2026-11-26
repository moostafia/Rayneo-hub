package io.github.glassesapp

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import kotlin.math.sqrt

/**
 * Tells when the wearer is walking, from the glasses' own motion: the step detector where the glasses have one,
 * otherwise the head's up-and-down bob in the accelerometer. Walking starts after a few steps close together and
 * ends a couple of seconds after the last. [onChange] is called on the main thread.
 */
class WalkDetector(context: Context, private val onChange: (walking: Boolean) -> Unit) : SensorEventListener {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val steps = ArrayDeque<Long>()
    var walking = false
        private set
    private var running = false
    private var useStepSensor = false
    // The accelerometer's bob: the gravity it settles to, and the last peak.
    private var gravity = SensorManager.GRAVITY_EARTH
    private var above = false
    private var lastPeak = 0L

    fun start() {
        if (running || sensors == null) return
        running = true
        val step = sensors.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        useStepSensor = step != null && sensors.registerListener(this, step, SensorManager.SENSOR_DELAY_NORMAL)
        if (!useStepSensor) sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        Log.i(TAG, "walking: watching with the " + if (useStepSensor) "step detector" else "accelerometer")
        main.postDelayed(check, 500)
    }

    fun stop() {
        if (!running) return
        running = false
        sensors?.unregisterListener(this)
        main.removeCallbacks(check)
        steps.clear()
        if (walking) { walking = false; onChange(false) }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val now = SystemClock.uptimeMillis()
        if (event.sensor.type == Sensor.TYPE_STEP_DETECTOR) { step(now); return }
        val v = event.values
        val g = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        gravity += (g - gravity) * 0.02f
        val bob = g - gravity
        // A step: the bob rises past the threshold, at least 0.3 s after the last one.
        if (!above && bob > BOB_THRESHOLD) {
            above = true
            if (now - lastPeak > 300) { lastPeak = now; step(now) }
        } else if (above && bob < BOB_THRESHOLD * 0.4f) above = false
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun step(now: Long) {
        steps.addLast(now)
        while (steps.isNotEmpty() && now - steps.first() > WINDOW_MS) steps.removeFirst()
    }

    private val check = object : Runnable {
        override fun run() {
            if (!running) return
            val now = SystemClock.uptimeMillis()
            while (steps.isNotEmpty() && now - steps.first() > WINDOW_MS) steps.removeFirst()
            val last = steps.lastOrNull() ?: 0L
            val now2 = when {
                !walking && steps.size >= START_STEPS -> true
                walking && now - last > STOP_AFTER_MS -> false
                else -> walking
            }
            if (now2 != walking) {
                walking = now2
                Log.i(TAG, "walking: " + if (walking) "started" else "stopped")
                onChange(walking)
            }
            main.postDelayed(this, 500)
        }
    }

    private companion object {
        const val TAG = "XrPhone"
        const val WINDOW_MS = 4000L
        const val START_STEPS = 5
        const val STOP_AFTER_MS = 2500L
        const val BOB_THRESHOLD = 1.6f  // m/s² above the settled gravity
    }
}
