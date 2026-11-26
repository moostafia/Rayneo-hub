package io.github.alexskuznetsov.xrspatial.scene

import io.github.alexskuznetsov.xrspatial.Pose3
import io.github.alexskuznetsov.xrspatial.Quaternion
import io.github.alexskuznetsov.xrspatial.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Nodes [OnBubble] sit on a sphere around the head, facing it, wherever on the sphere they are put. */
class SceneBubbleTest {
    private fun viewOf(eye: Pose3): FloatArray {
        val x = eye.rotation.rotate(Vector3.RIGHT); val y = eye.rotation.rotate(Vector3.UP); val z = eye.rotation.rotate(Vector3(0f, 0f, 1f))
        val t = eye.position
        return floatArrayOf(x.x, y.x, z.x, 0f, x.y, y.y, z.y, 0f, x.z, y.z, z.z, 0f, -x.dot(t), -y.dot(t), -z.dot(t), 1f)
    }

    private fun SceneLayout.frame(head: Pose3, epoch: Int = 1) {
        for (eye in 0..1) onEye(eye, viewOf(head.times(Pose3(Vector3(if (eye == 0) -0.032f else 0.032f, 0f, 0f)))), head, epoch)
    }

    private val eyes = Vector3(0f, 1.6f, 0f)

    // A head at [at] turned [right] degrees to the right, tipped [up] degrees up and rolled [roll] degrees.
    private fun head(right: Float = 0f, up: Float = 0f, roll: Float = 0f, at: Vector3 = eyes) = Pose3(at,
        Quaternion.axisAngle(Vector3.UP, -rad(right)).times(Quaternion.axisAngle(Vector3.RIGHT, rad(up)))
            .times(Quaternion.axisAngle(Vector3(0f, 0f, 1f), rad(roll))))

    private fun rad(degrees: Float) = Math.toRadians(degrees.toDouble()).toFloat()
    private fun near(expected: Vector3, actual: Vector3, tolerance: Float = 1e-3f) =
        assertEquals("expected $expected, was $actual", 0f, expected.minus(actual).length, tolerance)

    // The node is [distance] from [from], and faces it square on: its front (+z) points straight back at it.
    private fun facesHead(pose: Pose3, from: Vector3, distance: Float) {
        val toHead = from.minus(pose.position)
        assertEquals(distance, toHead.length, 1e-3f)
        near(toHead.normalized(), pose.rotation.rotate(Vector3(0f, 0f, 1f)))
    }

    @Test fun inFrontItIsWhereAFlatLayoutPutsIt() {
        val layout = SceneLayout().apply { frame(head()) }
        val pose = layout.poseOf("screen", OnBubble(1.5f))
        near(Vector3(0f, 1.6f, -1.5f), pose.position)
        facesHead(pose, eyes, 1.5f)
        // Its right is the wearer's right, its up is up.
        near(Vector3.RIGHT, pose.rotation.rotate(Vector3.RIGHT))
        near(Vector3.UP, pose.rotation.rotate(Vector3.UP))
        // A few centimetres from the seat, the bubble and a flat layout agree to the millimetre.
        val flat = SceneLayout().apply { frame(head()) }.poseOf("x", Placement.InFrontOfUser(1.5f, Vector3(0.06f, -0.04f, 0.004f)))
        near(flat.position, layout.poseOf("marks", OnBubble(1.5f, across = 0.06f, up = -0.04f, lift = 0.004f)).position, 2e-3f)
    }

    @Test fun toTheSideAndBelowItStillFacesTheWearer() {
        val layout = SceneLayout().apply { frame(head()) }
        // A quarter turn to the right: where the wearer's right hand points, facing back at them, upright.
        val right = layout.poseOf("a", OnBubble(1.5f, yawDegrees = 90f))
        near(Vector3(1.5f, 1.6f, 0f), right.position)
        facesHead(right, eyes, 1.5f)
        near(Vector3.UP, right.rotation.rotate(Vector3.UP))
        // Behind, and down by the knees.
        near(Vector3(0f, 1.6f, 1.5f), layout.poseOf("b", OnBubble(1.5f, yawDegrees = 180f)).position)
        val low = layout.poseOf("c", OnBubble(1.5f, pitchDegrees = -50f))
        assertEquals(1.6f - 1.5f * kotlin.math.sin(rad(50f)), low.position.y, 1e-3f)
        facesHead(low, eyes, 1.5f)
        // Anywhere at all, with any place of its own in its group: on the sphere, facing its middle; a lifted one that much nearer.
        for (yaw in listOf(-170f, -60f, 0f, 35f, 140f)) for (pitch in listOf(-70f, -20f, 0f, 45f)) for ((across, up) in listOf(0f to 0f, 0.7f to 0.4f, -1.2f to -0.6f)) {
            facesHead(layout.poseOf("n", OnBubble(1.5f, yaw, pitch, across, up)), eyes, 1.5f)
            facesHead(layout.poseOf("n", OnBubble(1.5f, yaw, pitch, across, up, lift = 0.02f)), eyes, 1.48f)
        }
    }

