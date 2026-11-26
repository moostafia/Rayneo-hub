package io.github.alexskuznetsov.xrspatial.scene

import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.view.Surface
import java.util.concurrent.atomic.AtomicInteger

/**
 * A rectangle in space showing whatever the app draws into an Android [Surface], at [widthPx] x [heightPx]
 * pixels and [widthMeters] wide. Unlike [SpatialPanel] nothing is copied on the CPU: the app draws with the GPU
 * (for example `surface.lockHardwareCanvas()` and `view.draw(canvas)`, which is fast even for a web page) and
 * the scene samples the result directly.
 *
 * The surface belongs to the current tracking session's GL context, so it comes and goes: [listener] hears the
 * new surface when a session starts and null when it ends (main thread). Draw only into the latest one.
 */
class SpatialSurface(
    val widthPx: Int,
    val heightPx: Int,
    widthMeters: Float,
    placement: Placement = Placement.InFrontOfUser(),
    private val listener: (Surface?) -> Unit,
) : SpatialQuad(placement, widthMeters) {
    override val heightMeters: Float get() = widthMeters * heightPx / widthPx

    /** The surface to draw into now, or null while there is no session. */
    @Volatile var surface: Surface? = null
        private set

    private val main = Handler(Looper.getMainLooper())

    // Render thread only.
    internal var texture = 0
    private var surfaceTexture: SurfaceTexture? = null
    private val framesWaiting = AtomicInteger(0)
    internal val textureMatrix = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
    /** Whether a frame was ever received, so nothing is drawn before the app's first picture. */
    internal var hasFrame = false

    /** Render thread, GL context current: makes the texture and surface if needed, takes the newest frame. */
    internal fun prepare() {
        if (texture == 0) {
            val ids = IntArray(1)
            android.opengl.GLES30.glGenTextures(1, ids, 0)
            texture = ids[0]
            val ext = android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
            android.opengl.GLES30.glBindTexture(ext, texture)
            android.opengl.GLES30.glTexParameteri(ext, android.opengl.GLES30.GL_TEXTURE_MIN_FILTER, android.opengl.GLES30.GL_LINEAR)
            android.opengl.GLES30.glTexParameteri(ext, android.opengl.GLES30.GL_TEXTURE_MAG_FILTER, android.opengl.GLES30.GL_LINEAR)
            android.opengl.GLES30.glTexParameteri(ext, android.opengl.GLES30.GL_TEXTURE_WRAP_S, android.opengl.GLES30.GL_CLAMP_TO_EDGE)
            android.opengl.GLES30.glTexParameteri(ext, android.opengl.GLES30.GL_TEXTURE_WRAP_T, android.opengl.GLES30.GL_CLAMP_TO_EDGE)
            android.opengl.GLES30.glBindTexture(ext, 0)
            val st = SurfaceTexture(texture)
            st.setDefaultBufferSize(widthPx, heightPx)
            st.setOnFrameAvailableListener({ framesWaiting.incrementAndGet() }, main)
            surfaceTexture = st
            hasFrame = false
            framesWaiting.set(0)
            val s = Surface(st)
            surface = s
            main.post { if (surface === s) listener(s) }
        }
        // Take every frame that arrived since the last refresh, keeping the newest. Taking only one per refresh
        // left the rest queued, holding the producer's buffers (a video decoder then stalls) and adding lag.
        val waiting = framesWaiting.getAndSet(0)
        if (waiting > 0) {
            surfaceTexture?.let {
                runCatching {
                    repeat(waiting) { _ -> it.updateTexImage() }
                    it.getTransformMatrix(textureMatrix)
                    hasFrame = true
                }
            }
        }
    }

    /** Render thread: the GL context is going away (or the node left the scene). */
    internal fun release(deleteTexture: Boolean) {
        val s = surface
        surface = null
        if (s != null) main.post { listener(null); s.release() }
        surfaceTexture?.release()
        surfaceTexture = null
        if (deleteTexture && texture != 0) android.opengl.GLES30.glDeleteTextures(1, intArrayOf(texture), 0)
        texture = 0
        hasFrame = false
    }
}
