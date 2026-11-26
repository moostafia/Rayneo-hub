package io.github.alexskuznetsov.xrspatial.samplebrowser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Range
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import kotlin.math.hypot

/**
 * Pinch to tap: the glasses' front camera watches your hand (Google MediaPipe's hand tracker, on the glasses) and
 * reports a pinch, thumb tip touching index tip, as a tap where the head cursor points. Pinch, move the hand up or
 * down and let go to scroll, like dragging a page with your fingers.
 *
 * The X3 Pro runtime's own hand tracking crashes (docs/x3-pro-runtime-notes.md), hence the camera.
 * Callbacks arrive on the main thread.
 */
class PinchTracker(private val context: Context, private val listener: Listener) {
    interface Listener {
        /** A hand is in view (true) or not (false). */
        fun onHand(visible: Boolean)
        fun onPinchStart()
        /** While pinched: how far the pinch moved since it started, in hand heights (+ = down). */
        fun onPinchMove(dy: Float)
        fun onPinchEnd()
    }

    private val main = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var landmarker: HandLandmarker? = null
    private var rotation = 0
    @Volatile private var busy = false     // one frame in the hand tracker at a time
    @Volatile private var running = false

    // Pinch state (tracker thread).
    private var pinched = false
    private var closeFrames = 0
    private var startY = 0f
    private var handSeen = false
    private var missingFrames = 0

    val isRunning get() = running

