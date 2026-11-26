package io.github.glassesapp

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import io.github.alexskuznetsov.xrspatial.Quaternion
import io.github.alexskuznetsov.xrspatial.Vector3
import kotlin.math.acos

/**
 * Keeps the world level. The glasses' camera tracking can lean over with time, and then every panel hangs at an
 * angle. Gravity doesn't drift: the glasses' gravity sensor (gyroscope and accelerometer fused by Android) always
 * knows which way is up. Each frame this compares the tracking's idea of "up" with the sensor's and turns the
 * head pose by the difference, gently, so the horizon stays where gravity says it is. Only the lean (roll and
 * pitch) is corrected: gravity says nothing about which way one faces, so turning left and right is the tracking's.
 *
 * How the sensor sits in the glasses isn't documented, so it is learned: pairs of (up by the sensor, up by the
 * tracking) from different head attitudes are fitted for the one rotation between the two (Wahba's problem,
 * see [LevelFit]). Until that is known, and whenever a correction would be large, nothing is corrected.
 */
class Leveler(context: Context) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val sensor: Sensor? = manager?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val fused = sensor?.type == Sensor.TYPE_GRAVITY
    @Volatile private var gx = 0f
    @Volatile private var gy = 0f
    @Volatile private var gz = 0f
    @Volatile private var have = false
    private var running = false

    // How the sensor sits in the glasses (head = mount * sensor): learned once from the first minute or so of
    // ordinary head movement (see LevelFit), then kept, also between runs. Until it is known nothing is corrected.
    private val prefs = context.getSharedPreferences("level", Context.MODE_PRIVATE)
    private var mount: Quaternion? = if (prefs.contains("w")) Quaternion(prefs.getFloat("x", 0f), prefs.getFloat("y", 0f), prefs.getFloat("z", 0f), prefs.getFloat("w", 1f)).normalized() else null
    private val fit = LevelFit()
    private var lastAdded: Vector3? = null
    private var distrust = 0
    private var previous: Quaternion? = null
    private var correction = Quaternion.IDENTITY

    /** For the app: how far the world is being turned to stay level, degrees; and whether a sensor is there at all. */
    @Volatile var degrees = 0f
    /** For the app: "learning 40%", "on", or "no sensor". */
    @Volatile var state = if (sensor == null) "no sensor" else if (mount == null) "learning 0%" else "on"
    val available: Boolean get() = sensor != null
    @Volatile var enabled = true

    fun start() {
        if (running || sensor == null) return
        running = manager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME) == true
        Log.i(TAG, "level: " + (if (running) "using the glasses' ${if (fused) "gravity sensor" else "accelerometer"}" else "the sensor wouldn't start") +
            if (mount == null) "; learning how it sits (move your head about as usual)" else "; its mounting is known")
    }

    fun stop() {
        if (!running) return
        manager?.unregisterListener(this)
        running = false
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        val x = e.values[0]; val y = e.values[1]; val z = e.values[2]
        if (fused || !have) { gx = x; gy = y; gz = z }
        else { gx += (x - gx) * 0.1f; gy += (y - gy) * 0.1f; gz += (z - gz) * 0.1f }  // a bare accelerometer: smoothed
        have = true
    }

    /** The head's rotation with the lean taken out. Called once a frame, on the drawing thread. */
    fun correct(q: Quaternion): Quaternion {
        if (!enabled || !have) { degrees = 0f; return q }
        val up = Vector3(gx, gy, gz)
        if (up.length < 1f) return q
        val s = up.normalized()
        // The sensor's reading trails the head a little, so it is only trusted while the head is nearly still
        // (under about 12 degrees a second); while it moves, the correction simply holds.
        val before = previous
        previous = q
        val still = before != null && Steady.angleBetween(before, q) < 0.0035f
        val m = mount
        if (m == null) { if (still) learn(s, q.conjugate().rotate(Vector3.UP)); degrees = 0f; return q }
        if (!still) return correction.times(q).normalized()
        val world = q.rotate(m.rotate(s))  // true up, in the tracking's world
        val lean = angle(world, Vector3.UP)
        if (lean < MOST) {
            distrust = 0
            // Under half a degree is sensor noise, not lean: left alone, so nothing wanders.
            val target = if (lean < DEAD) Quaternion.IDENTITY else Quaternion.axisAngle(world.cross(Vector3.UP).normalized(), lean)
            correction = Steady.slerp(correction, target, 0.02f)
        } else if (++distrust > 600) {
            // Way off for ten seconds: the mounting must be wrong (or the tracking was restarted on a slant). Learn again.
            Log.w(TAG, "level: off by ${Math.toDegrees(lean.toDouble()).toInt()} degrees for too long; learning the sensor's mounting again")
            mount = null; prefs.edit().clear().apply(); fit.reset(); lastAdded = null; distrust = 0
            correction = Quaternion.IDENTITY; state = "learning 0%"; degrees = 0f
            return q
        }
        degrees = Math.toDegrees(Steady.angleBetween(Quaternion.IDENTITY, correction).toDouble()).toFloat()
        return correction.times(q).normalized()
    }

    // Gathers (sensor up, tracked up) pairs from different head attitudes, then solves for the mounting.
    private fun learn(s: Vector3, head: Vector3) {
        val last = lastAdded
        if (last != null && angle(last, s) < Math.toRadians(1.5).toFloat()) return  // the same attitude again adds nothing
        lastAdded = s
        fit.add(s, head)
        state = "learning ${(fit.count * 100 / NEEDED).coerceAtMost(if (fit.spread) 99 else 90)}%"
        if (fit.count < NEEDED || !fit.spread) return
        val (m, err) = fit.solve()
        if (err < Math.toRadians(2.5).toFloat()) {
            mount = m
            prefs.edit().putFloat("x", m.x).putFloat("y", m.y).putFloat("z", m.z).putFloat("w", m.w).apply()
            state = "on"
            Log.i(TAG, "level: learned how the gravity sensor sits (fits to %.2f degrees); keeping the world level from now on".format(Math.toDegrees(err.toDouble())))
        } else {
            Log.w(TAG, "level: the readings don't fit one mounting (%.1f degrees off); starting over".format(Math.toDegrees(err.toDouble())))
            fit.reset(); lastAdded = null
        }
    }

    private fun angle(a: Vector3, b: Vector3) = acos(a.dot(b).coerceIn(-1f, 1f))

    companion object {
        private const val TAG = "XrPhone"
        private val MOST = Math.toRadians(25.0).toFloat()

        private val DEAD = Math.toRadians(0.5).toFloat()
        private const val NEEDED = 120
    }
}
