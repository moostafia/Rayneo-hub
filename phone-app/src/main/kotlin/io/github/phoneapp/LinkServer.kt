package io.github.phoneapp

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import io.github.xrlink.protocol.AiLink
import io.github.xrlink.protocol.HubLink
import io.github.xrlink.protocol.Link
import io.github.xrlink.protocol.LinkReader
import io.github.xrlink.protocol.LinkWriter
import io.github.xrlink.protocol.ViewLink
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException

/**
 * Waits for the glasses on [Link.PORT] (and advertises itself on the local network so they find it). One viewer at
 * a time: a new connection replaces the old one. A viewer must send the right [pin] before it gets video or may
 * send input.
 */
class LinkServer(
    private val context: Context,
    private val pin: String,
    private val listener: Listener,
) {
    interface Listener {
        /** A paired viewer connected (true) or left (false); [address] is its IP. */
        fun onViewer(connected: Boolean, address: String)
        fun onViewerWantsKeyFrame()
        /** Video frames are queuing up (true: send less) or flowing freely (false: may send more). */
        fun onNetwork(slow: Boolean)
        /** Microphone audio from the glasses (network thread). */
        fun onAudio(pcm: ByteArray)
        /** An A Eye message from the glasses (network thread): one of AiLink's types. */
        fun onAi(message: io.github.xrlink.protocol.LinkMessage)
        /** The glasses folded the phone's screen up (true) or opened it (false): send pictures or don't. */
        fun onVideoPause(paused: Boolean)
        /** The glasses want a picture up to [maxSide] pixels along its long side (see [ViewLink.VIDEO_DETAIL]). */
        fun onVideoDetail(maxSide: Int)
        /** Pocket mode on or off now (see [ViewLink.BLACKOUT]). */
        fun onBlackout(on: Boolean)
        /** Pocket mode by itself when the phone is pocketed, or not (see [ViewLink.BLACKOUT_AUTO]). */
        fun onBlackoutAuto(on: Boolean)
        /** A Hub message from the glasses (network thread): one of [HubLink]'s. */
        fun onHub(message: io.github.xrlink.protocol.LinkMessage) {}
        /** The video backlog was thrown away: every Hub window's video must start again from a full picture. */
        fun onWindowsNeedKeyFrames() {}
        /** A price-list or Maps-arrow message from the glasses (network thread): one of [io.github.xrlink.protocol.ShopLink]'s. */
        fun onShop(message: io.github.xrlink.protocol.LinkMessage) {}
    }

    private var server: ServerSocket? = null
    @Volatile private var client: Socket? = null
    @Volatile private var writer: LinkWriter? = null
    private var nsd: NsdManager? = null
    private var registration: NsdManager.RegistrationListener? = null

    /** True while a paired viewer is connected (only then is video sent). */
    val hasViewer: Boolean get() = writer != null

    fun start() {
        val s = ServerSocket(Link.PORT).apply { reuseAddress = true }
        server = s
        Thread({ acceptLoop(s) }, "xrlink-accept").start()
        advertise()
    }

    fun stop() {
        runCatching { registration?.let { nsd?.unregisterService(it) } }
        registration = null
        runCatching { server?.close() }
        server = null
        dropClient()
    }

    // ---- phone -> glasses ----

    fun sendVideoSize(width: Int, height: Int) = sendSafely { it.send(Link.VIDEO_CONFIG) { d -> d.writeInt(width); d.writeInt(height) } }

    /**
     * Queues a video frame for the viewer. Frames go out on their own thread so the encoder never waits on Wi-Fi;
     * if the network falls behind, the backlog is thrown away and the stream restarts from a fresh key frame, so
     * the glasses always show the newest picture instead of an ever later one.
     */
    fun sendFrame(flags: Int, ptsUs: Long, data: ByteArray) {
        if (writer == null) return
        val isKey = flags and Link.FLAG_KEY != 0
        val isConfig = flags and Link.FLAG_CONFIG != 0
        if (waitingForKey && !isKey && !isConfig) {
            // Waiting for a full picture after dropping a backlog. Keep asking the encoder (one request can be
            // lost or ignored: that once froze the video for good, the phone waiting for a full picture and the
            // glasses getting nothing to ask for one with), and after a second just carry on: the glasses ask for
            // a full picture themselves when they need one.
            val now = System.currentTimeMillis()
            if (now - waitingSince < KEY_WAIT_MS) {
                if (now - lastKeyAsk >= 300) { lastKeyAsk = now; listener.onViewerWantsKeyFrame() }
                skippedFrames++
                return
            }
            Log.i(TAG, "no full picture after ${KEY_WAIT_MS} ms, sending on")
            waitingForKey = false
        }
        if (isKey) waitingForKey = false
        if (videoQueue.size >= SLOW_QUEUED_FRAMES) { lastSlow = System.currentTimeMillis(); listener.onNetwork(true) }
        else if (System.currentTimeMillis() - lastSlow > 2000) listener.onNetwork(false)
        if (videoQueue.size >= MAX_QUEUED_FRAMES) {
            dropBacklog()
            if (!isKey && !isConfig) {
                waitingForKey = true
                waitingSince = System.currentTimeMillis()
                lastKeyAsk = waitingSince
                listener.onViewerWantsKeyFrame()
                return
            }
        }
        videoQueue.offer(QueuedFrame(flags, ptsUs, data))
        framesQueued++
    }

    // The Wi-Fi fell behind: what waits is thrown away, and every stream starts again from a full picture.
    private fun dropBacklog() {
        videoQueue.removeIf { it.flags and Link.FLAG_CONFIG == 0 }
        droppedBacklogs++
        if (liveWindows.isNotEmpty()) {
            val now = System.currentTimeMillis()
            for (w in liveWindows) windowsWaiting[w] = now
            listener.onWindowsNeedKeyFrames()
        }
    }

    /**
     * Queues a frame of a Hub window's video ([HubLink.FRAME]). The windows share the phone picture's queue, so
     * one sender keeps them all in step with what the Wi-Fi can carry.
     */
    fun sendWindowFrame(window: Int, flags: Int, ptsUs: Long, data: ByteArray) {
        if (writer == null) return
        val isKey = flags and Link.FLAG_KEY != 0
        val isConfig = flags and Link.FLAG_CONFIG != 0
        liveWindows.add(window)
        val waitingSince = windowsWaiting[window]
        if (waitingSince != null) {
            // After a dropped backlog only a full picture (or a second's wait) starts this window's video again.
            if (isKey || System.currentTimeMillis() - waitingSince >= KEY_WAIT_MS) windowsWaiting.remove(window)
            else if (!isConfig) { skippedFrames++; return }
        }
        if (videoQueue.size >= SLOW_QUEUED_FRAMES) { lastSlow = System.currentTimeMillis(); listener.onNetwork(true) }
        else if (System.currentTimeMillis() - lastSlow > 2000) listener.onNetwork(false)
        if (videoQueue.size >= MAX_QUEUED_FRAMES) {
            dropBacklog()
            // The phone's own picture restarts from a full one as well.
            waitingForKey = true
            this.waitingSince = System.currentTimeMillis()
            lastKeyAsk = this.waitingSince
            listener.onViewerWantsKeyFrame()
            if (!isKey && !isConfig) return
            windowsWaiting.remove(window)
        }
        videoQueue.offer(QueuedFrame(flags, ptsUs, data, window))
        framesQueued++
    }

    /** A Hub window closed: nothing more is expected of it. */
    fun windowClosed(window: Int) { liveWindows.remove(window); windowsWaiting.remove(window) }

    private val liveWindows = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
    private val windowsWaiting = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    /** A Hub message for the glasses: [type] is one of [HubLink]'s, [body] writes what goes with it. */
    fun sendHub(type: Int, body: (java.io.DataOutputStream) -> Unit) = sendSafely { it.send(type, body) }

    @Volatile private var lastSlow = 0L
    @Volatile private var waitingSince = 0L
    @Volatile private var lastKeyAsk = 0L
    @Volatile private var skippedFrames = 0
    @Volatile private var framesQueued = 0
    @Volatile private var framesSent = 0
    @Volatile private var bytesSent = 0L

    private class QueuedFrame(val flags: Int, val ptsUs: Long, val data: ByteArray, val window: Int = 0)  // window 0: the phone's own picture
    private val videoQueue = java.util.concurrent.LinkedBlockingDeque<QueuedFrame>()
    @Volatile private var waitingForKey = false
    /** The encoder is running and the glasses have the screen open: quiet then means a still screen, not a fault. */
    @Volatile var videoLive = false
    @Volatile private var droppedBacklogs = 0
    private var videoThread: Thread? = null

    private fun startVideoSender(w: LinkWriter) {
        videoQueue.clear()
        waitingForKey = false
        videoThread = Thread({
            var lastStats = System.currentTimeMillis()
            var lastFrame = System.currentTimeMillis()
            var lastStill = 0L
            try {
                while (writer === w) {
                    val f = videoQueue.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS)
                    val now = System.currentTimeMillis()
                    // A still screen: Android's encoder repeats the last picture a few times, then sends nothing
                    // more. Once a second, the glasses are told the quiet is the screen standing still.
                    if (f == null && videoLive && now - lastFrame >= 800 && now - lastStill >= 1000) {
                        lastStill = now
                        w.send(ViewLink.VIDEO_STILL)
                    }
                    if (f != null && f.window == 0) lastFrame = now
                    if (now - lastStats >= 3000) {
                        // For the log: frames from the encoder, frames sent, bandwidth, times the backlog was dropped.
                        // Nothing at all (the glasses have the screen folded up) is not worth a line every 3 s.
                        if (framesQueued != 0 || framesSent != 0 || droppedBacklogs != 0 || skippedFrames != 0)
                            Log.i(TAG, "video (3 s): encoded $framesQueued, sent $framesSent, " +
                                "${bytesSent * 8 / 3000} kbit/s, backlog drops $droppedBacklogs, skipped $skippedFrames")
                        framesQueued = 0; framesSent = 0; bytesSent = 0; droppedBacklogs = 0; skippedFrames = 0; lastStats = now
                    }
                    if (f == null) continue
                    if (f.window == 0) w.sendVideo(f.flags, f.ptsUs, f.data) else w.sendWindowVideo(f.window, f.flags, f.ptsUs, f.data)
                    framesSent++
                    bytesSent += f.data.size
                }
            } catch (e: InterruptedException) {
            } catch (e: Exception) {
                Log.i(TAG, "viewer gone (video): $e"); dropClient(w)
            }
            Log.i(TAG, "video sender stopped")
        }, "xrlink-video").also { it.start() }
        Log.i(TAG, "video sender started")
    }

    fun sendField(editable: Boolean, caret: Int, text: String) = sendSafely {
        it.send(Link.FIELD) { d -> d.writeBoolean(editable); d.writeInt(caret); d.writeUTF(text.take(4000)) }
    }

    fun sendMarks(marks: List<InputService.Mark>) = sendSafely {
        it.send(Link.MARKS) { d ->
            d.writeInt(marks.size)
            for (m in marks) { d.writeInt(m.number); d.writeFloat(m.left); d.writeFloat(m.top); d.writeFloat(m.right); d.writeFloat(m.bottom) }
        }
    }

    fun sendAction(action: Int) = sendSafely { it.send(Link.ACTION) { d -> d.writeInt(action) } }

    fun sendVoice(numberMode: Boolean, heard: String) = sendSafely {
        it.send(Link.VOICE) { d -> d.writeBoolean(numberMode); d.writeUTF(heard.take(200)) }
    }

    private inline fun sendSafely(block: (LinkWriter) -> Unit) {
        val w = writer ?: return
        // A failed write only ends the connection it belongs to (not a newer one that replaced it meanwhile).
        try { block(w) } catch (e: Exception) { Log.i(TAG, "viewer gone: $e"); dropClient(w) }
    }

    // ---- connections ----

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val socket = try { s.accept() } catch (e: SocketException) { break }
            socket.tcpNoDelay = true
            // A small send buffer: when Wi-Fi slows, the backlog shows up in our queue (where it can be dropped)
            // instead of piling up unseen inside the network stack.
            runCatching { socket.sendBufferSize = 96 * 1024 }
            Thread({ serve(socket) }, "xrlink-client").start()
        }
    }

    private fun serve(socket: Socket) {
        val address = socket.inetAddress?.hostAddress ?: "?"
        val reader = LinkReader(socket.getInputStream())
        val out = LinkWriter(socket.getOutputStream())
        try {
            // Pairing: the first message must be HELLO with this phone's PIN.
            val hello = reader.read()
            val body = hello.body()
            val ok = hello.type == Link.HELLO && body.readInt() == Link.VERSION && body.readUTF() == pin
            if (!ok) {
                Log.w(TAG, "rejected $address (wrong PIN or version)")
                out.send(Link.HELLO_REJECT) { it.writeUTF("Wrong PIN") }
                socket.close()
                return
            }
            out.send(Link.HELLO_OK)
            // Replace any previous viewer.
            synchronized(this) {
                dropClient()
                client = socket
                writer = out
                startVideoSender(out)
            }
            Log.i(TAG, "viewer $address connected")
            listener.onViewer(true, address)
            if (InputService.instance == null) warnInputOff()
            while (true) handle(reader.read())
        } catch (e: Exception) {
            Log.i(TAG, "viewer $address left: $e")
        } finally {
            if (client === socket) { dropClient(); listener.onViewer(false, address) } else runCatching { socket.close() }
        }
    }

    private fun handle(m: io.github.xrlink.protocol.LinkMessage) {
        val input = InputService.instance
        val d = m.body()
        when (m.type) {
            Link.TAP -> input?.tap(d.readFloat(), d.readFloat())
            Link.DRAG_START -> input?.dragStart(d.readFloat(), d.readFloat())
            Link.DRAG_MOVE -> input?.dragMove(d.readFloat(), d.readFloat())
            Link.DRAG_END -> input?.dragEnd(d.readFloat(), d.readFloat())
            Link.TEXT -> input?.typeText(d.readUTF())
            Link.KEY -> input?.key(d.readInt())
            Link.GLOBAL -> input?.global(d.readInt())
            Link.REQUEST_KEYFRAME -> listener.onViewerWantsKeyFrame()
            Link.AUDIO -> listener.onAudio(m.payload)
            AiLink.MODE, AiLink.PREVIEW, AiLink.SNAPSHOT, AiLink.ASK, AiLink.RANDOM, AiLink.STOP -> listener.onAi(m)
            ViewLink.VIDEO_PAUSE -> listener.onVideoPause(d.readBoolean())
            ViewLink.VIDEO_DETAIL -> listener.onVideoDetail(d.readInt().coerceIn(ViewLink.DETAIL_SIDES.first(), ViewLink.DETAIL_SIDES.last()))
            ViewLink.BLACKOUT -> listener.onBlackout(d.readBoolean())
            ViewLink.BLACKOUT_AUTO -> listener.onBlackoutAuto(d.readBoolean())
            in HubLink.HELLO..HubLink.KEYFRAME -> listener.onHub(m)
            io.github.xrlink.protocol.ShopLink.MORE, io.github.xrlink.protocol.ShopLink.NAV_WATCH -> listener.onShop(m)
        }
        if (input == null && m.type in INPUT_TYPES) {
            Log.w(TAG, "input ignored: switch on Phone App input in Accessibility settings")
            warnInputOff()
        }
    }

    /** Phone App's accessibility switch is off: taps from the glasses can't reach the phone. Say so on the glasses. */
    private var lastInputWarning = 0L
    fun warnInputOff() {
        val now = System.currentTimeMillis()
        if (now - lastInputWarning < 5000) return
        lastInputWarning = now
        sendSafely {
            it.send(Link.INFO) { d ->
                d.writeUTF("Taps can't reach your phone")
                d.writeUTF("On the phone: Settings > Accessibility > Installed apps > Phone App input > turn it On.")
            }
        }
    }

    /** An A Eye message for the glasses: [type] is one of AiLink's, [body] writes what goes with it. */
    fun sendAi(type: Int, body: (java.io.DataOutputStream) -> Unit) = sendSafely { it.send(type, body) }

    /** The dark screen as a trackpad (see [ViewLink.TRACKPAD]). */
    fun sendTrackpad(what: Int, dx: Float, dy: Float) = sendSafely { it.send(ViewLink.TRACKPAD) { d -> d.writeInt(what); d.writeFloat(dx); d.writeFloat(dy) } }

    /** Pocket mode is on or off; [note] says why it can't be ("" when it can). */
    fun sendBlackout(on: Boolean, note: String) = sendSafely { it.send(ViewLink.BLACKOUT_STATE) { d -> d.writeBoolean(on); d.writeUTF(note) } }

    /** A notice shown big on the glasses for a few seconds. */
    fun sendInfo(title: String, text: String) = sendSafely {
        it.send(Link.INFO) { d -> d.writeUTF(title); d.writeUTF(text) }
    }

    /** Ends the connection that [w] writes to, if it is still the current one. */
    private fun dropClient(w: LinkWriter) = synchronized(this) { if (writer === w) dropClient() }

    @Synchronized
    private fun dropClient() {
        val c = client
        client = null
        writer = null
        videoThread?.interrupt()
        videoThread = null
        videoQueue.clear()
        liveWindows.clear()
        windowsWaiting.clear()
        runCatching { c?.close() }
    }

    // Lets the glasses find this phone by name instead of IP address.
    private fun advertise() {
        val manager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
        val info = NsdServiceInfo().apply {
            serviceName = Link.SERVICE_NAME
            serviceType = Link.SERVICE_TYPE
            port = Link.PORT
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) { Log.i(TAG, "advertised as ${info.serviceName}") }
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) { Log.w(TAG, "advertise failed $code") }
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) = Unit
        }
        runCatching { manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }
        nsd = manager
        registration = l
    }

    private companion object {
        const val TAG = "XrLink"
        /** Frames waiting to go out: this many (about 100 ms) means the Wi-Fi is slower than the video (lower the quality)... */
        const val SLOW_QUEUED_FRAMES = 6
        /** ...and this many (about half a second) means it fell behind: drop them and restart from a full picture. */
        const val MAX_QUEUED_FRAMES = 30
        /** How long to hold back frames while waiting for that full picture. */
        const val KEY_WAIT_MS = 1000L
        val INPUT_TYPES = setOf(Link.TAP, Link.DRAG_START, Link.DRAG_MOVE, Link.DRAG_END, Link.TEXT, Link.KEY, Link.GLOBAL)
    }
}
