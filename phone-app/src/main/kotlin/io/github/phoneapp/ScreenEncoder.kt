package io.github.phoneapp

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
        /** The picture should be made again at another size ([start] once more): the Wi-Fi changed. */
        fun onWantsRestart()
    }

    private var display: VirtualDisplay? = null
    private var codec: MediaCodec? = null
    private var drain: Thread? = null
    @Volatile private var running = false
    @Volatile private var configFrame: ByteArray? = null  // SPS/PPS, resent to each new viewer
    @Volatile private var lastKeyFrame = 0L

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
        // The sizes open to this picture: up to what the wearer asked for (the Display panel's "Phone detail"),
        // then smaller when the Wi-Fi has shown it can't carry that (see slower).
        sides = SIDES.filter { it <= maxSide }.ifEmpty { listOf(SIDES.last()) }
        level = level.coerceIn(0, sides.size - 1)
        val side = sides[level]
        maxBitRate = (MAX_BIT_RATE * (side / 1024f) * (side / 1024f)).toInt().coerceIn(MAX_BIT_RATE, TOP_BIT_RATE)
        val scale = minOf(1f, side.toFloat() / max(screenWidth, screenHeight))
        width = even16(screenWidth * scale)
        height = even16(screenHeight * scale)

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE)
            // The phone's display runs at 120 Hz and anything moving on it came through at up to 90 pictures a
            // second: tiny, poor pictures by the hundred on a slow Wi-Fi. 30 is all the glasses can use.
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, MAX_FPS)
            setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, 2f)  // full pictures are big bursts: one every 2 s (the glasses ask for more when needed)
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
            display = projection.createVirtualDisplay("Phone App", width, height, densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, input, null, handler)
        } else {
            d.resize(width, height, densityDpi)
            d.surface = input
        }
        sink.onVideoSize(width, height)

        running = true
        drain = Thread({ drainLoop(c) }, "xrlink-encoder").also { it.start() }
        lastLevelChange = System.currentTimeMillis()
        Log.i(TAG, "encoding ${width}x$height from ${screenWidth}x$screenHeight at ${bitRate / 1000} kbit/s (size level $level)")
    }

    /** A viewer just connected: send what it needs to start decoding right away. */
    fun onViewerJoined() {
        lastKeyFrame = 0L  // a new viewer always gets its full picture right away
        sink.onVideoSize(width, height)
        configFrame?.let { sink.onFrame(Link.FLAG_CONFIG, 0, it) }
        requestKeyFrame()
    }

    /*
     * Quality follows the Wi-Fi: [slower] when frames start to queue up, [faster] when they flow freely. First
     * the bit rate; when that is at its lowest and frames still queue up, the picture itself gets smaller (the
     * next of [SIDES]): a small picture that moves beats a sharp one that doesn't. When the rate has climbed
     * well up again, the size comes back a step.
     */
    @Volatile private var bitRate = START_BIT_RATE
    private var lastChange = 0L
    @Volatile private var level = 0
    private var sides: List<Int> = SIDES.toList()
    /** A bigger picture is allowed more bits (the same bits spread thinner would blur the detail asked for). */
    @Volatile private var maxBitRate = MAX_BIT_RATE

    /** The wearer asked for another size: start again from the biggest one allowed. */
    fun resetLevel() { level = 0; lastLevelChange = System.currentTimeMillis() }
    private var atMinSince = 0L
    private var lastLevelChange = 0L

    fun slower() {
        val now = System.currentTimeMillis()
        if (now - lastChange < 500) return
        lastChange = now
        if (bitRate > MIN_BIT_RATE) {
            setBitRate((bitRate * 0.7f).toInt())
            if (bitRate == MIN_BIT_RATE) atMinSince = now
        } else if (level < sides.size - 1 && now - atMinSince > LEVEL_DOWN_AFTER_MS && now - lastLevelChange > LEVEL_DOWN_AFTER_MS) {
            level++
            lastLevelChange = now
            Log.i(TAG, "the Wi-Fi can't carry the picture even at ${MIN_BIT_RATE / 1000} kbit/s: making it smaller (size level $level)")
            sink.onWantsRestart()
        }
    }

    fun faster() {
        val now = System.currentTimeMillis()
        if (now - lastChange < 2000) return
        if (bitRate >= maxBitRate) return
        lastChange = now
        setBitRate((bitRate * 1.15f).toInt())
        if (level > 0 && bitRate >= LEVEL_UP_RATE && now - lastLevelChange > LEVEL_UP_AFTER_MS) {
            level--
            lastLevelChange = now
            Log.i(TAG, "the Wi-Fi carries ${bitRate / 1000} kbit/s again: making the picture bigger (size level $level)")
            sink.onWantsRestart()
        }
    }

    val currentBitRate get() = bitRate

    private fun setBitRate(value: Int) {
        val v = value.coerceIn(MIN_BIT_RATE, maxBitRate)
        if (v == bitRate) return
        bitRate = v
        Log.i(TAG, "video quality now ${bitRate / 1000} kbit/s")
        runCatching { codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitRate) }) }
    }

    /** The viewer is missing a picture: send the stream's setup again and ask for a full picture. */
    fun onViewerNeedsPicture() {
        configFrame?.let { sink.onFrame(Link.FLAG_CONFIG, 0, it) }
        requestKeyFrame()
    }

    fun requestKeyFrame() {
        // At most about 3 a second: a full picture is the biggest frame, and a burst of them clogs a slow link.
        val now = System.currentTimeMillis()
        if (now - lastKeyFrame < 300) return
        lastKeyFrame = now
        runCatching { codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    fun stop() {
        stopCodec()
        display?.release()
        display = null
    }

    /** No pictures for now (the glasses folded the screen up); [start] again to go on. The capture itself stays. */
    fun pause() {
        stopCodec()
        Log.i(TAG, "video paused")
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
        // Screen content at about 1024 x 480 (the glasses show 640 x 480 per eye): 4 Mbit/s looks sharp.
        const val START_BIT_RATE = 4_000_000
        // Down to half a megabit: a poor Wi-Fi still gets a moving (if soft) picture rather than a stalled one.
        const val MIN_BIT_RATE = 500_000
        const val MAX_BIT_RATE = 6_000_000
        const val FRAME_RATE = 30
        const val MAX_FPS = 30f
        /** The picture's long side at each size level: full, then smaller for a slow Wi-Fi. */
        /** The long side, biggest first: the top three are the Display panel's Max, High and Normal. */
        val SIDES = intArrayOf(1600, 1280, 1024, 768, 544)
        /** What the biggest picture may use; a strong Wi-Fi carried 10,000 kbit/s in the logs. */
        const val TOP_BIT_RATE = 12_000_000
        const val LEVEL_DOWN_AFTER_MS = 4000L   // this long stuck at the lowest rate before the picture shrinks
        const val LEVEL_UP_RATE = 2_000_000     // the rate that earns a bigger picture again...
        const val LEVEL_UP_AFTER_MS = 12_000L   // ...and not within this long of the last change
    }
}
