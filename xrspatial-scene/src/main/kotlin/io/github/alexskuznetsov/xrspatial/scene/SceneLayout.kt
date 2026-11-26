package io.github.alexskuznetsov.xrspatial.scene

import io.github.alexskuznetsov.xrspatial.Pose3
import io.github.alexskuznetsov.xrspatial.Quaternion
import io.github.alexskuznetsov.xrspatial.Vector3

/**
 * Where every node of a scene is, in the tracking space, for the frame being drawn.
 *
 * [Placement.InFrontOfUser] nodes are placed once and then stay where they are in the room. They are all placed
 * from one shared reference: where the display was looking at the first frame after the session started or
 * [recenter] was called. A node that turns up later (a video panel waiting for its first picture, a panel whose
 * bitmap isn't ready yet, a card added afterwards) is placed from that same reference, so it lines up with the
 * nodes already there however much the head has turned in between. Placing each node from where the head pointed
 * when that node first had something to show put a late node (the phone's picture in the glasses app) somewhere
 * else than the layout around it, and than the invisible panels in front of it that take the pointer.
 *
 * The exception is a node marked [PlacedAtGaze]: it is placed from where the display is looking at the moment it
 * is placed, on its own.
 *
 * [OnBubble] nodes share that reference too, but only its heading: it is the bubble's front. They are worked out
 * afresh every frame around wherever the head is now, so the bubble goes where the wearer goes.
 */
internal class SceneLayout {
    private var epoch = Int.MIN_VALUE
    // Each eye's rotation relative to the head, to find the direction the display as a whole faces.
    private val eyeInView = arrayOfNulls<Quaternion>(2)
    // Per node: the placement it was placed with (without its shift), its pose, and the frame its shift is measured in.
    private val placed = HashMap<Any, Triple<Placement, Pose3, Quaternion>>()
    // The display's pose all InFrontOfUser nodes are placed from; taken at the first one placed after a recenter.
    private var anchor: Pose3? = null

    /** The display's pose this frame: the head's position, facing the way the two eyes face on average. */
    var display: Pose3 = Pose3.IDENTITY
        private set

    // How the bubble is turned from where its front was fixed (see BubbleLock): identity when free and never
    // locked; a turn about "up" after following; any rotation while rigid. Applied to every OnBubble pose.
    private var bubble: Quaternion = Quaternion.IDENTITY
    private var lockMode = BubbleLock.Mode.FREE
    private var rigidFrom: Quaternion? = null      // RIGID: the display's rotation when it was fixed...
    private var rigidBubble: Quaternion = Quaternion.IDENTITY  // ...and the bubble's turn then
    private var followYaw = 0f                     // FOLLOW: the bubble's turn about "up", radians
    private var lastHeading = 0f                   // FOLLOW: the display's heading last frame, to tell still from turning
    private var stillSince = 0L
    private var following = false  // FOLLOW: the front is on its way round (past the dead zone)
    // Six degrees of freedom (BubbleLock.sixDof): where the bubble's centre is in the room; null while it rides on the head.
    private var centre: Vector3? = null
    private var lastFrameAt = 0L
    private var lastEye = -1
    /** The clock the lock's timing runs on, nanoseconds; tests set their own. */
    internal var clock: () -> Long = System::nanoTime

    /** Called for each eye of each frame, before any [poseOf]. A new tracking session places everything afresh. */
    fun onEye(eye: Int, view: FloatArray, head: Pose3, sessionEpoch: Int) {
        if (sessionEpoch != epoch) {
            epoch = sessionEpoch
            placed.clear()
            anchor = null
            eyeInView.fill(null)
        }
        eyeInView[eye.coerceIn(0, 1)] = head.inverse().times(Mat4.eyePoseFromView(view)).rotation
        val a = eyeInView[0] ?: eyeInView[1]!!
        val b = eyeInView[1] ?: a
        // The middle of the two eyes' rotations (the two quaternions brought to the same hemisphere first).
        val sameHemisphere = a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w >= 0f
        val bb = if (sameHemisphere) b else Quaternion(-b.x, -b.y, -b.z, -b.w)
        val axis = Quaternion(a.x + bb.x, a.y + bb.y, a.z + bb.z, a.w + bb.w).normalized()
        display = Pose3(head.position, head.rotation.times(axis))
        if (eye != lastEye) { lastEye = eye; if (eye == 0 || lastEye < 0) { lockStep(); centreStep() } }  // once a frame: with the first eye
        // Where on the bubble that is, for whoever wants to put something there.
        val front = anchor
        if (front == null) BubbleGaze.ready = false
        else {
            val looking = bubble.conjugate().rotate(display.rotation.rotate(AHEAD))  // in the bubble's own frame
            var yaw = Math.toDegrees((heading(front.rotation.rotate(AHEAD)) - heading(looking)).toDouble()).toFloat()
            while (yaw > 180f) yaw -= 360f
            while (yaw <= -180f) yaw += 360f
            BubbleGaze.yawDegrees = yaw
            BubbleGaze.pitchDegrees = Math.toDegrees(elevation(looking).toDouble()).toFloat()
            BubbleGaze.ready = true
        }
    }

