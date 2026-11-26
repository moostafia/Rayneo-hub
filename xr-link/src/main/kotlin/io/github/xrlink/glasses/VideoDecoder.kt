package io.github.xrlink.glasses

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import io.github.xrlink.protocol.VideoFrame
import java.util.ArrayDeque

/**
 * Decodes the phone's H.264 stream straight into a [Surface] (the panel's GPU surface) with the glasses' hardware
 * decoder: no copies, each frame shown as soon as it is decoded. Feed it from the network thread; the surface and
 * size may change at any time (a new tracking session, the phone rotated), after which it waits for the next full
 * picture and asks for one with [onNeedKeyFrame].
 */
class VideoDecoder(private val onNeedKeyFrame: () -> Unit) {
    private val thread = HandlerThread("xrphone-decoder").also { it.start() }
    private val handler = Handler(thread.looper)
    private val lock = Any()

    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private var config: ByteArray? = null      // SPS/PPS from the phone
    private val freeInputs = ArrayDeque<Int>()
    private var lastKeyRequest = 0L

    @Volatile var framesShown = 0L
        private set

    fun setSurface(s: Surface?) = synchronized(lock) {
        if (s === surface) return
        surface = s
        releaseCodec()
        if (s != null) needKeyFrame()
    }

    fun setSize(w: Int, h: Int) = synchronized(lock) {
        if (w == width && h == height) return
        width = w
        height = h
        releaseCodec()
        needKeyFrame()
    }

    fun feed(frame: VideoFrame) = synchronized(lock) {
        if (frame.isConfig) {
            if (config?.contentEquals(frame.data) != true) { config = frame.data; releaseCodec() }
            return
        }
        var c = codec
        if (c == null) {
            // Start only on a full picture, with everything needed to decode it.
            if (surface == null || config == null || width == 0) return
            if (!frame.isKey) { needKeyFrame(); return }
            c = startCodec() ?: return
        }
        val index = freeInputs.pollFirst() ?: return  // decoder busy: drop this frame (the next ones catch up)
        try {
            val buffer = c.getInputBuffer(index) ?: return
            buffer.clear()
            if (buffer.capacity() < frame.data.size) { freeInputs.addFirst(index); needKeyFrame(); return }
            buffer.put(frame.data)
            c.queueInputBuffer(index, 0, frame.data.size, frame.ptsUs, if (frame.isKey) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        } catch (e: Exception) {
            Log.w(TAG, "decoder input: $e")
            releaseCodec()
            needKeyFrame()
        }
    }

    fun release() = synchronized(lock) {
        releaseCodec()
        surface = null
    }

    fun quit() { release(); thread.quitSafely() }

    private fun startCodec(): MediaCodec? {
        val s = surface ?: return null
        val cfg = config ?: return null
        return try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                setInteger("vendor.qti-ext-dec-low-latency.enable", 1)  // Qualcomm's own switch; ignored elsewhere
                setInteger(MediaFormat.KEY_PRIORITY, 0)
            }
            val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            freeInputs.clear()
            var configSent = false
            c.setCallback(object : MediaCodec.Callback() {
                override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
                    synchronized(lock) {
                        if (codec !== this@VideoDecoder.codec) return
                        // The stream's SPS/PPS go in first.
                        if (!configSent) {
                            configSent = true
                            runCatching {
                                codec.getInputBuffer(index)!!.apply { clear(); put(cfg) }
                                codec.queueInputBuffer(index, 0, cfg.size, 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
                            }
                            return
                        }
                        freeInputs.addLast(index)
                    }
                }
                override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                    runCatching { codec.releaseOutputBuffer(index, true) }  // show it now
                    framesShown++
                }
                override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                    Log.w(TAG, "decoder error: $e")
                    synchronized(lock) { if (codec === this@VideoDecoder.codec) { releaseCodec(); needKeyFrame() } }
                }
                override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) = Unit
            }, handler)
            codec = c
            c.configure(format, s, null, 0)
            c.start()
            Log.i(TAG, "decoding ${width}x$height")
            c
        } catch (e: Exception) {
            Log.e(TAG, "cannot start decoder: $e")
            codec = null
            null
        }
    }

    private fun releaseCodec() {
        val c = codec ?: return
        codec = null
        freeInputs.clear()
        runCatching { c.stop() }
        runCatching { c.release() }
    }

    // At most twice a second, so a burst of missing pictures does not flood the phone.
    private fun needKeyFrame() {
        val now = System.currentTimeMillis()
        if (now - lastKeyRequest < 500) return
        lastKeyRequest = now
        onNeedKeyFrame()
    }

    private companion object { const val TAG = "XrPhone" }
}
