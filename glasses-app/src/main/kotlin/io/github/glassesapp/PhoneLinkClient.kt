package io.github.glassesapp

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.xrlink.protocol.AiLink
import io.github.xrlink.protocol.HubLink
import io.github.xrlink.protocol.ShopLink
import io.github.xrlink.protocol.Link
import io.github.xrlink.protocol.LinkReader
import io.github.xrlink.protocol.LinkWriter
import io.github.xrlink.protocol.VideoFrame
import io.github.xrlink.protocol.ViewLink
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The Glasses App side of the link: finds the phone (last address that worked, then the local network's name service,
 * then the hotspot's gateway, which is the phone when the glasses use its hotspot), pairs with the PIN, receives
 * video and the focused text box, and sends input. Reconnects by itself. Callbacks arrive on the main thread,
 * except [Listener.onFrame] (network thread, for the decoder).
 */
class PhoneLinkClient(private val context: Context, private val listener: Listener) {
    interface Listener {
        fun onStatus(text: String)
        fun onConnected(connected: Boolean)
        /** The phone refused the PIN (or none is saved yet): ask for it, then call [setPin]. */
        fun onPinNeeded()
        /** A notice from the phone to show the wearer ([title], [text]). */
        fun onInfo(title: String, text: String)
        /** A spoken action to do at the cursor (Link.ACTION_...). */
        fun onAction(action: Int)
        fun onVideoSize(width: Int, height: Int)
        fun onFrame(frame: VideoFrame)
        fun onField(editable: Boolean, caret: Int, text: String)
        /** Voice tapping: numbered targets to draw (empty: hide). */
        fun onMarks(marks: List<MarksView.Mark>)
        /** Voice tapping: number mode on/off and what the phone heard. */
        fun onVoice(numberMode: Boolean, heard: String)
        /** A Eye: what the phone makes of the camera's picture ("" when unsure), and how sure (0..1). */
        fun onAiLabel(text: String, sure: Float)
        /** A Eye: how a question is getting on. */
        fun onAiStatus(text: String)
        /** A Eye: an answer to show ([ok]), or why there is none; [kind] and [id] are the AiLink.KIND_ and the number it was asked with. */
        fun onAiResult(kind: Int, id: Int, ok: Boolean, title: String, text: String)
        /** A Eye: the wearer said one of AiWords. */
        fun onAiSaid(word: String)
        /** Pocket mode on the phone went on or off; [note] says why it can't ("" when it can). */
        fun onBlackout(on: Boolean, note: String)
        /** In pocket mode the dark screen is a trackpad: [what] is one of [ViewLink]'s TRACKPAD_ kinds; a move's [dx], [dy] are fractions of the phone's screen. */
        fun onTrackpad(what: Int, dx: Float, dy: Float)
        /** The phone's screen is standing still: no new pictures are coming, and that is not a fault. */
        fun onVideoStill()
        /** The Hub: whether the phone can run app windows ([state] is one of HubLink's), and what to do if not. */
        fun onHubState(state: Int, note: String)
        /** The Hub: the phone's apps on offer, as "package/activity" and name. */
        fun onHubApps(apps: List<Pair<String, String>>)
        fun onHubIcon(app: String, icon: android.graphics.Bitmap)
        /** The Hub: a window asked for is up ([ok], its video [width] x [height]) or isn't ([note] says why). */
        fun onHubOpened(window: Int, ok: Boolean, width: Int, height: Int, note: String)
        /** The Hub: a frame of a window's video (the network thread, like [onFrame]). */
        fun onHubFrame(window: Int, frame: VideoFrame)
        /** The Hub: the phone closed a window. */
        fun onHubClosed(window: Int, why: String)
        /** "Check the price": the list for question [id] (sent just before its result). */
        fun onShopList(id: Int, item: String, place: String, page: Int, rows: List<ShopLink.Row>) {}
        /** The Maps arrow: Google Maps' next turn ([active] false: the route ended). */
        fun onNav(active: Boolean, distance: String, instruction: String, arrow: android.graphics.Bitmap?) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val prefs = context.getSharedPreferences("xrphone", Context.MODE_PRIVATE)
    private val sender = Executors.newSingleThreadExecutor()
    @Volatile private var running = false
    @Volatile private var socket: Socket? = null
    @Volatile private var writer: LinkWriter? = null
    @Volatile private var thread: Thread? = null

    val connected: Boolean get() = writer != null

    fun start() {
        if (running) return
        running = true
        // Known as the current thread before it runs: it checks that first thing.
        val t = Thread({ loop() }, "xrphone-link")
        thread = t
        t.start()
    }

    fun stop() {
        running = false
        val wasConnected = writer != null
        runCatching { socket?.close() }
        thread?.interrupt()
        thread = null
        if (wasConnected) post { listener.onConnected(false) }
    }

    /*
     * True on the connection thread that is the current one. A stop() followed quickly by a start() (the app
     * paused and resumed) leaves the old thread still finishing a search while a new one starts; "running" is
     * true again by then, so it can't tell them apart. The old thread carried on, and two threads each connected
     * about once a second, every connection throwing the other's out: the picture never stayed up.
     */
    private fun current() = running && thread === Thread.currentThread()

    fun setPin(pin: String) {
        prefs.edit().putString("pin", pin.trim()).apply()
        runCatching { socket?.close() }  // reconnect with it
    }

    // ---- input to the phone (sent off the main thread) ----

    fun tap(u: Float, v: Float) = send { it.point(Link.TAP, u, v) }
    fun dragStart(u: Float, v: Float) = send { it.point(Link.DRAG_START, u, v) }
    fun dragMove(u: Float, v: Float) = send { it.point(Link.DRAG_MOVE, u, v) }
    fun dragEnd(u: Float, v: Float) = send { it.point(Link.DRAG_END, u, v) }
    fun text(t: String) = send { it.text(t) }
    fun key(k: Int) = send { it.key(k) }
    fun global(a: Int) = send { it.global(a) }
    fun requestKeyFrame() = send { it.send(Link.REQUEST_KEYFRAME) }
    /** Microphone audio for voice tapping (dropped while not connected). */
    fun audio(pcm: ByteArray) = send { it.sendRaw(Link.AUDIO, pcm) }

    // ---- A Eye ----

    fun aiMode(on: Boolean) = send { it.send(AiLink.MODE) { d -> d.writeBoolean(on) } }
    fun aiSnapshot(pictures: List<ByteArray>) = send { it.send(AiLink.SNAPSHOT) { d -> AiLink.writePictures(d, pictures) } }
    /** [id] numbers the question: the answer comes back with it. */
    fun aiAsk(kind: Int, id: Int) = send { it.send(AiLink.ASK) { d -> d.writeInt(kind); d.writeInt(id) } }
    /** Random information about [pictures], other than [said] (the facts already told about this view). */
    fun aiRandom(id: Int, pictures: List<ByteArray>, said: List<String>) =
        send { it.send(AiLink.RANDOM) { d -> d.writeInt(id); AiLink.writePictures(d, pictures); AiLink.writeSaid(d, said) } }
    fun aiStop() = send { it.send(AiLink.STOP) }
    /** The phone's screen is folded up (true: send no pictures) or open again. */
    fun videoPause(paused: Boolean) = send { it.send(ViewLink.VIDEO_PAUSE) { d -> d.writeBoolean(paused) } }
    /** How big a picture to send: [side] pixels along its long side at most (the Display panel's "Phone detail"). */
    fun videoDetail(side: Int) = send { it.send(ViewLink.VIDEO_DETAIL) { d -> d.writeInt(side) } }
    /** Pocket mode: the phone's own screen black and deaf to touches, or back. */
    fun blackout(on: Boolean) = send { it.send(ViewLink.BLACKOUT) { d -> d.writeBoolean(on) } }
    /** Pocket mode by itself when the phone is pocketed while connected, or not. */
    fun blackoutAuto(on: Boolean) = send { it.send(ViewLink.BLACKOUT_AUTO) { d -> d.writeBoolean(on) } }

    // ---- the Hub: phone apps in windows of their own ----

    fun hubHello() = send { it.send(HubLink.HELLO) }
    fun hubOpen(window: Int, app: String, width: Int, height: Int, dpi: Int) =
        send { it.send(HubLink.OPEN) { d -> d.writeInt(window); d.writeUTF(app); d.writeInt(width); d.writeInt(height); d.writeInt(dpi) } }
    fun hubClose(window: Int) = send { it.send(HubLink.CLOSE) { d -> d.writeInt(window) } }
    fun hubTap(window: Int, u: Float, v: Float) = send { it.send(HubLink.TAP) { d -> d.writeInt(window); d.writeFloat(u); d.writeFloat(v) } }
    fun hubDrag(window: Int, phase: Int, u: Float, v: Float) =
        send { it.send(HubLink.DRAG) { d -> d.writeInt(window); d.writeByte(phase); d.writeFloat(u); d.writeFloat(v) } }
    fun hubKey(window: Int, key: Int) = send { it.send(HubLink.KEY) { d -> d.writeInt(window); d.writeInt(key) } }
    fun hubText(window: Int, text: String) = send { it.send(HubLink.TEXT) { d -> d.writeInt(window); d.writeUTF(text) } }
    fun hubKeyFrame(window: Int) = send { it.send(HubLink.KEYFRAME) { d -> d.writeInt(window) } }

    // ---- the price list and the Maps arrow ----

    /** The next five nearby and five online for the item last asked about. */
    fun shopMore(id: Int) = send { it.send(ShopLink.MORE) { d -> d.writeInt(id) } }
    /** Whether Google Maps' turn-by-turn should come to the glasses. */
    fun navWatch(on: Boolean) = send { it.send(ShopLink.NAV_WATCH) { d -> d.writeBoolean(on) } }

    /** The camera's live picture, a few a second. One waits to go out at a time: on a slow link the newer ones are skipped. */
    fun aiPreview(jpeg: ByteArray) {
        val w = writer ?: return
        if (!previewWaiting.compareAndSet(false, true)) return
        sender.execute {
            try { w.sendRaw(AiLink.PREVIEW, jpeg) } catch (e: Exception) { runCatching { socket?.close() } } finally { previewWaiting.set(false) }
        }
    }

    private val previewWaiting = AtomicBoolean(false)

    private fun send(block: (LinkWriter) -> Unit) {
        val w = writer ?: return
        sender.execute { runCatching { block(w) }.onFailure { runCatching { socket?.close() } } }
    }

    // ---- connection ----

    private fun loop() {
        while (current()) {
            val pin = prefs.getString("pin", null)
            if (pin.isNullOrEmpty()) {
                post { listener.onPinNeeded(); listener.onStatus("Type the PIN shown in Phone App on your phone") }
                waitForPin()
                continue
            }
            post { listener.onStatus("Looking for your phone on the Wi-Fi…") }
            val host = findPhone()
            if (!current()) break  // stopped, or replaced by a newer thread, while searching
            if (host == null) {
                val msg = if (ownAddresses().isEmpty())
                    "These glasses are not on Wi-Fi. Connect them to your phone's hotspot (or the same Wi-Fi as the phone) in the glasses' settings."
                else "Phone not found: tap Start mirroring in Phone App, with both on the same Wi-Fi or the phone's hotspot"
                post { listener.onStatus(msg) }
                sleep(2000)
                continue
            }
            try {
                connect(host, pin)
            } catch (e: Exception) {
                Log.i(TAG, "link to $host: $e")
            }
            if (!current()) break  // stop() has told the listener already; a newer thread has its own connection
            post { listener.onConnected(false) }
            sleep(1000)
        }
    }

    private fun connect(host: String, pin: String) {
        val s = Socket()
        try {
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(host, Link.PORT), 3000)
            if (!current()) return
            socket = s
            talk(s, host, pin)
        } finally {
            // This connection's own socket and writer only.
            runCatching { s.close() }
            if (socket === s) { socket = null; writer = null }
        }
    }

    private fun talk(s: Socket, host: String, pin: String) {
        val reader = LinkReader(s.getInputStream())
        val w = LinkWriter(s.getOutputStream())
        w.send(Link.HELLO) { it.writeInt(Link.VERSION); it.writeUTF(pin) }
        val answer = reader.read()
        if (answer.type != Link.HELLO_OK) {
            Log.w(TAG, "phone refused the PIN")
            prefs.edit().remove("pin").apply()
            post { listener.onStatus("Wrong PIN: type the one shown in Phone App"); listener.onPinNeeded() }
            return
        }
        prefs.edit().putString("host", host).apply()
        writer = w
        post { listener.onConnected(true); listener.onStatus("Connected to your phone") }
        w.send(Link.REQUEST_KEYFRAME)
        while (current()) {
            val m = reader.read()
            when (m.type) {
                Link.VIDEO_FRAME -> listener.onFrame(m.videoFrame())
                Link.VIDEO_CONFIG -> m.body().let { d -> val w2 = d.readInt(); val h2 = d.readInt(); post { listener.onVideoSize(w2, h2) } }
                Link.MARKS -> m.body().let { d ->
                    val marks = List(d.readInt()) { MarksView.Mark(d.readInt(), d.readFloat(), d.readFloat(), d.readFloat(), d.readFloat()) }
                    post { listener.onMarks(marks) }
                }
                Link.ACTION -> m.body().readInt().let { a -> post { listener.onAction(a) } }
                Link.INFO -> m.body().let { d -> val t = d.readUTF(); val x = d.readUTF(); post { listener.onInfo(t, x) } }
                Link.VOICE -> m.body().let { d -> val on = d.readBoolean(); val heard = d.readUTF(); post { listener.onVoice(on, heard) } }
                Link.FIELD -> m.body().let { d ->
                    val editable = d.readBoolean(); val caret = d.readInt(); val text = d.readUTF()
                    post { listener.onField(editable, caret, text) }
                }
                AiLink.LABEL -> m.body().let { d -> val t = d.readUTF(); val sure = d.readFloat(); post { listener.onAiLabel(t, sure) } }
                AiLink.STATUS -> m.body().readUTF().let { t -> post { listener.onAiStatus(t) } }
                AiLink.RESULT -> m.body().let { d ->
                    val kind = d.readInt(); val id = d.readInt(); val ok = d.readBoolean(); val title = d.readUTF(); val text = d.readUTF()
                    post { listener.onAiResult(kind, id, ok, title, text) }
                }
                AiLink.SAID -> m.body().readUTF().let { word -> post { listener.onAiSaid(word) } }
                ViewLink.BLACKOUT_STATE -> m.body().let { d -> val on = d.readBoolean(); val note = d.readUTF(); post { listener.onBlackout(on, note) } }
                ViewLink.TRACKPAD -> m.body().let { d -> val what = d.readInt(); val dx = d.readFloat(); val dy = d.readFloat(); post { listener.onTrackpad(what, dx, dy) } }
                ViewLink.VIDEO_STILL -> post { listener.onVideoStill() }
                HubLink.FRAME -> HubLink.frame(m).let { (window, frame) -> listener.onHubFrame(window, frame) }
                ShopLink.LIST -> m.body().let { d ->
                    val id = d.readInt(); val item = d.readUTF(); val place = d.readUTF(); val page = d.readInt()
                    val rows = ShopLink.readRows(d)
                    post { listener.onShopList(id, item, place, page, rows) }
                }
                ShopLink.NAV -> m.body().let { d ->
                    val active = d.readBoolean(); val distance = d.readUTF(); val instruction = d.readUTF()
                    val png = ByteArray(d.available()).also { d.readFully(it) }
                    val arrow = if (png.isEmpty()) null else runCatching { android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size) }.getOrNull()
                    post { listener.onNav(active, distance, instruction, arrow) }
                }
                HubLink.STATE -> m.body().let { d -> val state = d.readUnsignedByte(); val note = d.readUTF(); post { listener.onHubState(state, note) } }
                HubLink.APPS -> m.body().let { d ->
                    val apps = List(d.readInt().coerceIn(0, HubLink.MAX_APPS)) { d.readUTF() to d.readUTF() }
                    post { listener.onHubApps(apps) }
                }
                HubLink.ICON -> m.body().let { d ->
                    val app = d.readUTF()
                    val png = ByteArray(d.available()).also { d.readFully(it) }
                    val icon = runCatching { android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size) }.getOrNull()
                    if (icon != null) post { listener.onHubIcon(app, icon) }
                }
                HubLink.OPENED -> m.body().let { d ->
                    val window = d.readInt(); val ok = d.readBoolean(); val w2 = d.readInt(); val h2 = d.readInt(); val note = d.readUTF()
                    post { listener.onHubOpened(window, ok, w2, h2, note) }
                }
                HubLink.CLOSED -> m.body().let { d -> val window = d.readInt(); val why = d.readUTF(); post { listener.onHubClosed(window, why) } }
            }
        }
    }

    // Saved address first; then the name the phone advertises; then the Wi-Fi gateway (the phone's hotspot).
    private fun findPhone(): String? {
        prefs.getString("host", null)?.let { if (reachable(it)) return it }
        discover()?.let { Log.i(TAG, "found by name: $it"); return it }
        gateway()?.let { if (reachable(it)) { Log.i(TAG, "found at the hotspot gateway: $it"); return it } }
        scan()?.let { Log.i(TAG, "found by scanning the network: $it"); return it }
        Log.i(TAG, "phone not found (glasses at ${ownAddresses()})")
        return null
    }

    // Last resort: knock on the link's port at every address of the glasses' own network (a /24), many at once.
    private fun scan(): String? {
        val own = ownAddresses().firstOrNull() ?: return null
        val prefix = own.substringBeforeLast('.')
        val pool = Executors.newFixedThreadPool(48)
        try {
            val result = java.util.concurrent.ExecutorCompletionService<String?>(pool)
            val candidates = (1..254).map { "$prefix.$it" }.filter { it != own }
            for (h in candidates) result.submit { if (running && reachable(h)) h else null }
            repeat(candidates.size) {
                val h = result.poll(5, TimeUnit.SECONDS)?.get() ?: return@repeat
                return h
            }
            return null
        } catch (e: Exception) {
            Log.w(TAG, "scan: $e")
            return null
        } finally {
            pool.shutdownNow()
        }
    }

    // The glasses' own IPv4 addresses on Wi-Fi (not the loopback).
    private fun ownAddresses(): List<String> = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<java.net.Inet4Address>().mapNotNull { it.hostAddress }
    }.getOrDefault(emptyList())

    private fun reachable(host: String) = runCatching {
        Socket().use { it.connect(InetSocketAddress(host, Link.PORT), 800) }
        true
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    private fun gateway(): String? {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val g = wifi.dhcpInfo?.gateway ?: return null
        if (g == 0) return null
        return "${g and 0xff}.${g shr 8 and 0xff}.${g shr 16 and 0xff}.${g shr 24 and 0xff}"
    }

    @Suppress("DEPRECATION")
    private fun discover(): String? {
        // Android throws from here when this thread is told to stop while the service is still starting up (the
        // app going to the background during the first search): no name search then, rather than an app that closes.
        val nsd = runCatching { context.getSystemService(Context.NSD_SERVICE) as NsdManager }.getOrNull() ?: return null
        val found = CountDownLatch(1)
        var host: String? = null
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                if (!info.serviceName.startsWith(Link.SERVICE_NAME)) return
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        host = resolved.host?.hostAddress
                        found.countDown()
                    }
                    override fun onResolveFailed(info: NsdServiceInfo, code: Int) = Unit
                })
            }
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) { Log.w(TAG, "name search failed: $code"); found.countDown() }
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        }
        runCatching { nsd.discoverServices(Link.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery) }.onFailure { return null }
        runCatching { found.await(3, TimeUnit.SECONDS) }
        runCatching { nsd.stopServiceDiscovery(discovery) }
        return host
    }

    private fun waitForPin() {
        while (current() && prefs.getString("pin", null).isNullOrEmpty()) sleep(300)
    }

    private fun sleep(ms: Long) = runCatching { Thread.sleep(ms) }

    private fun post(block: () -> Unit) = main.post(block)

    private companion object { const val TAG = "XrPhone" }
}
