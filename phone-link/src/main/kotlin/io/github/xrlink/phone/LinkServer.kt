package io.github.xrlink.phone

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import io.github.xrlink.protocol.Link
import io.github.xrlink.protocol.LinkReader
import io.github.xrlink.protocol.LinkWriter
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
        /** Microphone audio from the glasses (network thread). */
        fun onAudio(pcm: ByteArray)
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

    fun sendFrame(flags: Int, ptsUs: Long, data: ByteArray) = sendSafely { it.sendVideo(flags, ptsUs, data) }

    fun sendField(editable: Boolean, caret: Int, text: String) = sendSafely {
        it.send(Link.FIELD) { d -> d.writeBoolean(editable); d.writeInt(caret); d.writeUTF(text.take(4000)) }
    }

    fun sendMarks(marks: List<InputService.Mark>) = sendSafely {
        it.send(Link.MARKS) { d ->
            d.writeInt(marks.size)
            for (m in marks) { d.writeInt(m.number); d.writeFloat(m.left); d.writeFloat(m.top); d.writeFloat(m.right); d.writeFloat(m.bottom) }
        }
    }

    fun sendVoice(numberMode: Boolean, heard: String) = sendSafely {
        it.send(Link.VOICE) { d -> d.writeBoolean(numberMode); d.writeUTF(heard.take(200)) }
    }

    private inline fun sendSafely(block: (LinkWriter) -> Unit) {
        val w = writer ?: return
        try { block(w) } catch (e: Exception) { Log.i(TAG, "viewer gone: $e"); dropClient() }
    }

    // ---- connections ----

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val socket = try { s.accept() } catch (e: SocketException) { break }
            socket.tcpNoDelay = true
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
            dropClient()
            client = socket
            writer = out
            listener.onViewer(true, address)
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
        }
        if (input == null && m.type in INPUT_TYPES) Log.w(TAG, "input ignored: switch on XR Link input in Accessibility settings")
    }

    private fun dropClient() {
        val c = client
        client = null
        writer = null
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
        val INPUT_TYPES = setOf(Link.TAP, Link.DRAG_START, Link.DRAG_MOVE, Link.DRAG_END, Link.TEXT, Link.KEY, Link.GLOBAL)
    }
}
