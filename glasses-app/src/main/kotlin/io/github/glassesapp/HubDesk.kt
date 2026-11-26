package io.github.glassesapp

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import io.github.alexskuznetsov.xrspatial.scene.Placement
import io.github.alexskuznetsov.xrspatial.scene.PointerHit
import io.github.alexskuznetsov.xrspatial.scene.SpatialPanel
import io.github.alexskuznetsov.xrspatial.scene.SpatialScene
import io.github.alexskuznetsov.xrspatial.scene.SpatialSurface
import io.github.xrlink.protocol.HubLink
import io.github.xrlink.protocol.ShopLink
import io.github.xrlink.protocol.VideoFrame
import java.util.concurrent.ConcurrentHashMap

/**
 * The Hub's windows: phone apps, each on a screen of its own that the phone makes for it. They open in a row under
 * the Hub's icon and are named Hub 1, Hub 2, Hub 3 (the Hub itself is just "Hub"). Each has a drag strip on top:
 * tap it (or look at it and say "move") and the window comes off the row and rides with your gaze until the next
 * tap puts it down, on the bubble's grid. Minimise (the "—" button, or "minimize" while looking at it) folds a
 * window down to a named tab on the shelf low in your view; tapping the tab or saying its name brings it back.
 *
 * The apps run on the phone; each window's picture arrives as a video stream of its own, and taps, scrolls and
 * typing go back to its screen. A tap in a window also makes it the one the keyboard types into.
 */