    @Test fun everyNodeIsLevelAndAGroupKeepsItsRows() {
        val layout = SceneLayout().apply { frame(head()) }
        fun level(pose: Pose3) = assertEquals(0f, pose.rotation.rotate(Vector3.RIGHT).y, 1e-4f)
        for (yaw in listOf(-120f, 0f, 40f)) for (pitch in listOf(-45f, -20f, 0f, 30f, 50f)) {
            val screen = layout.poseOf("s", OnBubble(1.5f, yaw, pitch))
            // Beside the seat, above it, and off to a corner: each faces the head with its top edge level
            // (carried rigidly to a seat off the horizon, the ones beside it leant).
            val beside = layout.poseOf("b", OnBubble(1.5f, yaw, pitch, across = -0.34f, up = -0.1f))
            val above = layout.poseOf("t", OnBubble(1.5f, yaw, pitch, up = 0.6f))
            val corner = layout.poseOf("k", OnBubble(1.5f, yaw, pitch, across = 0.5f, up = -0.5f))
            for (p in listOf(screen, beside, above, corner)) { level(p); facesHead(p, eyes, 1.5f) }
            // A node straight above the seat is straight above it: the same way round, higher up.
            assertEquals(0f, above.position.minus(screen.position).dot(screen.rotation.rotate(Vector3.RIGHT)), 1e-3f)
            assertTrue(above.position.y > screen.position.y)
            // Two nodes at the same height in the group are in a level row, as far apart round the bubble as they
            // are meant to be, the one further "across" to the right as the wearer sees it.
            val left = layout.poseOf("l", OnBubble(1.5f, yaw, pitch, across = -0.3f, up = 0.2f))
            val right = layout.poseOf("r", OnBubble(1.5f, yaw, pitch, across = 0.4f, up = 0.2f))
            assertEquals(left.position.y, right.position.y, 1e-4f)
            val ring = kotlin.math.hypot(left.position.x - eyes.x, left.position.z - eyes.z)  // the level circle they are on
            val chord = left.position.minus(right.position).length
            assertEquals(0.7f, 2f * ring * kotlin.math.asin(chord / (2f * ring)), 2e-3f)
            assertTrue(right.position.minus(left.position).dot(screen.rotation.rotate(Vector3.RIGHT)) > 0.5f)
        }
        // Up by the top of the bubble the heights stop short of straight up: still level, still facing the head.
        val top = layout.poseOf("top", OnBubble(1.5f, 10f, 50f, across = 0.3f, up = 1.2f))
        level(top); facesHead(top, eyes, 1.5f)
        assertTrue(top.position.y < eyes.y + 1.5f - 0.03f)
    }

    @Test fun carriedItRidesWithTheGazeAndIsPutDownWhereItWas() {
        val layout = SceneLayout().apply { frame(head()) }
        layout.poseOf("screen", OnBubble(1.5f))  // the bubble has its front
        // Looking 40 degrees right and 25 down, head cocked: the carried node is dead ahead of that, level.
        val looking = head(right = 40f, up = -25f, roll = 12f)
        layout.frame(looking)
        val carried = layout.poseOf("pad", OnBubble(1.5f, carried = true))
        near(looking.transform(Vector3(0f, 0f, -1.5f)), carried.position)
        facesHead(carried, eyes, 1.5f)
        assertEquals(0f, carried.rotation.rotate(Vector3.RIGHT).y, 1e-4f)
        // Where the wearer is looking, as the bubble counts it...
        assertTrue(BubbleGaze.ready)
        assertEquals(40f, BubbleGaze.yawDegrees, 0.01f)
        assertEquals(-25f, BubbleGaze.pitchDegrees, 0.01f)
        // ...and put down with that seat it stays exactly there, with its neighbours, when the head moves on.
        val seat = OnBubble(1.5f, BubbleGaze.yawDegrees, BubbleGaze.pitchDegrees)
        val beside = layout.poseOf("beside", OnBubble(1.5f, across = 0.3f, up = 0.2f, carried = true))
        layout.frame(head(right = -80f, up = 10f))
        near(carried.position, layout.poseOf("pad", seat).position)
        near(beside.position, layout.poseOf("beside", seat.copy(across = 0.3f, up = 0.2f)).position)
    }