    /** Places every [Placement.InFrontOfUser] node again, together, in front of where the display looks next frame. */
    fun recenter() {
        placed.clear()
        anchor = null
        bubble = Quaternion.IDENTITY
        followYaw = 0f
        following = false
        rigidFrom = null
        centre = null
    }

    /** The bubble's centre this frame: fixed in the room with six degrees of freedom (and pulled along when the wearer walks off), else the head. */
    private fun centreStep() {
        if (!BubbleLock.sixDof || lockMode == BubbleLock.Mode.RIGID) { centre = null; return }
        val c = centre ?: display.position.also { centre = it }
        val away = display.position.minus(c)
        val roam = BubbleLock.roamMeters.coerceAtLeast(0.05f)
        if (away.length > roam) centre = c.plus(away.times((away.length - roam) / away.length))
    }

    /** Where the bubble's centre is this frame (the head, unless fixed in the room). */
    val bubbleCentre: Vector3 get() = centre ?: display.position

    // The bubble's turn this frame, from the lock mode (see BubbleLock). Called once a frame.
    private fun lockStep() {
        val now = clock()
        val dt = if (lastFrameAt == 0L) 0f else ((now - lastFrameAt) / 1e9f).coerceIn(0f, 0.1f)
        lastFrameAt = now
        val mode = BubbleLock.mode
        val looking = display.rotation.rotate(AHEAD)
        val headingNow = heading(looking)
        if (mode != lockMode) {
            // Leaving a mode keeps the bubble where it has got to. Out of RIGID it is levelled: only the turn
            // about "up" is kept, so nothing on it leans.
            if (lockMode == BubbleLock.Mode.RIGID) bubble = Quaternion.axisAngle(Vector3.UP, heading(bubble.rotate(AHEAD)))
            followYaw = heading(bubble.rotate(AHEAD))
            bubble = Quaternion.axisAngle(Vector3.UP, followYaw)
            if (mode == BubbleLock.Mode.RIGID) { rigidFrom = display.rotation; rigidBubble = bubble }
            stillSince = 0L
            following = false
            lastHeading = headingNow
            lockMode = mode
        }
        when (mode) {
            BubbleLock.Mode.FREE -> Unit
            BubbleLock.Mode.RIGID -> {
                val from = rigidFrom ?: display.rotation.also { rigidFrom = it }
                bubble = display.rotation.times(from.conjugate()).times(rigidBubble)
            }
            BubbleLock.Mode.FOLLOW -> {
                if (dt <= 0f) return
                var turned = headingNow - lastHeading
                while (turned > Math.PI) turned -= (2 * Math.PI).toFloat()
                while (turned <= -Math.PI) turned += (2 * Math.PI).toFloat()
                lastHeading = headingNow
                val rate = Math.abs(turned) / dt
                if (rate > radians(BubbleLock.stillDegreesPerSecond)) { stillSince = 0L; return }  // the head is turning: hold
                if (stillSince == 0L) { stillSince = now; return }
                if ((now - stillSince) / 1e9f < BubbleLock.stillSeconds) return
                // Still long enough: the front comes round to where the head points, easing in at the end.
                val front = anchor ?: return
                var want = headingNow - heading(front.rotation.rotate(AHEAD))
                var gap = want - followYaw
                while (gap > Math.PI) gap -= (2 * Math.PI).toFloat()
                while (gap <= -Math.PI) gap += (2 * Math.PI).toFloat()
                // A small turn of the head is a glance: nothing moves until the head is well off the front.
                if (!following) {
                    if (Math.abs(gap) < radians(BubbleLock.followAfterDegrees)) return
                    following = true
                }
                val most = radians(BubbleLock.turnDegreesPerSecond) * dt
                val step = (gap * (1f - Math.exp(-dt / 0.5).toFloat())).coerceIn(-most, most)
                if (Math.abs(gap) < radians(1.5f)) { followYaw += gap; following = false } else followYaw += step
                bubble = Quaternion.axisAngle(Vector3.UP, followYaw)
            }
        }
    }

