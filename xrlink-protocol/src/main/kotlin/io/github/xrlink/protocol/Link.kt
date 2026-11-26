package io.github.xrlink.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * XR Link: the phone streams its screen to the glasses, the glasses send taps, scrolls and typing back.
 *
 * One TCP connection. Every message is `[type: 1 byte][length: 4 bytes][payload]`; payloads are written with
 * [DataOutputStream] (big-endian numbers, `writeUTF` strings). The glasses connect, send [HELLO] with the pairing
 * PIN shown on the phone, and the phone answers [HELLO_OK] (then video follows) or [HELLO_REJECT].
 */
object Link {
    const val VERSION = 1
    const val PORT = 47820
    /** Network service type the phone advertises (Android NSD / mDNS). */
    const val SERVICE_TYPE = "_xrlink._tcp."
    const val SERVICE_NAME = "XR Link"
    const val MAX_PAYLOAD = 8 * 1024 * 1024

    // ---- phone -> glasses ----
    /** Video size: int width, int height (pixels of the encoded picture). */
    const val VIDEO_CONFIG = 1
    /** One H.264 access unit: byte flags ([FLAG_KEY], [FLAG_CONFIG]), long presentation time (us), the bytes. */
    const val VIDEO_FRAME = 2
    /** The phone's focused text box: boolean editable, int caret, UTF text (passwords arrive as dots). */
    const val FIELD = 3
    const val HELLO_OK = 4
    /** Wrong PIN or version: UTF reason. */
    const val HELLO_REJECT = 5
    /**
     * Numbered tap targets for voice tapping: int count, then per target int number and floats left, top, right,
     * bottom (0..1 of the phone screen). Count 0 hides the numbers.
     */
    const val MARKS = 6
    /** Voice status: boolean number mode on, UTF what was heard (may be empty). */
    const val VOICE = 7
    /** Phone -> glasses: a notice to show the wearer, e.g. a setting the phone still needs (UTF title, UTF text). */
    const val INFO = 8
    /** Phone -> glasses: a spoken action that needs the cursor (int: [ACTION_LONG_PRESS]). */
    const val ACTION = 9
    const val ACTION_LONG_PRESS = 3

    // ---- glasses -> phone ----
    /** int version, UTF pin. */
    const val HELLO = 10
    /** float u, float v: 0..1 across / down the phone screen. */
    const val TAP = 11
    const val DRAG_START = 12
    const val DRAG_MOVE = 13
    const val DRAG_END = 14
    /** UTF text to insert at the caret of the focused text box. */
    const val TEXT = 15
    /** int key: [KEY_BACKSPACE] or [KEY_ENTER]. */
    const val KEY = 16
    /** int action: [GLOBAL_BACK], [GLOBAL_HOME], [GLOBAL_RECENTS]. */
    const val GLOBAL = 17
    /** The glasses need a full picture (they just connected or their surface changed). */
    const val REQUEST_KEYFRAME = 18
    /** Microphone audio from the glasses: raw 16-bit little-endian mono PCM at [AUDIO_RATE] Hz. */
    const val AUDIO = 19

    const val AUDIO_RATE = 16_000

    const val FLAG_KEY = 1
    const val FLAG_CONFIG = 2

    const val KEY_BACKSPACE = 1
    const val KEY_ENTER = 2

    const val GLOBAL_BACK = 1
    const val GLOBAL_HOME = 2
    const val GLOBAL_RECENTS = 3
}

/** A received message: [type] and its raw [payload]; read it with [body]. */
class LinkMessage(val type: Int, val payload: ByteArray) {
    fun body() = DataInputStream(ByteArrayInputStream(payload))

    /** For [Link.VIDEO_FRAME]: flags, presentation time and the frame's bytes. */
    fun videoFrame(): VideoFrame {
        val d = body()
        val flags = d.readUnsignedByte()
        val pts = d.readLong()
        val bytes = ByteArray(payload.size - 9)
        d.readFully(bytes)
        return VideoFrame(flags, pts, bytes)
    }
}

class VideoFrame(val flags: Int, val ptsUs: Long, val data: ByteArray) {
    val isKey get() = flags and Link.FLAG_KEY != 0
    val isConfig get() = flags and Link.FLAG_CONFIG != 0
}

/** Writes messages; safe to call from several threads (each message is written whole). */
class LinkWriter(stream: OutputStream) {
    private val out = DataOutputStream(stream.buffered(64 * 1024))

    fun send(type: Int, body: (DataOutputStream) -> Unit = {}) {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use(body)
        sendRaw(type, bytes.toByteArray())
    }

    fun sendVideo(flags: Int, ptsUs: Long, data: ByteArray, offset: Int = 0, length: Int = data.size) {
        synchronized(this) {
            out.writeByte(Link.VIDEO_FRAME)
            out.writeInt(9 + length)
            out.writeByte(flags)
            out.writeLong(ptsUs)
            out.write(data, offset, length)
            out.flush()
        }
    }

    /** A Hub window's video frame ([HubLink.FRAME]). */
    fun sendWindowVideo(window: Int, flags: Int, ptsUs: Long, data: ByteArray) {
        synchronized(this) {
            out.writeByte(HubLink.FRAME)
            out.writeInt(13 + data.size)
            out.writeInt(window)
            out.writeByte(flags)
            out.writeLong(ptsUs)
            out.write(data)
            out.flush()
        }
    }

    fun sendRaw(type: Int, payload: ByteArray) {
        synchronized(this) {
            out.writeByte(type)
            out.writeInt(payload.size)
            out.write(payload)
            out.flush()
        }
    }

    // Shorthands for the glasses' input messages.
    fun point(type: Int, u: Float, v: Float) = send(type) { it.writeFloat(u); it.writeFloat(v) }
    fun text(text: String) = send(Link.TEXT) { it.writeUTF(text) }
    fun key(key: Int) = send(Link.KEY) { it.writeInt(key) }
    fun global(action: Int) = send(Link.GLOBAL) { it.writeInt(action) }
}

/** Reads messages, one at a time, on one thread. */
class LinkReader(stream: InputStream) {
    private val input = DataInputStream(stream.buffered(64 * 1024))

    /** The next message; throws [EOFException] when the other side closed the connection. */
    fun read(): LinkMessage {
        val type = input.read()
        if (type < 0) throw EOFException("connection closed")
        val length = input.readInt()
        if (length < 0 || length > Link.MAX_PAYLOAD) throw IllegalStateException("bad message length $length")
        val payload = ByteArray(length)
        input.readFully(payload)
        return LinkMessage(type, payload)
    }
}
