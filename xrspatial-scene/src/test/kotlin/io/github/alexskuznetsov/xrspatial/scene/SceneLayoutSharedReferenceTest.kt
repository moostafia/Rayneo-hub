package io.github.alexskuznetsov.xrspatial.scene

import io.github.alexskuznetsov.xrspatial.Pose3
import io.github.alexskuznetsov.xrspatial.Quaternion
import io.github.alexskuznetsov.xrspatial.Vector3
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.abs

/** Nodes in front of the user are placed from one shared reference, whenever each of them first shows up. */
class SceneLayoutSharedReferenceTest {
    // The view matrix of an eye at [eye]: the inverse of its pose.
    private fun viewOf(eye: Pose3): FloatArray {
        val x = eye.rotation.rotate(Vector3.RIGHT); val y = eye.rotation.rotate(Vector3.UP); val z = eye.rotation.rotate(Vector3(0f, 0f, 1f))
        val t = eye.position
        return floatArrayOf(x.x, y.x, z.x, 0f, x.y, y.y, z.y, 0f, x.z, y.z, z.z, 0f, -x.dot(t), -y.dot(t), -z.dot(t), 1f)
    }

    private fun SceneLayout.frame(head: Pose3, epoch: Int = 1) {
        for (eye in 0..1) onEye(eye, viewOf(head.times(Pose3(Vector3(if (eye == 0) -0.032f else 0.032f, 0f, 0f)))), head, epoch)
    }

    private fun lookingDown(degrees: Float) =
        Pose3(Vector3(0f, 1.6f, 0f), Quaternion.axisAngle(Vector3.RIGHT, -Math.toRadians(degrees.toDouble()).toFloat()))

    private val screen = Placement.InFrontOfUser(1.5f, Vector3(0f, 0f, 0f))
    private val toolbar = Placement.InFrontOfUser(1.5f, Vector3(0f, 0.6f, 0f))

    private fun assertSame(expected: Pose3, actual: Pose3) {
        assertEquals(0f, expected.position.minus(actual.position).length, 1e-4f)
        val dot = expected.rotation.x * actual.rotation.x + expected.rotation.y * actual.rotation.y +
            expected.rotation.z * actual.rotation.z + expected.rotation.w * actual.rotation.w
        assertEquals(1f, abs(dot), 1e-4f)
    }

    @Test fun aNodeThatShowsUpLaterLinesUpWithTheOnesAlreadyThere() {
        // Both placed in the same frame: where they belong.
        val together = SceneLayout().apply { frame(lookingDown(0f)) }
        val wantToolbar = together.poseOf("toolbar", toolbar)
        val wantScreen = together.poseOf("screen", screen)

        // The toolbar first; the screen only after the head has tipped 20 degrees down (a video panel that waited
        // for its first picture).
        val layout = SceneLayout().apply { frame(lookingDown(0f)) }
        assertSame(wantToolbar, layout.poseOf("toolbar", toolbar))
        layout.frame(lookingDown(20f))
        assertSame(wantScreen, layout.poseOf("screen", screen))
        assertSame(wantToolbar, layout.poseOf("toolbar", toolbar))
    }

    @Test fun recenterMovesEverythingTogether() {
        val layout = SceneLayout().apply { frame(lookingDown(0f)) }
        layout.poseOf("toolbar", toolbar)
        layout.frame(lookingDown(20f))
        layout.poseOf("screen", screen)

        layout.recenter()
        val head = lookingDown(35f)
        layout.frame(head)
        val want = SceneLayout().apply { frame(head) }
        assertSame(want.poseOf("screen", screen), layout.poseOf("screen", screen))
        // Asked for a few frames later, with the head somewhere else again: still from the recenter's reference.
        layout.frame(lookingDown(-10f))
        assertSame(want.poseOf("toolbar", toolbar), layout.poseOf("toolbar", toolbar))
    }

    @Test fun aNodePlacedAtGazeGoesWhereTheWearerLooksThen() {
        val card = object : PlacedAtGaze {}
        val layout = SceneLayout().apply { frame(lookingDown(0f)) }
        val wantToolbar = layout.poseOf("toolbar", toolbar)
        // The card turns up with the head tipped 25 degrees down: it is in front of that, not of the layout.
        val head = lookingDown(25f)
        layout.frame(head)
        val there = SceneLayout().apply { frame(head) }.poseOf("x", screen)
        assertSame(there, layout.poseOf(card, screen))
        // It stays there as the head moves on, and did not disturb the rest.
        layout.frame(lookingDown(-15f))
        assertSame(there, layout.poseOf(card, screen))
        assertSame(wantToolbar, layout.poseOf("toolbar", toolbar))
        assertSame(SceneLayout().apply { frame(lookingDown(0f)) }.poseOf("screen", screen), layout.poseOf("screen", screen))
        // Given a different placement, it comes in front of the wearer again.
        val again = Placement.InFrontOfUser(1.5f, Vector3(0f, 0f, 0.0001f))
        assertSame(SceneLayout().apply { frame(lookingDown(-15f)) }.poseOf("x", again), layout.poseOf(card, again))
    }

    @Test fun aNewTrackingSessionStartsAfresh() {
        val layout = SceneLayout().apply { frame(lookingDown(0f), epoch = 1) }
        layout.poseOf("screen", screen)
        val head = lookingDown(30f)
        layout.frame(head, epoch = 2)
        assertSame(SceneLayout().apply { frame(head) }.poseOf("screen", screen), layout.poseOf("screen", screen))
    }
}