    /** The pose of the node [key] (any stable object, usually the node itself) with [placement], this frame. */
    fun poseOf(key: Any, placement: Placement): Pose3 = when (placement) {
        is Placement.InLocal -> placement.pose
        is OnBubble -> {
            // The seat: where the wearer is looking (carried), or its angles from the bubble's front and the horizon.
            val turn: Float
            val rise: Float
            if (placement.carried) {
                val looking = bubble.conjugate().rotate(display.rotation.rotate(AHEAD))  // where the gaze is on the bubble itself
                turn = heading(looking)
                rise = elevation(looking)
            } else {
                val front = anchor ?: display.also { anchor = it }
                turn = heading(front.rotation.rotate(AHEAD)) - radians(placement.yawDegrees)
                rise = radians(placement.pitchDegrees)
            }
            // The node's own place from there, the way places are found on a globe: up or down to its height
            // first, then round to the side at that height. Turning about "up" and then tipping about the level
            // "right" leaves the node on the sphere, facing its middle, with no roll: its top edge is level
            // wherever it is. (Carrying a group's arrangement rigidly round to a seat above or below the horizon
            // left the panels beside the seat leaning.) Near straight up or down "the side" stops meaning much,
            // so heights stop short of there.
            val r = placement.radius.coerceAtLeast(0.05f)
            val height = (rise + placement.up / r).coerceIn(-STEEPEST, STEEPEST)
            val round = turn - placement.across / (r * kotlin.math.cos(height))
            var facing = bubble.times(Quaternion.axisAngle(Vector3.UP, round)).times(Quaternion.axisAngle(Vector3.RIGHT, height))
            // Carried panels hang in front of the eyes wherever the wearer is; the rest sit round the bubble's centre.
            val origin = if (placement.carried) display.position else bubbleCentre
            val position = origin.plus(facing.rotate(Vector3(0f, 0f, -(r - placement.lift))))
            placement.tiltDegrees?.let { facing = facing.times(Quaternion.axisAngle(Vector3.RIGHT, -radians(it))) }
            Pose3(position, facing)
        }
        // Rides with the display: placed afresh every frame.
        is Placement.FollowGaze ->
            inFront(Placement.InFrontOfUser(placement.distance, placement.offset, placement.tiltDegrees), display).second
        is Placement.HeadLocked ->
            display.times(Pose3(Vector3(placement.offset.x, placement.offset.y, placement.offset.z - placement.distance)))
        is Placement.InFrontOfUser -> {
            // The shift slides a placed node without placing it again, so it is left out of what "placed" means.
            val base = if (placement.shift == Vector3.ZERO) placement else placement.copy(shift = Vector3.ZERO)
            val previous = placed[key]
            val (_, pose, frame) = if (previous != null && previous.first == base) previous
                else inFront(base, if (key is PlacedAtGaze) display else anchor ?: display.also { anchor = it }).also { placed[key] = it }
            if (placement.shift == Vector3.ZERO) pose
            else Pose3(pose.position.plus(frame.rotate(placement.shift)), pose.rotation)
        }
    }

    // Which way a direction points round the compass: the turn about "up" that takes straight ahead (-z) to it.
    private fun heading(direction: Vector3): Float = kotlin.math.atan2(-direction.x, -direction.z)

    // How far above the horizon a direction points.
    private fun elevation(direction: Vector3): Float =
        kotlin.math.asin((direction.y / direction.length.coerceAtLeast(1e-6f)).coerceIn(-1f, 1f))

    private fun radians(degrees: Float) = Math.toRadians(degrees.toDouble()).toFloat()