class HubDesk(
    private val context: Context,
    private val scene: SpatialScene,
    private val link: PhoneLinkClient,
    /** The place of the point (x, y) metres right / up of the Hub's icon, z metres nearer the wearer. */
    private val at: (x: Float, y: Float, z: Float) -> Placement,
    /** The place on the bubble [yaw] / [pitch] degrees round (then x, y, z metres as above): a window off the row. */
    private val onBubble: (yaw: Float, pitch: Float, x: Float, y: Float, z: Float) -> Placement,
    /** The place riding on the wearer's gaze (the cursor at x = y = 0): a window being carried. */
    private val carriedAt: (x: Float, y: Float, z: Float) -> Placement,
    /** The place of the [index]th of [count] tabs on the shelf. */
    private val shelf: (index: Int, count: Int) -> Placement,
    /** Where the wearer looks (yaw, pitch in degrees), or null. */
    private val gaze: () -> Pair<Float, Float>?,
    /** The Hub icon's seat (yaw, pitch): the row hangs under it. */
    private val rowSeat: () -> Pair<Float, Float>,
    /** The nearest spot of the bubble's grid to (yaw, pitch). */
    private val snap: (yaw: Float, pitch: Float) -> Pair<Float, Float>,
    /** How far away the bubble is (metres). */
    private val distance: Float,
    private val say: (String) -> Unit,
) {
    inner class Window(val id: Int, val number: Int, val app: String, val label: String, val wide: Boolean) {
        val videoW = if (wide) WIDE_W else TALL_W
        val videoH = if (wide) WIDE_H else TALL_H
        val widthM = if (wide) WIDE_WIDTH else TALL_WIDTH
        val heightM get() = widthM * videoH / videoW
        val decoder = VideoDecoder { link.hubKeyFrame(id) }
        val bar = AppBarView(context, (widthM * LinkPpm).toInt(), hub = true).also { it.title = "Hub $number · $label"; it.wide = wide }
        val barPanel = SpatialPanel(bar, widthM, pixelsPerMeter = LinkPpm)
        val tab = TabView(context).also { it.title = "Hub $number · $label" }
        val tabPanel = SpatialPanel(tab, TabView.W / LinkPpm, pixelsPerMeter = LinkPpm)
        lateinit var surface: SpatialSurface
        var up = false            // the phone has made its screen
        var openedAt = 0L
        /** Off the row: its drag strip sits at ([yaw], [pitch]) on the bubble. */
        var detached = false
        var yaw = 0f
        var pitch = 0f
        /** Pushed this many degrees aside while walking (see [walkAside]). */
        var walkYaw = 0f
        var minimised = false
        // Its middle in the row, metres from the Hub icon (set by [layout]).
        var rowX = 0f
        var rowY = 0f
        val name get() = "Hub $number"
        val barH get() = bar.heightPx / LinkPpm
        /** Its place shows the drag strip at the seat; the picture hangs under it by this much (metres, to its middle). */
        val drop get() = barH / 2 + ROW_GAP / 2 + heightM / 2
        /** The app's package (for a web address or a route: the app that shows it, "" for the phone's usual one). */
        val pkg get() = ShopLink.parseView(app)?.first ?: app.substringBefore('/')
    }

    private val main = Handler(Looper.getMainLooper())
    private val windows = ArrayList<Window>()                      // in the order they opened
    private val decoders = ConcurrentHashMap<Int, VideoDecoder>()  // for the network thread
    private var nextId = 1

    /** The window the keyboard types into (the last one tapped), or null: typing goes to the phone's own screen. */
    var focus: Window? = null
        private set

    /** The window riding on the gaze, or null. */
    var carried: Window? = null
        private set
    val carrying get() = carried != null

    val count get() = windows.size
    val isEmpty get() = windows.isEmpty()
    val all: List<Window> get() = windows.toList()

    fun window(number: Int) = windows.firstOrNull { it.number == number }
    fun owns(node: Any?) = windowOf(node) != null
    fun surfaceOf(node: Any?): Window? = if (node == null) null else windows.firstOrNull { it.surface === node && !it.minimised }
    private fun barOf(node: Any?): Window? = if (node == null) null else windows.firstOrNull { it.barPanel === node && !it.minimised }
    private fun tabOf(node: Any?): Window? = if (node == null) null else windows.firstOrNull { it.tabPanel === node && it.minimised }
    /** The window whose picture, bar or tab [node] is. */
    fun windowOf(node: Any?): Window? = surfaceOf(node) ?: barOf(node) ?: tabOf(node)

    /** Typing has gone back to the phone's own screen (it was tapped). */
    fun dropFocus() { focus = null }

    /** Opens [app] (package/activity, or a [ShopLink.view]) in a new window; with three open, the oldest makes way. */
    fun open(app: String, label: String, wide: Boolean = false, number: Int = 0, like: Window? = null): Window {
        if (windows.size >= HubLink.MAX_WINDOWS) windows.minByOrNull { it.openedAt }?.let { close(it, tellPhone = true) }
        val n = number.takeIf { it in 1..HubLink.MAX_WINDOWS && window(it) == null } ?: (1..HubLink.MAX_WINDOWS).first { window(it) == null }
        val w = Window(nextId++, n, app, label, wide)
        w.openedAt = SystemClock.uptimeMillis()
        if (like != null && like.detached) { w.detached = true; w.yaw = like.yaw; w.pitch = like.pitch }
        w.decoder.setSize(w.videoW, w.videoH)
        w.surface = SpatialSurface(w.videoW, w.videoH, w.widthM, at(0f, 0f, 0f)) { s: Surface? ->
            // Only a window still open hands its decoder a surface (a closed one's last report is ignored).
            if (windows.contains(w)) w.decoder.setSurface(s)
        }
        windows.add(w)
        decoders[w.id] = w.decoder
        scene.add(w.surface)
        scene.add(w.barPanel)
        layout()
        w.barPanel.update()
        focus = w
        link.hubOpen(w.id, app, w.videoW, w.videoH, if (wide) WIDE_DPI else TALL_DPI)
        Log.i(TAG, "hub: asked the phone for ${w.name}: $label, " + if (wide) "wide" else "tall")
        return w
    }

    /** A web address, or a Google Maps route ([pkg] = Maps), in a window of its own. */
    fun openView(uri: String, pkg: String, label: String) = open(ShopLink.view(uri, pkg), label)

    private fun close(w: Window, tellPhone: Boolean) {
        if (!windows.remove(w)) return
        decoders.remove(w.id)
        if (focus === w) focus = null
        if (carried === w) carried = null
        scene.remove(w.surface)
        scene.remove(w.barPanel)
        scene.remove(w.tabPanel)
        w.decoder.quit()
        if (tellPhone) link.hubClose(w.id)
        layout()
        Log.i(TAG, "hub: ${w.name} (${w.label}) closed")
    }

    /** Every window away; [tellPhone] false when the phone is gone anyway. */
    fun closeAll(tellPhone: Boolean) { for (w in windows.toList()) close(w, tellPhone) }

    /** Puts every window in its place: in the row, off it on the bubble, riding the gaze, or as a tab on the shelf. */
    fun layout() {
        // The row: the windows that haven't been moved off it, side by side under the icon, centred.
        val row = windows.filter { !it.detached && !it.minimised && it !== carried }
        val total = row.sumOf { it.widthM.toDouble() }.toFloat() + GAP * (row.size - 1).coerceAtLeast(0)
        var x = -total / 2
        for (w in row) {
            val cx = x + w.widthM / 2
            val barY = -(ICON_M / 2 + ROW_GAP + w.barH / 2)
            w.rowX = cx
            w.rowY = barY - w.drop
            w.barPanel.placement = at(cx, barY, 0f)
            w.surface.placement = at(cx, barY - w.drop, 0f)
            x += w.widthM + GAP
        }
        for (w in windows) {
            when {
                w === carried -> {
                    w.barPanel.placement = carriedAt(0f, 0f, 0.02f)
                    w.surface.placement = carriedAt(0f, -w.drop, 0.02f)
                }
                w.detached && !w.minimised -> {
                    w.barPanel.placement = onBubble(w.yaw + w.walkYaw, w.pitch, 0f, 0f, 0f)
                    w.surface.placement = onBubble(w.yaw + w.walkYaw, w.pitch, 0f, -w.drop, 0f)
                }
            }
            w.surface.visible = !w.minimised
            w.barPanel.visible = !w.minimised
            w.bar.carried = w === carried
        }
        // The shelf: a tab for each minimised window, in number order.
        val tabs = windows.filter { it.minimised }.sortedBy { it.number }
        for (w in windows) if (!w.minimised) scene.remove(w.tabPanel)
        for ((i, w) in tabs.withIndex()) {
            w.tabPanel.placement = shelf(i, tabs.size)
            scene.remove(w.tabPanel)
            scene.add(w.tabPanel)
            w.tabPanel.update()
        }
        for (w in windows) if (!w.minimised) w.barPanel.update()
    }

    /** Where [w]'s picture is (yaw, pitch of its middle), or null while it rides on the gaze. */
    fun center(w: Window): Pair<Float, Float>? = when {
        w === carried -> null
        w.detached -> (w.yaw + w.walkYaw) to (w.pitch - deg(w.drop))
        else -> rowSeat().let { (yaw, pitch) -> (yaw + deg(w.rowX)) to (pitch + deg(w.rowY)) }
    }

    private fun deg(m: Float) = Math.toDegrees(Math.atan((m / distance).toDouble())).toFloat()

    /** The whole view turned (bars, "hub two"): the windows off the row turn with it. */
    fun shift(dYaw: Float, dPitch: Float) {
        for (w in windows) if (w.detached) { w.yaw = turned(w.yaw + dYaw); w.pitch += dPitch }
    }

    /** While walking: each window off the row pushed [aside] degrees (by its middle's yaw); null puts them back. */
    fun walkAside(aside: ((Float) -> Float)?) {
        for (w in windows) w.walkYaw = if (aside == null || !w.detached) 0f else aside(w.yaw)
        layout()
    }

    // ---- moving and minimising ----

    /** Picks [w] up: off the row (or the shelf), riding on the gaze until [drop]. */
    fun carry(w: Window) {
        carried?.let { if (it !== w) drop() }
        w.minimised = false
        w.detached = true
        w.walkYaw = 0f
        carried = w
        layout()
        say("Moving ${w.name} · look where you want it, then tap to put it down")
        Log.i(TAG, "hub: carrying ${w.name}")
    }

    /** Puts the carried window down where you are looking, on the grid. */
    fun drop() {
        val w = carried ?: return
        carried = null
        gaze()?.let { (yaw, pitch) -> snap(yaw, pitch).let { (y, p) -> w.yaw = y; w.pitch = p } }
        layout()
        say("${w.name} placed")
        Log.i(TAG, "hub: put ${w.name} down ${w.yaw.toInt()} degrees round, ${w.pitch.toInt()} up")
    }

    fun minimise(w: Window) {
        if (carried === w) carried = null
        // A window minimised from the row comes back where it was, now off the row.
        if (!w.detached) center(w)?.let { (yaw, pitch) -> w.detached = true; w.yaw = yaw; w.pitch = pitch + deg(w.drop) }
        w.minimised = true
        if (focus === w) focus = null
        layout()
        say("${w.name} minimised · tap its tab or say \"${w.name.lowercase()}\" to bring it back")
        Log.i(TAG, "hub: ${w.name} minimised")
    }

    fun restore(w: Window) {
        if (!w.minimised) return
        w.minimised = false
        layout()
        w.barPanel.update()
        link.hubKeyFrame(w.id)  // a fresh picture straight away
        Log.i(TAG, "hub: ${w.name} back")
    }

    // ---- from the phone ----

    fun onOpened(id: Int, ok: Boolean, width: Int, height: Int, note: String) {
        val w = windows.firstOrNull { it.id == id } ?: return
        if (!ok) {
            close(w, tellPhone = false)
            say("${w.label} couldn't open in a window: $note")
            return
        }
        w.up = true
        if (width != w.videoW || height != w.videoH) w.decoder.setSize(width, height)  // the phone rounded the size
        say("${w.label} is open as ${w.name}: tap its top strip to move it, \"—\" to minimise")
    }

    /** A frame of window [id]'s video (the network thread). */
    fun onFrame(id: Int, frame: VideoFrame) { decoders[id]?.feed(frame) }

    fun onClosed(id: Int, why: String) {
        val w = windows.firstOrNull { it.id == id } ?: return
        close(w, tellPhone = false)
        say("${w.name} (${w.label}) closed: $why")
    }

    // ---- from the wearer ----

    /** A tap at [hit]: true when it was on one of the Hub's windows, bars or tabs (and has been dealt with). */
    fun tap(hit: PointerHit): Boolean {
        tabOf(hit.node)?.let { w ->
            w.tab.flash = true; w.tabPanel.update()
            main.postDelayed({ w.tab.flash = false; w.tabPanel.update() }, 160)
            restore(w)
            return true
        }
        surfaceOf(hit.node)?.let { w ->
            focus = w
            link.hubTap(w.id, hit.u, hit.v)
            Log.i(TAG, "hub: tap in ${w.name} (${w.label}), ${(hit.u * 100).toInt()}% across, ${(hit.v * 100).toInt()}% down")
            return true
        }
        val w = barOf(hit.node) ?: return false
        val button = w.bar.buttonAt(hit.pixelX, hit.pixelY, 3f)
        if (button == AppBarView.NONE) return true
        w.bar.flash = button; w.barPanel.update()
        main.postDelayed({ w.bar.flash = AppBarView.NONE; if (windows.contains(w)) w.barPanel.update() }, 160)
        when (button) {
            AppBarView.MOVE -> carry(w)
            AppBarView.MIN -> minimise(w)
            AppBarView.BACK -> link.hubKey(w.id, HubLink.KEY_BACK)
            AppBarView.UP -> swipe(w, 0.3f, 0.7f)    // the page moves down: what is above comes into view
            AppBarView.DOWN -> swipe(w, 0.7f, 0.3f)
            AppBarView.SHAPE -> {
                // The same app on a screen of the other shape, with the same name and place.
                val order = windows.indexOf(w)
                close(w, tellPhone = true)
                val made = open(w.app, w.label, !w.wide, number = w.number, like = w)
                windows.remove(made)
                windows.add(order.coerceIn(0, windows.size), made)
                layout()
            }
            AppBarView.CLOSE -> { close(w, tellPhone = true); say("${w.name} closed") }
        }
        return true
    }

    // A finger drawn down or up the middle of the window, in a few steps.
    private fun swipe(w: Window, from: Float, to: Float) {
        link.hubDrag(w.id, HubLink.DRAG_START, 0.5f, from)
        val steps = 6
        for (i in 1..steps) main.postDelayed({
            if (!windows.contains(w)) return@postDelayed
            val v = from + (to - from) * i / steps
            link.hubDrag(w.id, if (i == steps) HubLink.DRAG_END else HubLink.DRAG_MOVE, 0.5f, v)
        }, 30L * i)
    }

    /** How tappable what the cursor is on is (as the activity's cursor wants it): 1 in a window, 2 on a button or tab, 0 between. */
    fun target(hit: PointerHit): Int {
        if (surfaceOf(hit.node) != null) return 1
        if (tabOf(hit.node) != null) return 2
        val w = barOf(hit.node) ?: return 0
        return if (w.bar.buttonAt(hit.pixelX, hit.pixelY, 3f) != AppBarView.NONE) 2 else 0
    }

    /** Lights the bar button or tab under the cursor (call every tick with the cursor's hit, or null). */
    fun hover(hit: PointerHit?) {
        for (w in windows) {
            if (w.minimised) {
                val on = hit != null && hit.node === w.tabPanel
                if (on != w.tab.hover) { w.tab.hover = on; w.tabPanel.update() }
                continue
            }
            val h = if (hit != null && hit.node === w.barPanel) w.bar.buttonAt(hit.pixelX, hit.pixelY, 3f) else AppBarView.NONE
            if (h != w.bar.hover) { w.bar.hover = h; w.barPanel.update() }
        }
    }

    // ---- typing and scrolling, for the window in focus ----

    fun text(text: String) { focus?.let { link.hubText(it.id, text) } }
    fun key(key: Int) { focus?.let { link.hubKey(it.id, key) } }
    fun drag(w: Window, phase: Int, u: Float, v: Float) { if (windows.contains(w)) link.hubDrag(w.id, phase, u, v) }

    /** For the log, every few seconds: how each window's video keeps up. */
    fun stats(): String = windows.joinToString("; ") { "${it.name} ${it.decoder.takeStats()}" }

    private fun turned(degrees: Float): Float {
        var d = degrees % 360f
        if (d > 180f) d -= 360f
        if (d <= -180f) d += 360f
        return d
    }

    companion object {
        private const val TAG = "XrPhone"
        const val LinkPpm = 800f          // the activity's UI_PPM
        const val ICON_M = 96 / LinkPpm   // the Hub icon's size
        const val ROW_GAP = 0.02f
        const val GAP = 0.05f             // between windows
        // A phone-shaped window, and a wide one (a tablet on its side): the screen the phone makes, and its size in the bubble.
        const val TALL_W = 720
        const val TALL_H = 1280
        const val TALL_DPI = 240
        const val TALL_WIDTH = 0.56f
        const val WIDE_W = 1280
        const val WIDE_H = 800
        const val WIDE_DPI = 200
        const val WIDE_WIDTH = 1.0f
    }
}
