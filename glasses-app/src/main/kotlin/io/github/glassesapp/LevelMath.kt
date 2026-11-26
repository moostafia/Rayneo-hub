package io.github.glassesapp

import io.github.alexskuznetsov.xrspatial.Quaternion
import io.github.alexskuznetsov.xrspatial.Vector3
import kotlin.math.acos
import kotlin.math.sqrt

/**
 * Finds how the gravity sensor sits in the glasses: the rotation M with head = M * sensor that best fits pairs of
 * (up as the sensor reads it, up as the tracking has it in the head's frame). This is Wahba's problem, solved the
 * standard way for attitude from vector pairs: Davenport's q-method (the best rotation is the top eigenvector of
 * a 4x4 matrix built from the pairs), here by power iteration.
 */
class LevelFit {
    private val b = FloatArray(9)  // sum of head * sensor^T, row-major
    var count = 0
        private set
    private val lo = floatArrayOf(1f, 1f, 1f)
    private val hi = floatArrayOf(-1f, -1f, -1f)
    private val pairs = ArrayList<Pair<Vector3, Vector3>>()

    fun reset() { b.fill(0f); count = 0; lo.fill(1f); hi.fill(-1f); pairs.clear() }

    fun add(sensor: Vector3, head: Vector3) {
        val s = floatArrayOf(sensor.x, sensor.y, sensor.z); val h = floatArrayOf(head.x, head.y, head.z)
        for (i in 0..2) for (j in 0..2) b[i * 3 + j] += h[i] * s[j]
        for (i in 0..2) { if (s[i] < lo[i]) lo[i] = s[i]; if (s[i] > hi[i]) hi[i] = s[i] }
        if (pairs.size < 400) pairs.add(sensor to head)
        count++
    }

    /** The head has been in enough different attitudes to pin the rotation down: the readings spread in two directions. */
    val spread: Boolean get() {
        var wide = 0
        for (i in 0..2) if (hi[i] - lo[i] > 0.22f) wide++  // about 13 degrees
        return wide >= 2
    }

    /** The best rotation, and how well it fits (mean angle between predicted and tracked up, radians). */
    fun solve(): Pair<Quaternion, Float> {
        val sigma = b[0] + b[4] + b[8]
        val z = floatArrayOf(b[5] - b[7], b[6] - b[2], b[1] - b[3])
        // K, 4x4, quaternion as (x, y, z, w); shifted to be positive so power iteration finds its top eigenvector.
        val k = Array(4) { FloatArray(4) }
        for (i in 0..2) for (j in 0..2) k[i][j] = b[i * 3 + j] + b[j * 3 + i] - (if (i == j) sigma else 0f)
        for (i in 0..2) { k[i][3] = z[i]; k[3][i] = z[i] }
        k[3][3] = sigma
        val shift = count.toFloat() + 1f
        for (i in 0..3) k[i][i] += shift
        var q = floatArrayOf(0.3f, 0.5f, 0.2f, 0.8f)
        repeat(200) {
            val n = FloatArray(4)
            for (i in 0..3) for (j in 0..3) n[i] += k[i][j] * q[j]
            val len = sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2] + n[3] * n[3])
            q = FloatArray(4) { n[it] / len }
        }
        // The method's sign convention for the vector part differs between texts: take whichever of the two fits.
        val a = Quaternion(q[0], q[1], q[2], q[3]).normalized()
        val c = a.conjugate()
        val ea = error(a); val ec = error(c)
        return if (ea <= ec) a to ea else c to ec
    }

    private fun error(m: Quaternion): Float {
        if (pairs.isEmpty()) return Float.MAX_VALUE
        var sum = 0f
        for ((s, h) in pairs) sum += acos(m.rotate(s).dot(h).coerceIn(-1f, 1f))
        return sum / pairs.size
    }
}
