package io.github.alexskuznetsov.xrspatial.scene

/**
 * On the bubble: a sphere around the wearer's head that every node on it faces the middle of. Look right and
 * what is placed to the right is there, facing you square on, the same distance away as what is in front; it is
 * not a flat wall seen from the side. The bubble stays around the head wherever the wearer goes.
 *
 * A node's place is given in two steps, so that panels which belong together keep their arrangement wherever
 * on the bubble they are put:
 *
 * - the **seat** of the group the node belongs to: [yawDegrees] to the right of the bubble's front and
 *   [pitchDegrees] above the horizon. The front is the way the wearer was facing when the first node was placed
 *   (or the scene was last recentered); the horizon is level, whichever way the head is tipped;
 * - the node's own place around that seat: [up] metres higher and [across] metres to the right at that height,
 *   measured along the bubble's surface (so the group wraps round the wearer rather than lying flat), and [lift]
 *   metres off the surface towards the wearer, for one panel in front of another.
 *
 * Every node is level: it faces the wearer's head with its top edge horizontal, wherever on the bubble it is,
 * like a picture hung straight. Nodes of a group with the same [up] are in a level row.
 *
 * A [carried] node rides with the gaze instead: its seat is wherever the wearer is looking, each frame (kept
 * level: no roll). To put a group somewhere, carry it, and when the wearer says "here", read [BubbleGaze] and
 * give its nodes that seat.
 *
 * [tiltDegrees] leans the node back from facing the wearer by that much (a keyboard).
 */
data class OnBubble(
    val radius: Float = 1.5f,
    val yawDegrees: Float = 0f,
    val pitchDegrees: Float = 0f,
    val across: Float = 0f,
    val up: Float = 0f,
    val lift: Float = 0f,
    val tiltDegrees: Float? = null,
    val carried: Boolean = false,
) : Placement

/**
 * Where on the bubble the wearer is looking now, as a seat for [OnBubble]: updated every frame once the bubble
 * has a front ([ready]). One scene's worth: it is the last scene drawn that writes it.
 */
object BubbleGaze {
    /** The bubble has a front: the two angles mean something. */
    @Volatile var ready = false
        internal set
    /** Degrees to the right of the bubble's front (-180..180). */
    @Volatile var yawDegrees = 0f
        internal set
    /** Degrees above the horizon. */
    @Volatile var pitchDegrees = 0f
        internal set
}

/**
 * How the bubble as a whole sits in the room. One scene's worth, set from any thread, read by the scene each
 * frame.
 *
 * - [Mode.FREE]: the bubble stays put in the room: turn your head and you look at a different part of it
 *   (three degrees of freedom, the ordinary way).
 * - [Mode.FOLLOW]: the same, but once your head has been still for [stillSeconds] the bubble turns gently
 *   round until its front is in front of you again, at [turnDegreesPerSecond] at most. Turn a corner and what
 *   you were looking at comes back round to you by itself. Only round the vertical: looking down for a while
 *   doesn't drag the bubble down.
 * - [Mode.RIGID]: the bubble is fixed to the glasses, as it stands when the mode is set: it turns and tips with
 *   your head and nothing on it moves in your view.
 *
 * Leaving RIGID or FOLLOW keeps the bubble where it has got to (levelled, on leaving RIGID): nothing jumps.
 */
object BubbleLock {
    enum class Mode { FREE, FOLLOW, RIGID }

    @Volatile var mode = Mode.FREE
    /** FOLLOW: the head still this long before the bubble starts coming round. */
    @Volatile var stillSeconds = 2f
    /** FOLLOW: how fast the bubble comes round at most; it slows as it gets there. */
    @Volatile var turnDegreesPerSecond = 45f
    /** FOLLOW: the head turning slower than this counts as still. */
    @Volatile var stillDegreesPerSecond = 10f
    /**
     * FOLLOW: the bubble stays put until the head has turned at least this far from its front (most of a head
     * turn: the body turns past about 70), so looking at something beside you doesn't bring everything round.
     * Once it starts coming it comes all the way.
     */
    @Volatile var followAfterDegrees = 60f

    /**
     * Six degrees of freedom: the bubble's centre stays where it is in the room, so walking towards a panel brings
     * it closer and bigger, and leaning in reads small text. Off (three degrees), the centre rides on the head and
     * only turning the head matters. Needs the glasses to report where the head is, not only which way it points.
     */
    @Volatile var sixDof = false
    /**
     * Six degrees: how far the head may go from the bubble's centre before the centre is pulled along after it
     * (so the bubble walks with the wearer, but only when they really walk; a step or a lean leaves it be).
     */
    @Volatile var roamMeters = 0.9f
}
