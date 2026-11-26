package io.github.glassesapp

import io.github.alexskuznetsov.xrspatial.EyeFrame
import io.github.alexskuznetsov.xrspatial.Pose3
import io.github.alexskuznetsov.xrspatial.PoseSample
import io.github.alexskuznetsov.xrspatial.Quaternion
import io.github.alexskuznetsov.xrspatial.Vector3
import io.github.alexskuznetsov.xrspatial.XrRenderer
import io.github.alexskuznetsov.xrspatial.pose
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Steadies the picture. The glasses' head tracking jitters a little even with the head still, and every panel
 * fixed in the room jitters with it. This sits between the session and the scene's renderer and smooths the head
 * pose each frame goes to the scene with (and so each eye's view of it), with a "one euro" filter: heavy smoothing
 * while the head is still or nearly so, where the jitter shows and lag doesn't; almost none while it moves, where
 * lag would show as the room swimming and the jitter is lost in the movement anyway.
 *
 * Both eyes of a frame get the same smoothed head, each keeping its own place beside it. The scene lays out,
 * points and draws from the smoothed pose, so the cursor is steadied with everything else.
 *
 * It also keeps a few numbers about the tracking for the app to show: whether the glasses report a position at
 * all (six degrees of freedom) and how far the head has moved.
 */
class Steady(private val inner: XrRenderer) : XrRenderer {
    @Volatile var enabled = true
    /** Below this many Hz of change the smoothing is at its heaviest (the still head). */
    @Volatile var minCutoffHz = 0.4f
    /** How fast the smoothing lets go as the head moves: Hz added per radian/s of turn (and per m/s of movement, x10). */
    @Volatile var beta = 15f

    /** For the app: the tracking reports a position, not only a direction (seen in the samples' flags). */
    @Volatile var positionTracked = false
    /** For the app: how far the head is from where it was when the session started, metres, and the furthest it has been. */
    @Volatile var movedMeters = 0f
    @Volatile var farthestMeters = 0f
    /** For the app: the jitter the filter has been taking out while the head was still, in degrees (an average). */
    @Volatile var stillJitterDegrees = 0f
    /** For the app: the latest head pose as the glasses reported it (before smoothing). */
    @Volatile var lastRaw: Pose3? = null
    /** For the app: the id of the thread that draws the frames (for Boost to raise its priority); 0 until the first frame. */
    @Volatile var renderTid = 0
    /** Keeps the world level by the glasses' gravity sensor (see [Leveler]); null for none. */
    @Volatile var leveler: Leveler? = null
    private var leveled: Pose3? = null
    /** For the app: frames drawn in the last whole second. */
    @Volatile var framesPerSecond = 0
    private var fpsCount = 0
    private var fpsSince = 0L

    private var frame = Long.MIN_VALUE
    private var epoch = Int.MIN_VALUE
    private var lastNs = 0L
    private var rawPrev: Pose3? = null
    private var filtered: Pose3? = null
    // The low-passed turning (rad/s) and moving (m/s) rates, as vectors: the jitter's to-and-fro cancels out in
    // them, where its size alone (always positive) would read as fast movement and switch the smoothing off.
    private var turnRate = Vector3.ZERO
    private var moveRate = Vector3.ZERO
    private var origin: Vector3? = null
    private var jitterSum = 0.0
    private var jitterCount = 0
    private val views = arrayOf(FloatArray(16), FloatArray(16))  // one per eye: no allocation per frame

    override fun onGlReady() = inner.onGlReady()
    override fun onGlRelease() = inner.onGlRelease()
    override fun onFrameSkipped(head: PoseSample) = inner.onFrameSkipped(head)

    override fun onDrawEye(eye: EyeFrame) {
        val head = eye.head
        if (head.sessionEpoch != epoch) { epoch = head.sessionEpoch; reset() }
        positionTracked = head.positionTracked
        val raw = head.pose
        if (head.frameIndex != frame) {
            frame = head.frameIndex
            lastRaw = raw
            if (renderTid == 0) renderTid = android.os.Process.myTid()
            val ns = head.hostReceiptNs
            if (fpsSince == 0L) fpsSince = ns
            fpsCount++
            if (ns - fpsSince >= 1_000_000_000L) { framesPerSecond = fpsCount; fpsCount = 0; fpsSince = ns }
            // Level first (gravity says which way is up), then steady.
            val l = leveler
            leveled = if (l != null) Pose3(raw.position, l.correct(raw.rotation)) else null
            if (enabled) step(leveled ?: raw, ns)
        }
        if (!enabled) { filtered = null; rawPrev = null }
        val smooth = (if (enabled) filtered else leveled) ?: run { inner.onDrawEye(eye); return }
        // This eye's place beside the head, kept; the head itself replaced by the smoothed one.
        val eyePose = eyePoseFromView(eye.view)
        val offset = raw.inverse().times(eyePose)
        val newEye = smooth.times(offset)
        val view = viewFromEyePose(newEye, views[eye.eye.coerceIn(0, 1)])
        val sample = head.copy(px = smooth.position.x, py = smooth.position.y, pz = smooth.position.z,
            qx = smooth.rotation.x, qy = smooth.rotation.y, qz = smooth.rotation.z, qw = smooth.rotation.w)
        inner.onDrawEye(EyeFrames.of(eye.eye, view, eye.projection, eye.width, eye.height, sample))
    }

    private fun reset() {
        frame = Long.MIN_VALUE; lastNs = 0L; rawPrev = null; filtered = null; turnRate = Vector3.ZERO; moveRate = Vector3.ZERO
        origin = null; movedMeters = 0f; farthestMeters = 0f; jitterSum = 0.0; jitterCount = 0
    }

    // Once a frame: the next smoothed head pose from the raw one.
    private fun step(raw: Pose3, ns: Long) {
        val dt = if (lastNs == 0L) 1f / 60f else ((ns - lastNs) / 1e9f).let { if (it <= 0f || it > 0.25f) 1f / 60f else it }
        lastNs = ns
        val o = origin ?: raw.position.also { origin = it }
        movedMeters = raw.position.minus(o).length
        if (movedMeters > farthestMeters) farthestMeters = movedMeters
        val previous = rawPrev
        rawPrev = raw
        val was = filtered
        if (previous == null || was == null) { filtered = raw; return }
        // How fast the head is turning and moving (smoothed at 1 Hz, as the filter prescribes).
        val turn = turnVector(previous.rotation, raw.rotation).times(1f / dt)
        val move = raw.position.minus(previous.position).times(1f / dt)
        val aRate = alpha(1f, dt)
        turnRate = turnRate.plus(turn.minus(turnRate).times(aRate))
        moveRate = moveRate.plus(move.minus(moveRate).times(aRate))
        // What is left of the jitter in the rates counts for nothing: only movement above a floor lets the smoothing go.
        val turning = (turnRate.length - TURN_FLOOR).coerceAtLeast(0f)
        val moving = (moveRate.length - MOVE_FLOOR).coerceAtLeast(0f)
        val cutoff = minCutoffHz + beta * (turning + 10f * moving)
        val a = alpha(cutoff, dt)
        var rotation = slerp(was.rotation, raw.rotation, a)
        var position = was.position.plus(raw.position.minus(was.position).times(a))
        // The smoothed pose never falls further behind the raw one than the band: lag is bounded whatever the
        // speed, and only to-and-fro smaller than the band (the jitter) is smoothed away.
        val behind = angleBetween(rotation, raw.rotation)
        if (behind > BAND_RADIANS) rotation = slerp(raw.rotation, rotation, BAND_RADIANS / behind)
        val off = position.minus(raw.position)
        if (off.length > BAND_METERS) position = raw.position.plus(off.times(BAND_METERS / off.length))
        filtered = Pose3(position, rotation)
        // What is being taken out while still: the angle between raw and smoothed.
        if (turning == 0f && moving == 0f) {
            jitterSum += Math.toDegrees(angleBetween(rotation, raw.rotation).toDouble())
            if (++jitterCount >= 120) { stillJitterDegrees = (jitterSum / jitterCount).toFloat(); jitterSum = 0.0; jitterCount = 0 }
        }
    }

    private fun alpha(cutoffHz: Float, dt: Float): Float {
        val tau = 1f / (2f * Math.PI.toFloat() * cutoffHz.coerceAtLeast(0.01f))
        return (1f / (1f + tau / dt)).coerceIn(0f, 1f)
    }

    companion object {
        /** Turning slower than this (rad/s: about 3 degrees a second) and moving slower than this (m/s) is "still". */
        private const val TURN_FLOOR = 0.05f
        private const val MOVE_FLOOR = 0.02f
        /** The most the smoothed pose may lag the raw one: 0.5 degrees and 8 mm. */
        private val BAND_RADIANS = Math.toRadians(0.5).toFloat()
        private const val BAND_METERS = 0.008f

        /** The angle between two rotations, radians. */
        fun angleBetween(a: Quaternion, b: Quaternion): Float {
            val dot = abs(a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w).coerceIn(0f, 1f)
            return 2f * acos(dot)
        }

        /** The turn from [a] to [b] as a vector: its axis, as long as the angle in radians (the short way round). */
        fun turnVector(a: Quaternion, b: Quaternion): Vector3 {
            val d = a.conjugate().times(b)
            val dd = if (d.w < 0f) Quaternion(-d.x, -d.y, -d.z, -d.w) else d
            val s = sqrt((dd.x * dd.x + dd.y * dd.y + dd.z * dd.z).toDouble()).toFloat()
            if (s < 1e-6f) return Vector3.ZERO
            val angle = 2f * kotlin.math.atan2(s, dd.w)
            return Vector3(dd.x / s * angle, dd.y / s * angle, dd.z / s * angle)
        }

        /** [t] of the way from [a] to [b], the short way round. */
        fun slerp(a: Quaternion, b: Quaternion, t: Float): Quaternion {
            var dot = a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w
            val bb = if (dot < 0f) { dot = -dot; Quaternion(-b.x, -b.y, -b.z, -b.w) } else b
            if (dot > 0.9995f) {  // nearly the same: a straight blend is as good and has no division by a tiny sine
                return Quaternion(a.x + (bb.x - a.x) * t, a.y + (bb.y - a.y) * t, a.z + (bb.z - a.z) * t, a.w + (bb.w - a.w) * t).normalized()
            }
            val theta = acos(dot.coerceIn(-1f, 1f))
            val s = kotlin.math.sin(theta)
            val wa = kotlin.math.sin((1f - t) * theta) / s
            val wb = kotlin.math.sin(t * theta) / s
            return Quaternion(a.x * wa + bb.x * wb, a.y * wa + bb.y * wb, a.z * wa + bb.z * wb, a.w * wa + bb.w * wb).normalized()
        }

        /** The eye's pose from its column-major view matrix (the view is the inverse of the eye's pose). */
        fun eyePoseFromView(v: FloatArray): Pose3 {
            // The rotation part of the view is R^T; its transpose is R (the columns below).
            val r00 = v[0]; val r10 = v[1]; val r20 = v[2]
            val r01 = v[4]; val r11 = v[5]; val r21 = v[6]
            val r02 = v[8]; val r12 = v[9]; val r22 = v[10]
            // R = transpose of the view's upper 3x3: R[i][j] = view[j][i]; view's column c, row r is v[c*4+r].
            val m00 = r00; val m01 = r10; val m02 = r20
            val m10 = r01; val m11 = r11; val m12 = r21
            val m20 = r02; val m21 = r12; val m22 = r22
            val q = quaternionOf(m00, m01, m02, m10, m11, m12, m20, m21, m22)
            // position = -R * t, with t the view's translation column.
            val tx = v[12]; val ty = v[13]; val tz = v[14]
            val p = Vector3(-(m00 * tx + m01 * ty + m02 * tz), -(m10 * tx + m11 * ty + m12 * tz), -(m20 * tx + m21 * ty + m22 * tz))
            return Pose3(p, q)
        }

        /** The column-major view matrix of an eye at [pose]: the inverse of the pose. */
        fun viewFromEyePose(pose: Pose3, out: FloatArray): FloatArray {
            val x = pose.rotation.rotate(Vector3.RIGHT)    // R's columns
            val y = pose.rotation.rotate(Vector3.UP)
            val z = pose.rotation.rotate(Vector3(0f, 0f, 1f))
            // R^T as the upper 3x3: column c of the view is (R row c)... written out: view[c][r] = R[c][r] = (axis c)[r]? No:
            // view's upper 3x3 is R^T, so view[column j][row i] = R^T[i][j] = R[j][i] = (axis j)[i].
            out[0] = x.x; out[1] = y.x; out[2] = z.x; out[3] = 0f
            out[4] = x.y; out[5] = y.y; out[6] = z.y; out[7] = 0f
            out[8] = x.z; out[9] = y.z; out[10] = z.z; out[11] = 0f
            val p = pose.position
            out[12] = -(x.x * p.x + x.y * p.y + x.z * p.z)
            out[13] = -(y.x * p.x + y.y * p.y + y.z * p.z)
            out[14] = -(z.x * p.x + z.y * p.y + z.z * p.z)
            out[15] = 1f
            return out
        }

        private fun quaternionOf(m00: Float, m01: Float, m02: Float, m10: Float, m11: Float, m12: Float, m20: Float, m21: Float, m22: Float): Quaternion {
            val trace = m00 + m11 + m22
            val q = if (trace > 0f) {
                val s = sqrt(trace + 1f) * 2f
                Quaternion((m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s, 0.25f * s)
            } else if (m00 > m11 && m00 > m22) {
                val s = sqrt(1f + m00 - m11 - m22) * 2f
                Quaternion(0.25f * s, (m01 + m10) / s, (m02 + m20) / s, (m21 - m12) / s)
            } else if (m11 > m22) {
                val s = sqrt(1f + m11 - m00 - m22) * 2f
                Quaternion((m01 + m10) / s, 0.25f * s, (m12 + m21) / s, (m02 - m20) / s)
            } else {
                val s = sqrt(1f + m22 - m00 - m11) * 2f
                Quaternion((m02 + m20) / s, (m12 + m21) / s, 0.25f * s, (m10 - m01) / s)
            }
            return q.normalized()
        }
    }
}
