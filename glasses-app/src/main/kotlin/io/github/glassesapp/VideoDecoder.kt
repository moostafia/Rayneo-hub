package io.github.glassesapp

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

    @Volatile private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private var config: ByteArray? = null      // SPS/PPS from the phone
    private val freeInputs = ArrayDeque<Int>()
    private var lastKeyRequest = 0L
    private var skipToKey = false
    private val pending = ArrayDeque<VideoFrame>()  // frames waiting for a free decoder input
    private var framesIn = 0
    private var dropped = 0
    private var shownAtLastStats = 0L

    @Volatile var framesShown = 0L
        private set
    /** Every video frame that arrived from the phone (for the "no picture" note). */
    @Volatile var framesReceived = 0L
        private set
    /** True once the decoder is running (it starts on the first full picture). */
    val running get() = codec != null
    /** False until the glasses' display has given the decoder somewhere to draw. */
    val hasSurface get() = surface != null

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
        framesReceived++  // every frame that arrives, decodable yet or not (for the "no picture" note)
        if (frame.isConfig) {
            if (config?.contentEquals(frame.data) != true) { config = frame.data; releaseCodec() }
            return
        }
        var c = codec
        if (c == null) {
            // Start only on a full picture, with everything needed to decode it.
            if (surface == null || width == 0) return
            if (config == null) { needKeyFrame(); return }  // the phone re-sends its setup with the next full picture
            if (!frame.isKey) { needKeyFrame(); return }
            c = startCodec() ?: return
        }
        framesIn++
        // After frames were thrown away the next ones would decode smeared: skip to the next full picture.
        if (skipToKey) {
            // Keep asking (at most twice a second) until the full picture comes: one request can be lost.
            if (!frame.isKey) { needKeyFrame(); return }
            skipToKey = false
        }
        if (frame.isKey) pending.clear()  // a full picture: anything older is not needed any more
        pending.addLast(frame)
        if (pending.size > MAX_PENDING) {
            // The decoder can't keep up: start again from the next full picture rather than fall behind.
            pending.clear()
            skipToKey = true
            dropped++
            needKeyFrame()
            return
        }
        pump(c)
    }

    // Hands waiting frames to the decoder while it has free input buffers (in order, none skipped).
    private fun pump(c: MediaCodec) {
        while (pending.isNotEmpty()) {
            val index = freeInputs.pollFirst() ?: return
            val frame = pending.pollFirst()
            try {
                val buffer = c.getInputBuffer(index) ?: return
                buffer.clear()
                if (buffer.capacity() < frame.data.size) { freeInputs.addFirst(index); skipToKey = true; needKeyFrame(); return }
                buffer.put(frame.data)
                c.queueInputBuffer(index, 0, frame.data.size, frame.ptsUs, if (frame.isKey) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            } catch (e: Exception) {
                Log.w(TAG, "decoder input: $e")
                releaseCodec()
                needKeyFrame()
                return
            }
        }
    }

    /** For the log every few seconds: frames received, shown and runs of frames thrown away since the last call. */
    fun takeStats(): String = synchronized(lock) {
        val r = "in $framesIn, shown ${framesShown - shownAtLastStats}, catch-ups $dropped, waiting ${pending.size}"
        framesIn = 0; dropped = 0; shownAtLastStats = framesShown
        r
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
                setInteger(MediaFormat.KEY_OPERATING_RATE, 120)  // run the decoder at full clock: less time per frame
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
                        pump(codec)
                    }
                }
                override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) =
                    present(codec, index, info.presentationTimeUs)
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

    // ---- showing frames ----
    //
    // Each decoded frame goes to the screen straight away. (Holding frames back to even out their timing was
    // tried: it tied up the decoder's few output buffers, so it stalled, fell behind and had to skip ahead,
    // which made playback choppier, not smoother.) The screen itself takes the newest frame on every refresh.

    private fun present(codec: MediaCodec, index: Int, ptsUs: Long) {
        if (ptsUs < lastPts) shownPts = -1L  // timestamps started over (a new stream)
        lastPts = ptsUs
        render(codec, index, ptsUs)
    }

    private var lastPts = -1L

    private var shownPts = -1L

    private fun render(codec: MediaCodec, index: Int, ptsUs: Long) {
        if (codec !== this.codec) return  // the decoder was replaced meanwhile: its buffers are gone
        // A newer frame already went up (the hold-back was full): drop this older one rather than step back.
        val show = ptsUs > shownPts
        runCatching { codec.releaseOutputBuffer(index, show) }
        if (show) { shownPts = ptsUs; framesShown++ }
    }

    private fun releaseCodec() {
        val c = codec ?: return
        codec = null
        lastPts = -1L
        shownPts = -1L
        skipToKey = false
        pending.clear()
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

    private companion object {
        const val TAG = "XrPhone"
        const val MAX_PENDING = 12  // about 200 ms of video waiting: the decoder is behind
    }
}
