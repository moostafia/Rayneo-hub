package io.github.glassesapp

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.io.ByteArrayOutputStream

/**
 * The glasses' front camera, for two things.
 *
 * Pinch to tap: it watches your hand (Google MediaPipe's hand tracker, on the glasses) and reports a pinch, thumb
 * tip touching index tip, as a tap where the head cursor points.
 *
 * A Eye: a few times a second it hands over the middle of what it sees (where the cursor is), for the phone to
 * name and for the camera panel to show; and on [lock] it takes a full-size photo and cuts the middle out of it,
 * for the phone to look up.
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
        /** About 5 times a second while a hand is in view: the fingertip gap (pinched below [PINCH_CLOSE]). */
        fun onGap(gap: Float) {}
        /** A Eye, a few times a second: the middle of the camera's view, as a [picture] to show and as a [jpeg] for the phone. */
        fun onEyeFrame(picture: Bitmap, jpeg: ByteArray) {}
        /**
         * A Eye: the picture asked for with [lock]. [pictures] are JPEGs for the phone: a close-up of the very middle
         * and then the wider view (or just the wider view, from the live picture, when the camera gave no photo);
         * [picture] is the wider view to show. Null and empty when no picture could be taken.
         */
        fun onEyeShot(picture: Bitmap?, pictures: List<ByteArray>) {}
        /** The camera stopped by itself (it couldn't be opened, or Android took it away). The tracker is stopped; [start] tries again. */
        fun onCameraLost() {}
        /**
         * While [bones] is on, with each hand-tracker result: the picture the tracker was given (not turned),
         * the 21 hand points in it as x, y pairs across and down it (0..1), or null when no hand was found, the
         * fingertip gap, whether a pinch is on, and the degrees to turn the picture to be the right way up.
         */
        fun onHandBones(picture: Bitmap, points: FloatArray?, gap: Float, pinched: Boolean, turn: Int) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    @Volatile private var worker: Handler? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var stills: ImageReader? = null  // A Eye's full-size photos
    private var landmarker: HandLandmarker? = null
    private var rotation = 0
    private var upright = 0                  // degrees to turn a camera picture so it is the right way up for the wearer
    private var fps: Range<Int> = Range(15, 30)
    @Volatile private var busy = false     // one frame in the hand tracker at a time
    /** Show the hand's bones (the Display panel's switch): each result goes to [Listener.onHandBones], with its picture. */
    @Volatile var bones = false
    private var bonesPicture: Bitmap? = null  // a copy of the picture the tracker is looking at, for the bones
    @Volatile private var running = false
    // Counts starts and stops. A start that is still loading the hand tracker when the camera is stopped (and
    // perhaps started again, differently, for A Eye) finds the count moved on, and goes no further.
    @Volatile private var run = 0

    /** What the camera is running for (as given to [start]). */
    var hand = true
        private set
    var eye = false
        private set

    // Pinch state (tracker thread).
    private var pinched = false
    private var closeFrames = 0
    private var startY = 0f
    private var handSeen = false
    private var missingFrames = 0
    private var armed = false        // the fingers have opened since the last pinch
    private var lastPinch = 0L
    private var smoothGap = -1f
    private var logCount = 0

    // The bones' picture and points go to the main thread (the pinch state is as it stands before this frame).
    private fun showBones(points: FloatArray?, gap: Float) {
        val picture = bonesPicture ?: return
        bonesPicture = null
        if (!bones) return
        val p = pinched
        val turn = upright
        main.post { listener.onHandBones(picture, points, gap, p, turn) }
    }

    // A Eye state (camera thread).
    private var lastEyeFrame = 0L
    private val gpuPrefs = context.getSharedPreferences("hand_tracker", Context.MODE_PRIVATE)
    @Volatile private var onGpu = false
    private var timed = 0
    private var timeSum = 0L
    private var lastHandAt = 0L      // when a hand was last in the picture
    private var lastHandFrame = 0L   // when a frame last went to the hand tracker
    private var shotPending = false   // a locked picture has been asked for and not delivered yet
    private var shotFromFrame = false // ...and it is to be made from the next live frame (no photo to be had)
    private var shotNumber = 0
    // The photo stream is only part of the camera session around a locked picture: with it there, the camera
    // works at its full 12 megapixels for every live frame, which was most of what made A Eye heavy and hot.
    private var photoSizes: List<Size> = emptyList()
    private var photoRefused = false      // the camera won't do photos next to the live picture at all
    private var shotWaiting = false       // a locked picture is waiting for the photo stream to come up...
    private var shotSettle = 0            // ...and then for this many live frames (the exposure settles)
    private var photoUsedAt = 0L
    private var cameraHandler: Handler? = null
    // The camera's pace: full speed while a hand is in view (every look at it counts), slow otherwise. A Eye's
    // pictures and the watch for a hand need only a few frames a second, and each frame costs the camera work.
    private var fastFps: Range<Int> = Range(15, 30)
    private var slowFps: Range<Int> = Range(15, 30)
    private var paceFast = false

    // Main thread: stops whose camera isn't closed yet, and the start that is waiting for them.
    private var closing = 0
    private var wanted: Pair<Boolean, Boolean>? = null

    /** Running, or about to be (a [start] that is waiting for the last [stop] to finish closing the camera). */
    val isRunning get() = running || wanted != null

    /** Starts the camera for hand tracking ([hand]), for A Eye's pictures ([eye]), or both. */
    @SuppressLint("MissingPermission")  // the activity asks for the camera first
    fun start(hand: Boolean = true, eye: Boolean = false) {
        if (running) return
        this.hand = hand
        this.eye = eye
        // The camera can't be opened while the last stop is still closing it: start when that is done.
        if (closing > 0) { wanted = hand to eye; return }
        wanted = null
        running = true
        val mine = ++run
        val t = HandlerThread("pinch").also { it.start() }
        thread = t
        val handler = Handler(t.looper)
        worker = handler
        handler.post {
            if (run != mine) return@post
            shotPending = false
            shotFromFrame = false
            shotWaiting = false
            photoRefused = false
            lastEyeFrame = 0L
            cameraHandler = handler
            if (hand) try {
                // The graphics chip does the hand tracking where it can (far less processor time). It is tried
                // carefully: marked "trying" before, "good" only once a result has come back; a start that finds
                // it still "trying" means the last attempt took the app down, and the processor is used from then on.
                val state = gpuPrefs.getInt("state", GPU_UNTRIED)
                if (state == GPU_TRYING) { gpuPrefs.edit().putInt("state", GPU_BAD).commit(); Log.w(TAG, "hand tracker: the graphics chip failed last time: using the processor from now on") }
                val useGpu = gpuPrefs.getInt("state", GPU_UNTRIED).let { it == GPU_UNTRIED || it == GPU_GOOD }
                if (useGpu && state == GPU_UNTRIED) gpuPrefs.edit().putInt("state", GPU_TRYING).commit()
                onGpu = useGpu
                timed = 0; timeSum = 0L
                fun make(delegate: Delegate) = HandLandmarker.createFromOptions(context, HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL).setDelegate(delegate).build())
                    .setRunningMode(RunningMode.LIVE_STREAM)
                    .setNumHands(1)
                    // Lower than MediaPipe's 0.5 defaults: a hand coming into view is picked up a few frames sooner
                    // (a pinch still needs the fingertips clearly together, so this doesn't cause stray taps).
                    .setMinHandDetectionConfidence(0.35f)
                    .setMinHandPresenceConfidence(0.35f)
                    .setMinTrackingConfidence(0.35f)
                    .setResultListener { result: HandLandmarkerResult, _ -> onResult(result) }
                    .setErrorListener { e ->
                        Log.w(TAG, "hand tracker: $e"); busy = false
                        if (onGpu && gpuPrefs.getInt("state", GPU_UNTRIED) != GPU_GOOD) gpuPrefs.edit().putInt("state", GPU_BAD).apply()  // the processor next time
                    }
                    .build())
                val made = if (!useGpu) make(Delegate.CPU) else try { make(Delegate.GPU) } catch (e: Exception) {
                    Log.w(TAG, "hand tracker: the graphics chip won't run it ($e): using the processor")
                    gpuPrefs.edit().putInt("state", GPU_BAD).commit()
                    onGpu = false
                    make(Delegate.CPU)
                }
                Log.i(TAG, "hand tracker on the " + if (onGpu) "graphics chip (GPU)" else "processor (CPU)")
                if (run != mine) { made.close(); return@post }  // stopped while it loaded
                busy = false
                landmarker = made
            } catch (e: Exception) {
                Log.e(TAG, "hand tracker unavailable: $e")
                // A Eye can still have the camera without it.
                if (!eye) { lost(mine, "no hand tracker"); return@post }
            }
            // The camera can refuse (Android says no while the glasses aren't being worn, or another app has it):
            // then there is no hand tracking for now, rather than an app that closes. It is tried again the next
            // time the app comes to the front, or when Hand is switched off and on.
            try {
                if (!openCamera(handler, mine)) lost(mine, "no camera")
            } catch (e: Exception) {
                Log.w(TAG, "hand camera unavailable: $e")
                lost(mine, "the camera wouldn't open")
            }
        }
    }

    // The camera of run [mine] is gone (camera thread, or any): stop, and say so, unless that run is over already.
    private fun lost(mine: Int, why: String) {
        main.post {
            if (run != mine) return@post
            Log.w(TAG, "camera lost: $why")
            stop()
            listener.onCameraLost()
        }
    }

    /**
     * Stops the camera and the hand tracker. They are closed on the camera's own thread (closing them from here
     * while that thread is in the middle of copying a frame out could bring the app down); [then] runs on the
     * main thread once they are closed. A [start] called before then waits for it.
     */
    fun stop(then: (() -> Unit)? = null) {
        // Stopped before the graphics chip had shown it works: no verdict, it is tried again next time.
        if (gpuPrefs.getInt("state", GPU_UNTRIED) == GPU_TRYING) gpuPrefs.edit().putInt("state", GPU_UNTRIED).commit()
        wanted = null
        running = false
        run++
        worker = null
        val s = session; val c = camera; val r = reader; val j = stills; val l = landmarker
        session = null; camera = null; reader = null; stills = null; landmarker = null
        val t = thread
        thread = null
        if (t == null) {
            if (then != null) main.post(then)
        } else {
            val handler = Handler(t.looper)
            closing++
            handler.post {
                runCatching { s?.close() }
                runCatching { c?.close() }
                runCatching { r?.close() }
                runCatching { j?.close() }
                runCatching { l?.close() }
                main.post {
                    closing--
                    then?.invoke()
                    val next = wanted
                    if (closing == 0 && next != null && !running) start(next.first, next.second)
                }
            }
            // The thread lives a little longer: a camera that was still opening when this stop came reports in
            // on it, and is closed there.
            handler.postDelayed({ t.quitSafely() }, 3000)
        }
        if (pinched) { pinched = false; main.post { listener.onPinchEnd() } }
        if (handSeen) { handSeen = false; main.post { listener.onHand(false) } }
    }

    /**
     * A Eye: take the picture of what the cursor is on, now. It arrives at [Listener.onEyeShot] a moment later
     * (a full-size photo when the camera gives one, the live picture otherwise).
     */
    fun lock() {
        val handler = worker
        if (!running || !eye || handler == null) { main.post { listener.onEyeShot(null, emptyList()) }; return }
        handler.post { takeShot(handler) }
    }

    // ---- camera: the world-facing camera; small frames for the hand, larger ones while A Eye looks too ----

    // False when there is no camera to open.
    @SuppressLint("MissingPermission")
    private fun openCamera(handler: Handler, mine: Int): Boolean {
        val manager = context.getSystemService(CameraManager::class.java)
        val id = manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: manager.cameraIdList.firstOrNull()
        if (id == null) { Log.w(TAG, "no camera"); return false }
        val chars = manager.getCameraCharacteristics(id)
        rotation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        // The way up for the wearer: the sensor's own turn, less the way the display is turned.
        val display = runCatching { (context.display?.rotation ?: 0) * 90 }.getOrDefault(0)
        upright = ((rotation - display) % 360 + 360) % 360
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
        // For the hand alone, the smallest size at least 320 wide: plenty to see a hand, cheap to process. With
        // A Eye, the smallest at least 640 wide, so the middle of the picture is sharp enough to name things (the
        // hand tracker is then given every other pixel, and sees what it saw before).
        val wanted = if (eye) EYE_LIVE_WIDTH else 320
        val size = sizes.filter { it.width >= wanted }.minByOrNull { it.width * it.height }
            ?: (if (eye) sizes.maxByOrNull { it.width * it.height } else sizes.firstOrNull())
        if (size == null) { Log.w(TAG, "the camera offers no frame sizes"); return false }
        // The fastest steady frame rate the camera offers up to 30 (a fixed 30 if it can): more looks at the hand.
        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
        fps = ranges.filter { it.upper <= 30 }
            .maxWithOrNull(compareBy<Range<Int>>({ it.upper }, { it.lower })) ?: Range(15, 30)
        fastFps = fps
        // The slowest steady pace on offer that is still at least 10 a second, for when no hand is in view.
        slowFps = ranges.filter { it.upper in 10..fps.upper }
            .minWithOrNull(compareBy<Range<Int>>({ it.upper }, { -it.lower })) ?: fps
        paceFast = false
        val r = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
        r.setOnImageAvailableListener({ onFrame(it) }, handler)
        reader = r
        // A Eye's photos: the biggest the camera takes (up to 12 megapixels or so), or failing that a smaller one.
        val photoSizes = if (eye) map?.getOutputSizes(ImageFormat.JPEG).orEmpty().sortedByDescending { it.width * it.height } else emptyList()
        val photos = listOfNotNull(photoSizes.firstOrNull { it.width <= 4200 }, photoSizes.firstOrNull { it.width <= 1920 }).distinct()
        this.photoSizes = photos
        Log.i(TAG, "camera $id for ${if (hand) "the hand" else ""}${if (hand && eye) " and " else ""}${if (eye) "A Eye" else ""}: " +
            "${size.width}x${size.height} at $fastFps fps with a hand in view, $slowFps without, rotation $rotation, turned $upright for the wearer" +
            if (eye) ", photos ${photos.joinToString(" or ") { "${it.width}x${it.height}" }.ifEmpty { "none" }} (switched on for each locked picture)" else "")

        manager.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(device: CameraDevice) {
                if (!running || run != mine) { device.close(); return }
                camera = device
                openSession(device, handler, emptyList(), mine)  // live frames alone: photos join for a locked picture
            }
            override fun onDisconnected(device: CameraDevice) {
                device.close()
                if (camera === device) { camera = null; lost(mine, "Android took the camera away") }
            }
            override fun onError(device: CameraDevice, error: Int) {
                device.close()
                if (camera === device) { camera = null; lost(mine, "camera error $error") }
            }
        }, handler)
        return true
    }

    /*
     * The live frames, plus photos of the first of [photos] sizes (none: live frames alone, the light way the
     * camera runs most of the time). A camera that won't do both at that size is asked for the next size, and in
     * the end for live frames alone (locked pictures then come from those). The session this replaces keeps
     * running until the new one is ready.
     */
    private fun openSession(device: CameraDevice, handler: Handler, photos: List<Size>, mine: Int) {
        val r = reader ?: return
        val photo = photos.firstOrNull()
        val j = photo?.let { ImageReader.newInstance(it.width, it.height, ImageFormat.JPEG, 2) }
        j?.setOnImageAvailableListener({ onPhoto(it) }, handler)
        fun next(why: String) {
            runCatching { j?.close() }
            if (photo != null) {
                Log.w(TAG, "a eye: no photos at ${photo.width}x${photo.height} next to the live picture ($why)")
                openSession(device, handler, photos.drop(1), mine)
            } else lost(mine, "the camera gave no live frames ($why)")
        }
        try {
            @Suppress("DEPRECATION")
            device.createCaptureSession(listOfNotNull(r.surface, j?.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (!running || camera !== device) { runCatching { s.close() }; runCatching { j?.close() }; return }
                    val before = stills
                    session = s
                    stills = j
                    if (before !== j) runCatching { before?.close() }  // the last session's photo stream, now out of use
                    runCatching {
                        s.setRepeatingRequest(liveRequest(device, r.surface, paceFast), null, handler)
                    }.onFailure { lost(mine, "live frames didn't start: $it") }
                    if (shotWaiting && j == null) {
                        // A locked picture asked for the photo stream and the camera refused every size.
                        photoRefused = true
                        shotWaiting = false
                        shotFromFrame = true
                    }
                    if (eye) Log.i(TAG, "a eye: camera running, " + if (photo != null) "photos ${photo.width}x${photo.height} for the locked picture" else "live picture only")
                }
                override fun onConfigureFailed(s: CameraCaptureSession) = next("the camera refused the pair")
            }, handler)
        } catch (e: Exception) {
            next(e.toString())
        }
    }

    private fun liveRequest(device: CameraDevice, target: Surface, fast: Boolean) =
        device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(target)
            set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, if (fast) fastFps else slowFps)
        }.build()

    // Camera thread: full speed for a hand in view, slow without one.
    private fun pace(fast: Boolean) {
        if (fast == paceFast) return
        paceFast = fast
        if (fastFps == slowFps) return
        val s = session ?: return
        val d = camera ?: return
        val r = reader ?: return
        runCatching { s.setRepeatingRequest(liveRequest(d, r.surface, fast), null, cameraHandler) }
            .onSuccess { Log.i(TAG, "camera pace: " + if (fast) "$fastFps fps (a hand is in view)" else "$slowFps fps (no hand in view)") }
            .onFailure { Log.w(TAG, "camera pace: $it") }
    }

    private fun onFrame(r: ImageReader) {
        val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return
        try {
            if (!running) return
            val now = SystemClock.uptimeMillis()
            val l = landmarker
            // The hand tracker is the camera's big consumer. With no hand about for a while it looks only a few
            // times a second (a hand is noticed within a sixth of a second); with one in view, every frame it can.
            val idle = now - lastHandAt > HAND_IDLE_AFTER_MS
            pace(l != null && !idle)
            // A locked picture waiting for the photo stream: a few live frames after it comes up, take it.
            if (shotWaiting && stills != null && --shotSettle <= 0) {
                shotWaiting = false
                cameraHandler?.let { capture(it, shotNumber) }
            }
            val forHand = l != null && !busy && (!idle || now - lastHandFrame >= HAND_IDLE_FRAME_MS)  // busy: still on the previous frame
            val forShot = shotFromFrame
            val forEye = eye && (forShot || now - lastEyeFrame >= EYE_FRAME_MS)
            if (!forHand && !forEye) return
            copyOut(image)
            if (forEye) {
                lastEyeFrame = now
                val picture = middle(keep = forShot)
                val jpeg = if (forShot) jpeg(picture, 88) else previewJpeg(picture)
                if (forShot) {
                    shotFromFrame = false
                    shotPending = false
                    main.post { listener.onEyeShot(picture, listOf(jpeg)) }
                } else main.post { listener.onEyeFrame(picture, jpeg) }
            }
            if (forHand && l != null) {
                busy = true
                lastHandFrame = now
                try {
                    val options = ImageProcessingOptions.builder().setRotationDegrees(rotation).build()
                    val picture = handPicture()
                    if (bones) bonesPicture = picture.copy(Bitmap.Config.ARGB_8888, false)  // the tracker keeps the original busy
                    l.detectAsync(BitmapImageBuilder(picture).build(), options, SystemClock.uptimeMillis())
                } catch (e: Exception) {
                    busy = false
                    Log.w(TAG, "frame: $e")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "frame: $e")
        } finally {
            image.close()
        }
    }

    // Camera frames are YUV; the hand tracker and the pictures want RGB. The planes are copied out in one go each
    // (reading a camera buffer byte by byte is slow), then whatever part is wanted is converted from the copies.
    private var yBytes = ByteArray(0)
    private var uBytes = ByteArray(0)
    private var vBytes = ByteArray(0)
    private var frameW = 0
    private var frameH = 0
    private var yRow = 0
    private var uvRow = 0
    private var uvPix = 0
    private var uvLen = 0

    private fun copyOut(image: Image) {
        frameW = image.width
        frameH = image.height
        val y = image.planes[0]; val u = image.planes[1]; val v = image.planes[2]
        val yb = y.buffer; val ub = u.buffer; val vb = v.buffer
        val yLen = yb.remaining(); val uLen = ub.remaining(); val vLen = vb.remaining()
        if (yBytes.size < yLen) yBytes = ByteArray(yLen)
        if (uBytes.size < uLen) uBytes = ByteArray(uLen)
        if (vBytes.size < vLen) vBytes = ByteArray(vLen)
        yb.get(yBytes, 0, yLen); ub.get(uBytes, 0, uLen); vb.get(vBytes, 0, vLen)
        yRow = y.rowStride; uvRow = u.rowStride; uvPix = u.pixelStride
        uvLen = minOf(uLen, vLen)
    }

    /** The [width] x [height] part of the copied frame at ([left], [top]), every [step]th pixel of it, into [out]. */
    private fun convert(left: Int, top: Int, width: Int, height: Int, step: Int, out: IntArray) {
        val ow = width / step
        val oh = height / step
        val last = uvLen - 1
        for (r in 0 until oh) {
            val row = top + r * step
            val uvRowStart = (row shr 1) * uvRow
            val yRowStart = row * yRow
            for (c in 0 until ow) {
                val col = left + c * step
                val yy = (yBytes[yRowStart + col].toInt() and 0xff) - 16
                val uvIndex = (uvRowStart + (col shr 1) * uvPix).coerceAtMost(last)
                val uu = (uBytes[uvIndex].toInt() and 0xff) - 128
                val vv = (vBytes[uvIndex].toInt() and 0xff) - 128
                val k = 1192 * maxOf(yy, 0)
                val rr = ((k + 1634 * vv) shr 10).coerceIn(0, 255)
                val gg = ((k - 833 * vv - 400 * uu) shr 10).coerceIn(0, 255)
                val bb = ((k + 2066 * uu) shr 10).coerceIn(0, 255)
                out[r * ow + c] = (0xff shl 24) or (rr shl 16) or (gg shl 8) or bb
            }
        }
    }

    // The whole frame for the hand tracker, shrunk to about 400 wide when the frames are large (the bitmap is
    // reused: one frame is in the tracker at a time).
    private var pixels = IntArray(0)
    private var bitmap: Bitmap? = null

    private fun handPicture(): Bitmap {
        val step = maxOf(1, frameW / HAND_WIDTH)
        val w = frameW / step
        val h = frameH / step
        if (pixels.size != w * h) pixels = IntArray(w * h)
        convert(0, 0, w * step, h * step, step, pixels)
        val b = bitmap?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bitmap = it }
        b.setPixels(pixels, 0, w, 0, 0, w, h)
        return b
    }

    // ---- A Eye's pictures ----

    // The middle of the frame (the same share of it the wider locked picture shows), the right way up. A new
    // bitmap each time: it goes to the main thread to be shown.
    private var eyePixels = IntArray(0)

    // The live picture is made in place: the frame's middle into one reused bitmap, turned upright into one of two
    // reused bitmaps taken in turn (the one on show is never the one being drawn), and its JPEG into one reused
    // buffer. Only a locked picture ([keep]) gets a bitmap of its own, since it is kept.
    private var eyeSource: Bitmap? = null
    private val eyeOut = arrayOfNulls<Bitmap>(2)
    private var eyeTurn = 0
    private val eyeMatrix = Matrix()
    private val eyePaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val eyeJpeg = ByteArrayOutputStream(96 * 1024)

    private fun previewJpeg(b: Bitmap): ByteArray {
        eyeJpeg.reset()
        b.compress(Bitmap.CompressFormat.JPEG, EYE_PREVIEW_QUALITY, eyeJpeg)
        return eyeJpeg.toByteArray()
    }

    private fun middle(keep: Boolean): Bitmap {
        val cw = (frameW * EYE_WIDE).toInt() and 1.inv()
        val ch = (frameH * EYE_WIDE).toInt() and 1.inv()
        val left = ((frameW - cw) / 2) and 1.inv()
        val top = ((frameH - ch) / 2) and 1.inv()
        val step = if (cw > 900) 2 else 1
        val w = cw / step
        val h = ch / step
        if (eyePixels.size != w * h) eyePixels = IntArray(w * h)
        convert(left, top, w * step, h * step, step, eyePixels)
        if (keep) return turned(Bitmap.createBitmap(eyePixels, w, h, Bitmap.Config.ARGB_8888))
        val quarter = upright == 90 || upright == 270
        val ow = if (quarter) h else w
        val oh = if (quarter) w else h
        eyeTurn = 1 - eyeTurn
        val out = eyeOut[eyeTurn]?.takeIf { it.width == ow && it.height == oh }
            ?: Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888).also { eyeOut[eyeTurn] = it }
        if (upright == 0) { out.setPixels(eyePixels, 0, w, 0, 0, w, h); return out }
        val src = eyeSource?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { eyeSource = it }
        src.setPixels(eyePixels, 0, w, 0, 0, w, h)
        eyeMatrix.setRotate(upright.toFloat(), w / 2f, h / 2f)
        eyeMatrix.postTranslate((ow - w) / 2f, (oh - h) / 2f)
        android.graphics.Canvas(out).drawBitmap(src, eyeMatrix, eyePaint)
        return out
    }

    private fun turned(b: Bitmap): Bitmap {
        if (upright == 0) return b
        val t = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(upright.toFloat()) }, true)
        if (t !== b) b.recycle()
        return t
    }

    private fun jpeg(b: Bitmap, quality: Int): ByteArray =
        ByteArrayOutputStream(64 * 1024).also { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

    // Camera thread.
    private fun takeShot(handler: Handler) {
        val s = session
        val d = camera
        if (s == null || d == null) {
            shotPending = false
            shotFromFrame = false
            shotWaiting = false
            main.post { listener.onEyeShot(null, emptyList()) }
            return
        }
        if (shotPending) return  // the one already asked for is on its way
        shotPending = true
        val number = ++shotNumber
        photoUsedAt = SystemClock.uptimeMillis()
        // No photo after a few seconds: the live picture will do.
        handler.postDelayed({
            if (shotPending && shotNumber == number && !shotFromFrame) {
                Log.w(TAG, "a eye: no photo after $SHOT_TIMEOUT_MS ms: using the live picture")
                shotWaiting = false
                shotFromFrame = true
            }
        }, SHOT_TIMEOUT_MS)
        if (stills != null) { capture(handler, number); return }  // the photo stream is still up from the last one
        if (photoSizes.isEmpty() || photoRefused) { shotFromFrame = true; return }
        // Bring the photo stream up for this picture; it is taken a few live frames later (see onFrame).
        shotWaiting = true
        shotSettle = PHOTO_SETTLE_FRAMES
        openSession(d, handler, photoSizes, run)
    }

    // Camera thread: the photo itself, into the photo stream.
    private fun capture(handler: Handler, number: Int) {
        val s = session
        val d = camera
        val j = stills
        if (s == null || d == null || j == null) { if (shotPending && shotNumber == number) shotFromFrame = true; return }
        try {
            val request = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(j.surface)
                set(CaptureRequest.JPEG_QUALITY, 92.toByte())
                set(CaptureRequest.JPEG_ORIENTATION, 0)  // as the sensor has it: turned here, with the live pictures
            }.build()
            s.capture(request, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                    Log.w(TAG, "a eye: the camera couldn't take the photo (reason ${failure.reason}): using the live picture")
                    if (shotPending && shotNumber == number) shotFromFrame = true
                }
            }, handler)
        } catch (e: Exception) {
            Log.w(TAG, "a eye: photo: $e: using the live picture")
            shotFromFrame = true
        }
        // The photo stream stays up a little while (another lock may follow), then the camera goes back to the
        // light way of running.
        photoUsedAt = SystemClock.uptimeMillis()
        handler.postDelayed({ lightAgain(handler) }, PHOTO_KEEP_MS + 100)
    }

    private fun lightAgain(handler: Handler) {
        val d = camera ?: return
        if (!running || stills == null) return
        if (shotPending || SystemClock.uptimeMillis() - photoUsedAt < PHOTO_KEEP_MS) { handler.postDelayed({ lightAgain(handler) }, 1000); return }
        Log.i(TAG, "a eye: photo stream off again (the camera back to its light way of running)")
        openSession(d, handler, emptyList(), run)
    }

    private fun onPhoto(r: ImageReader) {
        val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return
        val photo = try {
            val buffer = image.planes[0].buffer
            ByteArray(buffer.remaining()).also { buffer.get(it) }
        } catch (e: Exception) {
            null
        } finally {
            image.close()
        }
        if (photo == null || !shotPending) return
        try {
            val start = SystemClock.uptimeMillis()
            val (wide, pictures) = cut(photo)
            shotPending = false
            shotFromFrame = false
            Log.i(TAG, "a eye: photo ${photo.size / 1024} KB cut to ${pictures.joinToString(" + ") { "${it.size / 1024} KB" }} in ${SystemClock.uptimeMillis() - start} ms")
            main.post { listener.onEyeShot(wide, pictures) }
        } catch (e: Throwable) {  // Throwable: a photo too big for the glasses' memory is an Error
            Log.w(TAG, "a eye: the photo couldn't be cut ($e): using the live picture")
            shotFromFrame = true
        }
    }

    // From the full photo: a close-up of the very middle at the photo's own sharpness (for reading a label), and
    // the wider view around it (for seeing what the thing is). Returns the wider view, and both as JPEGs.
    private fun cut(photo: ByteArray): Pair<Bitmap, List<ByteArray>> {
        @Suppress("DEPRECATION")
        val decoder = BitmapRegionDecoder.newInstance(photo, 0, photo.size, false)
        try {
            val w = decoder.width
            val h = decoder.height
            fun part(share: Float, longest: Int): Bitmap {
                val cw = (w * share).toInt()
                val ch = (h * share).toInt()
                val area = Rect((w - cw) / 2, (h - ch) / 2, (w + cw) / 2, (h + ch) / 2)
                var sample = 1
                while (maxOf(cw, ch) / (sample * 2) >= longest) sample *= 2
                var b = decoder.decodeRegion(area, BitmapFactory.Options().apply { inSampleSize = sample })
                val long = maxOf(b.width, b.height)
                if (long > longest) {
                    val small = Bitmap.createScaledBitmap(b, b.width * longest / long, b.height * longest / long, true)
                    if (small !== b) b.recycle()
                    b = small
                }
                return turned(b)
            }
            val close = part(EYE_CLOSE, 1400)
            val closeJpeg = jpeg(close, 88)
            close.recycle()
            val wide = part(EYE_WIDE, 1100)
            return wide to listOf(closeJpeg, jpeg(wide, 82))
        } finally {
            decoder.recycle()
        }
    }

    // ---- pinch ----

    private fun onResult(result: HandLandmarkerResult) {
        busy = false
        if (!running) return  // a last result from a tracker that has been stopped
        if (onGpu && gpuPrefs.getInt("state", GPU_UNTRIED) == GPU_TRYING) gpuPrefs.edit().putInt("state", GPU_GOOD).apply()
        // How long a look takes, for the log (to compare the graphics chip with the processor).
        timeSum += SystemClock.uptimeMillis() - lastHandFrame
        if (++timed == 100) { Log.i(TAG, "hand tracker: ${timeSum / 100} ms a look on the " + if (onGpu) "GPU" else "CPU"); timed = 0; timeSum = 0L }
        val hand = result.landmarks().firstOrNull()
        if (hand == null || hand.size < 21) {
            showBones(null, -1f)
            if (++missingFrames >= 3) {  // the hand left (a short dropout does not end a pinch)
                if (pinched) { pinched = false; main.post { listener.onPinchEnd() } }
                if (handSeen) { handSeen = false; main.post { listener.onHand(false) } }
                smoothGap = -1f
                armed = false  // a hand that comes back already pinched doesn't tap until it opens
            }
            closeFrames = 0
            return
        }
        missingFrames = 0
        lastHandAt = SystemClock.uptimeMillis()
        if (!handSeen) { handSeen = true; main.post { listener.onHand(true) } }

        // The fingertip gap measured on the tracker's real-world 3D hand (in metres), so it doesn't depend on the
        // camera picture's shape or on which way the hand faces; as a share of the hand's size (wrist to middle
        // knuckle, about 9 cm), so it doesn't depend on how far away the hand is either.
        val world = result.worldLandmarks().firstOrNull()?.takeIf { it.size >= 21 }
        val gap = if (world != null) {
            fun w(a: Int, b: Int): Float {
                val dx = world[a].x() - world[b].x(); val dy = world[a].y() - world[b].y(); val dz = world[a].z() - world[b].z()
                return kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
            }
            w(4, 8) / w(0, 9).coerceAtLeast(1e-3f)
        } else {
            fun d(a: Int, b: Int) = kotlin.math.hypot(hand[a].x() - hand[b].x(), hand[a].y() - hand[b].y())
            d(4, 8) / d(0, 9).coerceAtLeast(1e-3f)
        }
        if (bones) showBones(FloatArray(42) { i -> if (i % 2 == 0) hand[i / 2].x() else hand[i / 2].y() }, gap)
        // For moving while pinched: the picture's own scale.
        val handSize = kotlin.math.hypot(hand[0].x() - hand[9].x(), hand[0].y() - hand[9].y()).coerceAtLeast(1e-3f)
        if (++logCount % 30 == 0) Log.i(TAG, "hand: fingertip gap ${"%.2f".format(gap)} (pinch below $PINCH_CLOSE)")
        if (logCount % 4 == 0) main.post { listener.onGap(gap) }
        val y = (hand[4].y() + hand[8].y()) / 2f

        smoothGap = if (smoothGap < 0f) gap else smoothGap * 0.5f + gap * 0.5f
        if (!pinched) {
            // A pinch is the fingertips closing from slightly apart to touching: one frame below PINCH_CLOSE is
            // enough, once they have been parted (above PINCH_ARM) since the last pinch, and not twice within
            // PINCH_COOLDOWN_MS (so a wobble around the threshold doesn't tap twice).
            // Opening is judged on a smoothed gap (so one noisy reading can't re-arm and tap twice); closing on the
            // raw gap (so a quick pinch isn't smoothed away).
            if (smoothGap > PINCH_ARM) armed = true
            val now = SystemClock.uptimeMillis()
            if (armed && gap < PINCH_CLOSE && now - lastPinch > PINCH_COOLDOWN_MS) {
                armed = false
                lastPinch = now
                pinched = true
                startY = y
                main.post { listener.onPinchStart() }
            }
        } else if (smoothGap > PINCH_OPEN) {
            pinched = false
            closeFrames = 0
            main.post { listener.onPinchEnd() }
        } else {
            val dy = (y - startY) / handSize
            main.post { listener.onPinchMove(dy) }
        }
    }

    companion object {
        private const val TAG = "XrPhone"
        private const val MODEL = "hand_landmarker.task"
        // Fingertip gaps as a share of the hand's size (about 9 cm): the pinch shape held slightly parted reads
        // about 0.3 to 0.6, thumb and index touching about 0.1 to 0.2.
        // Your pinch measured 0.21 to 0.25 when the fingertips touched. It was 0.28 for a while; you asked for a
        // tighter one, the fingers all but closed: 0.23. The fingers must part past 0.32 before the next one
        // counts (a gap between the two stops jitter from tapping twice). The Hand bones window shows the live
        // number against these.
        const val PINCH_CLOSE = 0.23f  // fingertips touching: the tap
        const val PINCH_ARM = 0.32f    // parted at least this much before the next tap counts
        const val PINCH_OPEN = 0.32f   // parted again: the pinch is over
        const val PINCH_COOLDOWN_MS = 450L

        private const val HAND_WIDTH = 320       // about how wide a picture the hand tracker is given
        // Live frames at least this wide while A Eye looks. 1280 was tried: with the hand tracker on top the
        // glasses ran hot and slow, and the phone's picture crawled. The locked picture is a full photo anyway.
        private const val EYE_LIVE_WIDTH = 640
        private const val EYE_FRAME_MS = 400L    // A Eye's live picture: two or three a second
        private const val GPU_UNTRIED = 0
        private const val GPU_TRYING = 1
        private const val GPU_GOOD = 2
        private const val GPU_BAD = 3
        private const val HAND_IDLE_AFTER_MS = 3000L   // no hand for this long: the tracker idles...
        private const val HAND_IDLE_FRAME_MS = 160L    // ...looking this often until one appears
        private const val EYE_PREVIEW_QUALITY = 60  // small: it shares the Wi-Fi with the phone's picture
        private const val SHOT_TIMEOUT_MS = 4000L
        private const val PHOTO_SETTLE_FRAMES = 5   // live frames between the photo stream coming up and the photo
        private const val PHOTO_KEEP_MS = 8000L     // the photo stream stays up this long after a locked picture
        /** The share of the camera's view (across and down) in A Eye's pictures: the wider view... */
        const val EYE_WIDE = 0.5f
        /** ...and the close-up of the very middle, where the cursor is. */
        const val EYE_CLOSE = 0.26f
    }
}
