package io.github.xrlink.glasses

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.xrlink.protocol.Link
import io.github.xrlink.protocol.LinkReader
import io.github.xrlink.protocol.LinkWriter
import io.github.xrlink.protocol.VideoFrame
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The glasses' side of XR Link: finds the phone (last address that worked, then the local network's name service,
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
        fun onVideoSize(width: Int, height: Int)
        fun onFrame(frame: VideoFrame)
        fun onField(editable: Boolean, caret: Int, text: String)
        /** Voice tapping: numbered targets to draw (empty: hide). */
        fun onMarks(marks: List<MarksView.Mark>)
        /** Voice tapping: number mode on/off and what the phone heard. */
        fun onVoice(numberMode: Boolean, heard: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private val prefs = context.getSharedPreferences("xrphone", Context.MODE_PRIVATE)
    private val sender = Executors.newSingleThreadExecutor()
    @Volatile private var running = false
    @Volatile private var socket: Socket? = null
    @Volatile private var writer: LinkWriter? = null
    private var thread: Thread? = null

    val connected: Boolean get() = writer != null

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "xrphone-link").also { it.start() }
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        thread?.interrupt()
        thread = null
    }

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

    private fun send(block: (LinkWriter) -> Unit) {
        val w = writer ?: return
        sender.execute { runCatching { block(w) }.onFailure { runCatching { socket?.close() } } }
    }

    // ---- connection ----

    private fun loop() {
        while (running) {
            val pin = prefs.getString("pin", null)
            if (pin.isNullOrEmpty()) {
                post { listener.onPinNeeded(); listener.onStatus("Type the PIN shown in XR Link on your phone") }
                waitForPin()
                continue
            }
            post { listener.onStatus("Looking for your phone…") }
            val host = findPhone()
            if (host == null) {
                post { listener.onStatus("Phone not found: start mirroring in XR Link, same Wi-Fi or its hotspot") }
                sleep(2000)
                continue
            }
            try {
                connect(host, pin)
            } catch (e: Exception) {
                Log.i(TAG, "link to $host: $e")
            } finally {
                writer = null
                runCatching { socket?.close() }
                socket = null
                post { listener.onConnected(false) }
            }
            if (running) sleep(1000)
        }
    }

    private fun connect(host: String, pin: String) {
        val s = Socket()
        s.tcpNoDelay = true
        s.connect(InetSocketAddress(host, Link.PORT), 3000)
        socket = s
        val reader = LinkReader(s.getInputStream())
        val w = LinkWriter(s.getOutputStream())
        w.send(Link.HELLO) { it.writeInt(Link.VERSION); it.writeUTF(pin) }
        val answer = reader.read()
        if (answer.type != Link.HELLO_OK) {
            Log.w(TAG, "phone refused the PIN")
            prefs.edit().remove("pin").apply()
            post { listener.onStatus("Wrong PIN: type the one shown in XR Link"); listener.onPinNeeded() }
            return
        }
        prefs.edit().putString("host", host).apply()
        writer = w
        post { listener.onConnected(true); listener.onStatus("Connected to your phone") }
        w.send(Link.REQUEST_KEYFRAME)
        while (running) {
            val m = reader.read()
            when (m.type) {
                Link.VIDEO_FRAME -> listener.onFrame(m.videoFrame())
                Link.VIDEO_CONFIG -> m.body().let { d -> val w2 = d.readInt(); val h2 = d.readInt(); post { listener.onVideoSize(w2, h2) } }
                Link.MARKS -> m.body().let { d ->
                    val marks = List(d.readInt()) { MarksView.Mark(d.readInt(), d.readFloat(), d.readFloat(), d.readFloat(), d.readFloat()) }
                    post { listener.onMarks(marks) }
                }
                Link.VOICE -> m.body().let { d -> val on = d.readBoolean(); val heard = d.readUTF(); post { listener.onVoice(on, heard) } }
                Link.FIELD -> m.body().let { d ->
                    val editable = d.readBoolean(); val caret = d.readInt(); val text = d.readUTF()
                    post { listener.onField(editable, caret, text) }
                }
            }
        }
    }

    // Saved address first; then the name the phone advertises; then the Wi-Fi gateway (the phone's hotspot).
    private fun findPhone(): String? {
        prefs.getString("host", null)?.let { if (reachable(it)) return it }
        discover()?.let { return it }
        gateway()?.let { if (reachable(it)) return it }
        return null
    }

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
        val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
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
            override fun onStartDiscoveryFailed(type: String, code: Int) { found.countDown() }
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        }
        runCatching { nsd.discoverServices(Link.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery) }.onFailure { return null }
        runCatching { found.await(3, TimeUnit.SECONDS) }
        runCatching { nsd.stopServiceDiscovery(discovery) }
        return host
    }

    private fun waitForPin() {
        while (running && prefs.getString("pin", null).isNullOrEmpty()) sleep(300)
    }

    private fun sleep(ms: Long) = runCatching { Thread.sleep(ms) }

    private fun post(block: () -> Unit) = main.post(block)

    private companion object { const val TAG = "XrPhone" }
}