    @SuppressLint("MissingPermission")  // the activity asks for the camera first
    fun start() {
        if (running) return
        running = true
        val t = HandlerThread("pinch").also { it.start() }
        thread = t
        val handler = Handler(t.looper)
        handler.post {
            try {
                landmarker = HandLandmarker.createFromOptions(context, HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL).setDelegate(Delegate.CPU).build())
                    .setRunningMode(RunningMode.LIVE_STREAM)
                    .setNumHands(1)
                    .setMinHandDetectionConfidence(0.5f)
                    .setMinHandPresenceConfidence(0.5f)
                    .setMinTrackingConfidence(0.5f)
                    .setResultListener { result: HandLandmarkerResult, _ -> onResult(result) }
                    .setErrorListener { e -> Log.w(TAG, "hand tracker: $e"); busy = false }
                    .build())
            } catch (e: Exception) {
                Log.e(TAG, "hand tracker unavailable: $e")
                running = false
                return@post
            }
            openCamera(handler)
        }
    }

    fun stop() {
        running = false
        runCatching { session?.close() }
        runCatching { camera?.close() }
        runCatching { reader?.close() }
        session = null; camera = null; reader = null
        val t = thread
        thread = null
        t?.looper?.let { Handler(it).post { runCatching { landmarker?.close() }; landmarker = null; t.quitSafely() } }
        if (pinched) { pinched = false; main.post { listener.onPinchEnd() } }
        if (handSeen) { handSeen = false; main.post { listener.onHand(false) } }
    }

    // ---- camera: the world-facing camera, small frames, about 15 a second ----

    @SuppressLint("MissingPermission")
    private fun openCamera(handler: Handler) {
        val manager = context.getSystemService(CameraManager::class.java)
        val id = manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: manager.cameraIdList.firstOrNull()
        if (id == null) { Log.w(TAG, "no camera"); running = false; return }
        val chars = manager.getCameraCharacteristics(id)
        rotation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        val sizes = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
        // The smallest size at least 320 wide: plenty to see a hand, cheap to process.
        val size = sizes.filter { it.width >= 320 }.minByOrNull { it.width * it.height } ?: sizes.firstOrNull()
        if (size == null) { running = false; return }
        val r = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
        r.setOnImageAvailableListener({ onFrame(it) }, handler)
        reader = r
        Log.i(TAG, "hand camera $id ${size.width}x${size.height}, rotation $rotation")

        manager.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(device: CameraDevice) {
                if (!running) { device.close(); return }
                camera = device
                @Suppress("DEPRECATION")
                device.createCaptureSession(listOf(r.surface), object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        session = s
                        val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(r.surface)
                            set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(15, 30))
                        }.build()
                        runCatching { s.setRepeatingRequest(request, null, handler) }
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) { Log.w(TAG, "camera session failed") }
                }, handler)
            }
            override fun onDisconnected(device: CameraDevice) { device.close(); camera = null }
            override fun onError(device: CameraDevice, error: Int) { Log.w(TAG, "camera error $error"); device.close(); camera = null }
        }, handler)
    }

    private var pixels = IntArray(0)

    private fun onFrame(r: ImageReader) {
        val image = r.acquireLatestImage() ?: return
        try {
            val l = landmarker ?: return
            if (busy) return  // still working on the previous frame: skip this one
            busy = true
            val bitmap = toBitmap(image)
            val options = ImageProcessingOptions.builder().setRotationDegrees(rotation).build()
            l.detectAsync(BitmapImageBuilder(bitmap).build(), options, SystemClock.uptimeMillis())
        } catch (e: Exception) {
            busy = false
            Log.w(TAG, "frame: $e")
        } finally {
            image.close()
        }
    }

    // Camera frames are YUV; the hand tracker wants RGB.
    private fun toBitmap(image: Image): Bitmap {
        val w = image.width
        val h = image.height
        if (pixels.size != w * h) pixels = IntArray(w * h)
        val y = image.planes[0]; val u = image.planes[1]; val v = image.planes[2]
        val yb = y.buffer; val ub = u.buffer; val vb = v.buffer
        val yRow = y.rowStride; val uvRow = u.rowStride; val uvPix = u.pixelStride
        for (row in 0 until h) {
            val uvRowStart = (row shr 1) * uvRow
            for (col in 0 until w) {
                val yy = (yb.get(row * yRow + col).toInt() and 0xff) - 16
                val uvIndex = uvRowStart + (col shr 1) * uvPix
                val uu = (ub.get(uvIndex).toInt() and 0xff) - 128
                val vv = (vb.get(uvIndex).toInt() and 0xff) - 128
                val c = 1192 * maxOf(yy, 0)
                val rr = ((c + 1634 * vv) shr 10).coerceIn(0, 255)
                val gg = ((c - 833 * vv - 400 * uu) shr 10).coerceIn(0, 255)
                val bb = ((c + 2066 * uu) shr 10).coerceIn(0, 255)
                pixels[row * w + col] = (0xff shl 24) or (rr shl 16) or (gg shl 8) or bb
            }
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    // ---- pinch ----

    private fun onResult(result: HandLandmarkerResult) {
        busy = false
        val hand = result.landmarks().firstOrNull()
        if (hand == null || hand.size < 21) {
            if (++missingFrames >= 3) {  // the hand left (a short dropout does not end a pinch)
                if (pinched) { pinched = false; main.post { listener.onPinchEnd() } }
                if (handSeen) { handSeen = false; main.post { listener.onHand(false) } }
            }
            closeFrames = 0
            return
        }
        missingFrames = 0
        if (!handSeen) { handSeen = true; main.post { listener.onHand(true) } }

        fun d(a: Int, b: Int) = hypot(hand[a].x() - hand[b].x(), hand[a].y() - hand[b].y())
        val handSize = d(0, 9).coerceAtLeast(1e-3f)          // wrist to middle knuckle
        val gap = d(4, 8) / handSize                          // thumb tip to index tip
        val y = (hand[4].y() + hand[8].y()) / 2f

        if (!pinched) {
            // Fingers together for two frames in a row: a pinch (one frame could be noise).
            closeFrames = if (gap < PINCH_CLOSE) closeFrames + 1 else 0
            if (closeFrames >= 2) {
                pinched = true
                startY = y
                main.post { listener.onPinchStart() }
            }
        } else if (gap > PINCH_OPEN) {
            pinched = false
            closeFrames = 0
            main.post { listener.onPinchEnd() }
        } else {
            val dy = (y - startY) / handSize
            main.post { listener.onPinchMove(dy) }
        }
    }

    private companion object {
        const val TAG = "XrBrowser"
        const val MODEL = "hand_landmarker.task"
        const val PINCH_CLOSE = 0.22f  // fingertips this close (in hand sizes): pinched
        const val PINCH_OPEN = 0.38f   // and this far apart: let go (the gap between avoids flicker)
    }
}
