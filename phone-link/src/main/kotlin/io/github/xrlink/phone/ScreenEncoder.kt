package io.github.xrlink.phone

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Bundle
import android.os.Handler
import android.util.Log
import android.view.Surface
import io.github.xrlink.protocol.Link
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The phone's screen as an H.264 stream: a virtual display mirrors the screen into a hardware encoder, and every
 * encoded frame goes to [sink]. Low-latency settings: no B-frames, a key frame every 2 s, and a repeated frame
 * when the screen is still, so a newly connected viewer gets a picture quickly.
 */
class ScreenEncoder(
    private val projection: MediaProjection,
    private val sink: Sink,
) {
    interface Sink {
        fun onVideoSize(width: Int, height: Int)
        fun onFrame(flags: Int, ptsUs: Long, data: ByteArray)
    }

    private var display: VirtualDisplay? = null
    private var codec: MediaCodec? = null
    private var drain: Thread? = null
    @Volatile private var running = false
    @Volatile private var configFrame: ByteArray? = null  // SPS/PPS, resent to each new viewer

    var width = 0
        private set
    var height = 0
        private set

    /**
     * Starts (or restarts, after rotation) at the screen's aspect ratio, [screenWidth] x [screenHeight], scaled so
     * its long side is at most [maxSide] pixels.
     */
    fun start(screenWidth: Int, screenHeight: Int, densityDpi: Int, maxSide: Int, handler: Handler) {
        stopCodec()
        val scale = minOf(1f, maxSide.toFloat() / max(screenWidth, screenHeight))
        width = even16(screenWidth * scale)
        height = even16(screenHeight * scale)

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE)
            setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, 2f)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)  // still screen: a frame every 100 ms
            setInteger(MediaFormat.KEY_PRIORITY, 0)       // real time
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)   // B-frames add delay
            setInteger(MediaFormat.KEY_LATENCY, 1)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val input: Surface = c.createInputSurface()
        c.start()
        codec = c

        // One virtual display per projection (Android 14+): reuse it after a rotation, with the new size and surface.
        val d = display
        if (d == null) {
            display = projection.createVirtualDisplay("XR Link", width, height, densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, input, null, handler)
        } else {
            d.resize(width, height, densityDpi)
            d.surface = input
        }
        sink.onVideoSize(width, height)

        running = true
        drain = Thread({ drainLoop(c) }, "xrlink-encoder").also { it.start() }
        Log.i(TAG, "encoding ${width}x$height from ${screenWidth}x$screenHeight")
    }

    /** A viewer just connected: send what it needs to start decoding right away. */
    fun onViewerJoined() {
        sink.onVideoSize(width, height)
        configFrame?.let { sink.onFrame(Link.FLAG_CONFIG, 0, it) }
        requestKeyFrame()
    }

    fun requestKeyFrame() {
        runCatching { codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    fun stop() {
        stopCodec()
        display?.release()
        display = null
    }

    private fun stopCodec() {
        running = false
        val c = codec
        codec = null
        drain?.join(500)
        drain = null
        display?.surface = null
        if (c != null) runCatching { c.stop() }.also { runCatching { c.release() } }
        configFrame = null
    }

    private fun drainLoop(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var buffer = ByteArray(256 * 1024)
        while (running) {
            val index = try { c.dequeueOutputBuffer(info, 20_000) } catch (e: IllegalStateException) { break }
            if (index < 0) continue
            val out = c.getOutputBuffer(index)
            if (out != null && info.size > 0) {
                if (buffer.size < info.size) buffer = ByteArray(info.size * 2)
                out.position(info.offset)
                out.get(buffer, 0, info.size)
                val data = buffer.copyOf(info.size)
                val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                val isKey = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                if (isConfig) configFrame = data
                val flags = (if (isKey) Link.FLAG_KEY else 0) or (if (isConfig) Link.FLAG_CONFIG else 0)
                sink.onFrame(flags, info.presentationTimeUs, data)
            }
            runCatching { c.releaseOutputBuffer(index, false) }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
    }

    // Encoders want sizes that are multiples of 16.
    private fun even16(v: Float) = max(16, (v / 16f).roundToInt() * 16)

    private companion object {
        const val TAG = "XrLink"
        const val BIT_RATE = 8_000_000
        const val FRAME_RATE = 60
    }
}