    @Test fun theBubbleGoesWhereTheWearerGoesAndItsFrontIsWhereTheyFaced() {
        // The front is the heading at the first placement, not the height the wearer happened to be looking at.
        val layout = SceneLayout().apply { frame(head(right = 30f, up = -20f)) }
        val first = layout.poseOf("screen", OnBubble(1.5f))
        near(head(right = 30f).transform(Vector3(0f, 0f, -1.5f)), first.position)
        // The head turns: it stays. The wearer walks three metres: it comes along.
        layout.frame(head(right = -90f))
        near(first.position, layout.poseOf("screen", OnBubble(1.5f)).position)
        val walked = Vector3(3f, 1.6f, -2f)
        layout.frame(head(right = -90f, at = walked))
        near(first.position.plus(walked.minus(eyes)), layout.poseOf("screen", OnBubble(1.5f)).position)
        // Recentered: the front is where the wearer faces now.
        layout.recenter()
        layout.frame(head(right = 100f, at = walked))
        near(head(right = 100f, at = walked).transform(Vector3(0f, 0f, -1.5f)), layout.poseOf("screen", OnBubble(1.5f)).position)
        // A leaning node (a keyboard) is where it would be, leant back by its tilt.
        val keys = layout.poseOf("keys", OnBubble(1.5f, tiltDegrees = 30f))
        assertEquals(kotlin.math.sin(rad(30f)), keys.rotation.rotate(Vector3(0f, 0f, 1f)).y, 1e-3f)
        assertTrue(abs(keys.position.minus(walked).length - 1.5f) < 1e-3f)
    }

    // ---- the bubble lock (BubbleLock) ----

    private fun angleBetween(a: Vector3, b: Vector3) = Math.toDegrees(kotlin.math.acos(a.normalized().dot(b.normalized()).coerceIn(-1f, 1f)).toDouble()).toFloat()

    @Test fun rigidLockFixesTheBubbleToTheHead() {
        BubbleLock.mode = BubbleLock.Mode.FREE
        try {
            val layout = SceneLayout().apply { frame(head()) }
            val before = layout.poseOf("screen", OnBubble(1.5f))
            // Free: turn the head 40 degrees right and the screen stays in the room, now 40 degrees to the left of the gaze.
            layout.frame(head(right = 40f))
            near(before.position, layout.poseOf("screen", OnBubble(1.5f)).position)
            // Rigid, set with the head turned: the screen is fixed where it is in view, and turns on with the head.
            BubbleLock.mode = BubbleLock.Mode.RIGID
            layout.frame(head(right = 40f))
            near(before.position, layout.poseOf("screen", OnBubble(1.5f)).position, 2e-3f)
            layout.frame(head(right = 70f, up = 20f))
            val turned = layout.poseOf("screen", OnBubble(1.5f))
            // It kept its place in view: 40 degrees left of the gaze, level, where it was before the 30 degree turn and the tip.
            val head70 = head(right = 70f, up = 20f)
            val inView = head70.inverse().transform(turned.position)
            val inViewBefore = head(right = 40f).inverse().transform(before.position)
            near(inViewBefore, inView, 3e-3f)
            // Unlocking keeps it where it has got to, levelled.
            BubbleLock.mode = BubbleLock.Mode.FREE
            layout.frame(head(right = 70f, up = 20f))
            val after = layout.poseOf("screen", OnBubble(1.5f))
            near(Vector3.UP, after.rotation.rotate(Vector3.UP), 1e-2f)
            assertTrue(angleBetween(Vector3(turned.position.x, 0f, turned.position.z), Vector3(after.position.x, 0f, after.position.z)) < 1f)
            layout.frame(head(right = 0f))
            near(after.position, layout.poseOf("screen", OnBubble(1.5f)).position, 1e-3f)  // and stays put again
        } finally { BubbleLock.mode = BubbleLock.Mode.FREE }
    }