    // [p] as seen from [from]: the placement, the node's pose, and the frame (facing [from]) offsets are measured in.
    private fun inFront(p: Placement.InFrontOfUser, from: Pose3): Triple<Placement, Pose3, Quaternion> {
        val centre = from.transform(Vector3(0f, 0f, -p.distance))
        val rotation = Quaternion.facing(from.position.minus(centre))
        val position = centre.plus(rotation.rotate(p.offset))
        val tilt = p.tiltDegrees ?: return Triple(p, Pose3(position, rotation), rotation)
        // Tilted nodes stand upright (no roll, facing the viewer level) and lean back by the tilt.
        val back = from.position.minus(position)
        val upright = Quaternion.facing(Vector3(back.x, 0f, back.z).takeIf { it.length > 1e-4f } ?: back)
        val leaning = upright.times(Quaternion.axisAngle(Vector3.RIGHT, -Math.toRadians(tilt.toDouble()).toFloat()))
        return Triple(p, Pose3(position, leaning), rotation)
    }
}

private val AHEAD = Vector3(0f, 0f, -1f)
// The highest and lowest a node on the bubble sits: 76 degrees from the horizon.
private const val STEEPEST = 1.33f

/**
 * Marks a node whose [Placement.InFrontOfUser] means "in front of where the wearer is looking when it is placed":
 * a card that pops up wherever they happen to be looking, rather than at its spot in the layout that was placed
 * together at the start. It is placed when it first has something to show, again each time it is given a
 * different placement (so: give it a new one to bring it in front of the wearer again), and with everything else
 * on [SpatialScene.recenter]. After that it stays where it is in the room, like any other placed node.
 */
interface PlacedAtGaze

/** Column-major 4 x 4 matrices, as OpenGL takes them. */
internal object Mat4 {
    /** The model matrix of [p], its axes scaled by [sx], [sy], [sz]. */
    fun pose(p: Pose3, sx: Float = 1f, sy: Float = 1f, sz: Float = 1f, out: FloatArray = FloatArray(16)): FloatArray {
        val x = p.rotation.rotate(Vector3.RIGHT)
        val y = p.rotation.rotate(Vector3.UP)
        val z = p.rotation.rotate(Vector3(0f, 0f, 1f))
        out[0] = x.x * sx; out[1] = x.y * sx; out[2] = x.z * sx; out[3] = 0f
        out[4] = y.x * sy; out[5] = y.y * sy; out[6] = y.z * sy; out[7] = 0f
        out[8] = z.x * sz; out[9] = z.y * sz; out[10] = z.z * sz; out[11] = 0f
        out[12] = p.position.x; out[13] = p.position.y; out[14] = p.position.z; out[15] = 1f
        return out
    }

    /** The matrix with the columns [x], [y], [z] and [position]. */
    fun basis(x: Vector3, y: Vector3, z: Vector3, position: Vector3, out: FloatArray = FloatArray(16)): FloatArray {
        out[0] = x.x; out[1] = x.y; out[2] = x.z; out[3] = 0f
        out[4] = y.x; out[5] = y.y; out[6] = y.z; out[7] = 0f
        out[8] = z.x; out[9] = z.y; out[10] = z.z; out[11] = 0f
        out[12] = position.x; out[13] = position.y; out[14] = position.z; out[15] = 1f
        return out
    }

    /** [a] x [b]. */
    fun multiply(a: FloatArray, b: FloatArray, out: FloatArray = FloatArray(16)): FloatArray {
        for (c in 0 until 4) for (r in 0 until 4) {
            var sum = 0f
            for (k in 0 until 4) sum += a[k * 4 + r] * b[c * 4 + k]
            out[c * 4 + r] = sum
        }
        return out
    }

    /** The point [v] through [m], as x, y, z, w. */
    fun transform(m: FloatArray, v: Vector3): FloatArray =
        FloatArray(4) { m[it] * v.x + m[4 + it] * v.y + m[8 + it] * v.z + m[12 + it] }

    /** The eye's pose in the tracking space, from its view matrix (the inverse of a rigid transform). */
    fun eyePoseFromView(view: FloatArray): Pose3 {
        val r0 = Vector3(view[0], view[4], view[8])
        val r1 = Vector3(view[1], view[5], view[9])
        val r2 = Vector3(view[2], view[6], view[10])
        val position = r0.times(view[12]).plus(r1.times(view[13])).plus(r2.times(view[14])).unaryMinus()
        return Pose3(position, Quaternion.fromBasis(r0, r1, r2))
    }
}
