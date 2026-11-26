package io.github.xrlink.protocol

/**
 * The Hub: phone apps in windows of their own around the wearer, next to the mirrored phone screen.
 *
 * Each window is an extra screen the phone makes for one app (through Shizuku: an ordinary app may not put other
 * apps on a screen of its own). The app runs on the phone; its screen comes to the glasses as a video stream of
 * its own, and the glasses' taps, scrolls and typing go back to that screen. The glasses number the windows.
 *
 * Message types 70 to 89 of the link (see [Link] for the framing).
 */
object HubLink {
    // ---- glasses -> phone ----
    /** The glasses want the Hub: the phone answers with [STATE], and when it can run windows, [APPS] and [ICON]s. */
    const val HELLO = 70
    /** Open a window: int window, UTF app (package/activity), int width, int height, int dpi (the screen to make). */
    const val OPEN = 71
    /** Close a window: int window. */
    const val CLOSE = 72
    /** A tap in a window: int window, float u, float v (0..1 across / down it). */
    const val TAP = 73
    /** A finger dragged in a window: int window, byte phase ([DRAG_START], [DRAG_MOVE], [DRAG_END]), float u, float v. */
    const val DRAG = 74
    /** A key for a window's app: int window, int key ([KEY_BACK], [KEY_ENTER], [KEY_BACKSPACE]). */
    const val KEY = 75
    /** Typing into a window's app: int window, UTF text. */
    const val TEXT = 76
    /** A window's video needs a full picture: int window. */
    const val KEYFRAME = 77

    // ---- phone -> glasses ----
    /** Whether windows can be made: byte state ([READY], [NO_SHIZUKU], [NOT_ALLOWED], [FAILED]), UTF what to do about it. */
    const val STATE = 80
    /** The apps to offer: int count, then per app UTF app (package/activity), UTF name. */
    const val APPS = 81
    /** One app's icon: UTF app, then a PNG. */
    const val ICON = 82
    /** A window is up (or isn't): int window, boolean ok, int width, int height (of its video), UTF note (why not). */
    const val OPENED = 83
    /** A window's video: int window, byte flags ([Link.FLAG_KEY], [Link.FLAG_CONFIG]), long presentation time (us), the H.264 bytes. */
    const val FRAME = 84
    /** A window closed on the phone's side: int window, UTF why. */
    const val CLOSED = 85

    const val DRAG_START = 0
    const val DRAG_MOVE = 1
    const val DRAG_END = 2

    const val KEY_BACK = 1
    const val KEY_ENTER = 2
    const val KEY_BACKSPACE = 3

    const val READY = 0
    /** Shizuku isn't installed or isn't running (it has to be started again after the phone restarts). */
    const val NO_SHIZUKU = 1
    /** Shizuku is running but Phone App hasn't been allowed to use it yet. */
    const val NOT_ALLOWED = 2
    const val FAILED = 3

    /** Windows open at once (each is a video encoder on the phone and a decoder on the glasses). */
    const val MAX_WINDOWS = 3
    const val MAX_APPS = 200

    /** A window's video frame, as [LinkMessage.payload] holds it. */
    fun frame(m: LinkMessage): Pair<Int, VideoFrame> {
        val d = m.body()
        val window = d.readInt()
        val flags = d.readUnsignedByte()
        val pts = d.readLong()
        val bytes = ByteArray(m.payload.size - 13)
        d.readFully(bytes)
        return window to VideoFrame(flags, pts, bytes)
    }
}