    @Test fun sixDegreesKeepsTheBubbleInTheRoomUntilTheWearerWalksOff() {
        BubbleLock.sixDof = true
        try {
            val layout = SceneLayout().apply { frame(head()) }
            val start = layout.poseOf("screen", OnBubble(1.5f))
            // A step forward (0.3 m): the screen stays where it was, so it is now 1.2 m away, not 1.5.
            val step = eyes.plus(Vector3(0f, 0f, -0.3f))
            layout.frame(head(at = step))
            near(start.position, layout.poseOf("screen", OnBubble(1.5f)).position, 1e-3f)
            assertEquals(1.2f, layout.poseOf("screen", OnBubble(1.5f)).position.minus(step).length, 1e-3f)
            // Walking 2 m off: the centre is pulled along, staying roamMeters behind the head.
            val far = eyes.plus(Vector3(0f, 0f, -2f))
            layout.frame(head(at = far))
            near(far.plus(Vector3(0f, 0f, BubbleLock.roamMeters)), layout.bubbleCentre, 1e-3f)
            // Without six degrees the screen rides on the head: always 1.5 m ahead of it.
            BubbleLock.sixDof = false
            layout.frame(head(at = step))
            near(step.plus(Vector3(0f, 0f, -1.5f)), layout.poseOf("screen", OnBubble(1.5f)).position, 1e-3f)
        } finally { BubbleLock.sixDof = false }
    }

    @Test fun followLockIgnoresAGlanceToTheSide() {
        BubbleLock.mode = BubbleLock.Mode.FOLLOW
        try {
            var t = 0L
            val layout = SceneLayout().apply { clock = { t }; frame(head()) }
            val tick = 16_000_000L
            fun run(frames: Int, h: Pose3) { repeat(frames) { t += tick; layout.frame(h) } }
            run(5, head())
            val start = layout.poseOf("screen", OnBubble(1.5f))
            // A look 45 degrees to the side, held for a long while: inside the dead zone, so nothing comes round.
            for (i in 1..15) run(1, head(right = 3f * i))
            run(600, head(right = 45f))  // ~10 s
            near(start.position, layout.poseOf("screen", OnBubble(1.5f)).position, 1e-2f)
            // Further round, past the dead zone: it comes, and all the way, not just to the edge of the zone.
            for (i in 1..10) run(1, head(right = 45f + 3f * i))
            run(600, head(right = 75f))
            near(head(right = 75f).transform(Vector3(0f, 0f, -1.5f)), layout.poseOf("screen", OnBubble(1.5f)).position, 2e-2f)
        } finally { BubbleLock.mode = BubbleLock.Mode.FREE }
    }

    @Test fun followLockBringsTheFrontRoundAfterTheHeadIsStill() {
        BubbleLock.mode = BubbleLock.Mode.FOLLOW
        try {
            var t = 0L
            val layout = SceneLayout().apply { clock = { t }; frame(head()) }
            val tick = 16_000_000L
            fun run(frames: Int, h: Pose3) { repeat(frames) { t += tick; layout.frame(h) } }
            run(5, head())
            val start = layout.poseOf("screen", OnBubble(1.5f))
            // Turn 90 degrees right over half a second: the screen stays in the room while the head is moving.
            for (i in 1..30) run(1, head(right = 3f * i))
            near(start.position, layout.poseOf("screen", OnBubble(1.5f)).position, 1e-2f)
            // Still for under the wait: nothing yet.
            run(60, head(right = 90f))  // ~1 s
            near(start.position, layout.poseOf("screen", OnBubble(1.5f)).position, 1e-2f)
            // Still past the wait, and a few seconds more: the screen has come round to the front of the gaze.
            run(90, head(right = 90f))  // past 2 s
            val partWay = layout.poseOf("screen", OnBubble(1.5f))
            assertTrue("it should have started coming round", angleBetween(Vector3(partWay.position.x, 0f, partWay.position.z), Vector3(start.position.x, 0f, start.position.z)) > 2f)
            run(300, head(right = 90f))  // ~5 s more
            val there = layout.poseOf("screen", OnBubble(1.5f))
            near(head(right = 90f).transform(Vector3(0f, 0f, -1.5f)), there.position, 2e-2f)
            near(Vector3.UP, there.rotation.rotate(Vector3.UP), 1e-3f)
            // Unlocking leaves it there.
            BubbleLock.mode = BubbleLock.Mode.FREE
            run(2, head(right = 90f))
            near(there.position, layout.poseOf("screen", OnBubble(1.5f)).position, 1e-3f)
            run(2, head(right = 0f))
            near(there.position, layout.poseOf("screen", OnBubble(1.5f)).position, 1e-3f)
        } finally { BubbleLock.mode = BubbleLock.Mode.FREE }
    }
}
