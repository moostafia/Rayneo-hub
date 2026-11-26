package io.github.glassesapp

import android.opengl.EGL14
import android.opengl.EGLContext
import android.opengl.GLES30
import android.util.Log
import io.github.alexskuznetsov.xrspatial.EyeFrame
import io.github.alexskuznetsov.xrspatial.PoseSample
import io.github.alexskuznetsov.xrspatial.XrRenderer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Sharpens everything the glasses show. The scene draws each eye into a picture of this class's instead of the
 * display, and the picture is then drawn to the display through a shader that applies the Display panel's dials:
 * sharpening (an unsharp mask, one pixel wide), clarity (the same, wider: the edges of small text), contrast,
 * brightness and mono. One pass over the eye's pixels (about 0.3 million): nothing the glasses notice.
 *
 * It sits between the session and the scene's own renderer, which it knows nothing about: [install] puts it in
 * place, and the activity keeps it there (the session puts the scene's renderer back each time it starts).
 * With every dial at its resting point, or the panel's Enhance switch off, the scene draws straight to the
 * display as before.
 */
class Enhancer(private val inner: XrRenderer) : XrRenderer {
    /** The dials, as the shader wants them: set from the main thread, read on the drawing thread. */
    @Volatile var sharpen = 0f      // 0 .. 2: how much of the difference to a 1-pixel blur is added back
    @Volatile var clarity = 0f      // 0 .. 1.5: the same against a wider blur
    @Volatile var contrast = 1f     // 0.6 .. 1.8, around mid grey
    @Volatile var gamma = 1f        // < 1 lifts the mid tones, > 1 deepens them
    @Volatile var mono = false
    @Volatile var enabled = true

    private val active get() = enabled && (sharpen > 0.001f || clarity > 0.001f || Math.abs(contrast - 1f) > 0.001f ||
        Math.abs(gamma - 1f) > 0.001f || mono)

    // GL things, all made on the drawing thread, and only good for the context they were made in.
    private var context: EGLContext? = null
    private var program = 0
    private var buffer = 0
    private var fbo = 0
    private var colour = 0
    private var depth = 0
    private var fboWidth = 0
    private var fboHeight = 0
    private var uTexel = 0
    private var uSharpen = 0
    private var uClarity = 0
    private var uContrast = 0
    private var uGamma = 0
    private var uMono = 0
    private var broken = false  // the shader or the picture couldn't be made: draw straight, and say so once
    private val saved = IntArray(4)
    private val savedViewport = IntArray(4)

    override fun onGlReady() {
        inner.onGlReady()
        context = null  // a new context: everything is made again when first needed
    }

    override fun onGlRelease() {
        release()
        inner.onGlRelease()
    }

    override fun onFrameSkipped(head: PoseSample) = inner.onFrameSkipped(head)

    override fun onDrawEye(eye: EyeFrame) {
        if (!active || broken || eye.width <= 0 || eye.height <= 0) { inner.onDrawEye(eye); return }
        val current = EGL14.eglGetCurrentContext()
        if (context != current) { release(); context = current }
        GLES30.glGetIntegerv(GLES30.GL_FRAMEBUFFER_BINDING, saved, 0)
        GLES30.glGetIntegerv(GLES30.GL_VIEWPORT, savedViewport, 0)
        if (program == 0 && !make()) { broken = true; inner.onDrawEye(eye); return }
        if (fbo == 0 || fboWidth != eye.width || fboHeight != eye.height) {
            if (!makePicture(eye.width, eye.height)) { broken = true; inner.onDrawEye(eye); return }
        }
        // The scene draws into this class's picture, the size of the eye's (and all of it: a scissor the display
        // was given, say for one eye's half of a shared buffer, must not cut this picture).
        val scissored = GLES30.glIsEnabled(GLES30.GL_SCISSOR_TEST)
        if (scissored) GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(0, 0, eye.width, eye.height)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glDepthMask(true)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        inner.onDrawEye(eye)
        // ...and the picture goes to the display through the dials.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, saved[0])
        GLES30.glViewport(savedViewport[0], savedViewport[1], savedViewport[2], savedViewport[3])
        if (scissored) GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glUseProgram(program)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffer)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, 8)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        // Over whatever the display was cleared to, as the scene itself draws (its colours carry their alpha).
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, colour)
        GLES30.glUniform2f(uTexel, 1f / eye.width, 1f / eye.height)
        GLES30.glUniform1f(uSharpen, sharpen)
        GLES30.glUniform1f(uClarity, clarity)
        GLES30.glUniform1f(uContrast, contrast)
        GLES30.glUniform1f(uGamma, gamma)
        GLES30.glUniform1f(uMono, if (mono) 1f else 0f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glUseProgram(0)
    }

    private fun make(): Boolean {
        val vs = compile(GLES30.GL_VERTEX_SHADER, VERTEX) ?: return false
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, FRAGMENT) ?: run { GLES30.glDeleteShader(vs); return false }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, vs)
        GLES30.glAttachShader(p, fs)
        GLES30.glLinkProgram(p)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            Log.w(TAG, "enhancer: the shader wouldn't link: " + GLES30.glGetProgramInfoLog(p))
            GLES30.glDeleteProgram(p)
            return false
        }
        program = p
        uTexel = GLES30.glGetUniformLocation(p, "texel")
        uSharpen = GLES30.glGetUniformLocation(p, "sharpen")
        uClarity = GLES30.glGetUniformLocation(p, "clarity")
        uContrast = GLES30.glGetUniformLocation(p, "contrast")
        uGamma = GLES30.glGetUniformLocation(p, "gamma")
        uMono = GLES30.glGetUniformLocation(p, "mono")
        GLES30.glUseProgram(p)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(p, "tex"), 0)
        GLES30.glUseProgram(0)
        // Two triangles over the whole display: x, y, u, v.
        val quad = floatArrayOf(
            -1f, -1f, 0f, 0f,  1f, -1f, 1f, 0f,  1f, 1f, 1f, 1f,
            -1f, -1f, 0f, 0f,  1f, 1f, 1f, 1f,  -1f, 1f, 0f, 1f)
        val data: FloatBuffer = ByteBuffer.allocateDirect(quad.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        data.put(quad).position(0)
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        buffer = ids[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffer)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, quad.size * 4, data, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        Log.i(TAG, "enhancer: ready")
        return true
    }

    private fun compile(type: Int, source: String): Int? {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, source)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] != 0) return s
        Log.w(TAG, "enhancer: a shader wouldn't compile: " + GLES30.glGetShaderInfoLog(s))
        GLES30.glDeleteShader(s)
        return null
    }

    // The eye-sized picture the scene draws into: colour (stored the display's way, sRGB) and depth.
    private fun makePicture(width: Int, height: Int): Boolean {
        dropPicture()
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0); colour = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, colour)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_SRGB8_ALPHA8, width, height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glGenRenderbuffers(1, ids, 0); depth = ids[0]
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, depth)
        GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT16, width, height)
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, 0)
        GLES30.glGenFramebuffers(1, ids, 0); fbo = ids[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, colour, 0)
        GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_RENDERBUFFER, depth)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, saved[0])
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            Log.w(TAG, "enhancer: the eye picture couldn't be made (status $status)")
            dropPicture()
            return false
        }
        fboWidth = width; fboHeight = height
        Log.i(TAG, "enhancer: drawing each eye through the dials at ${width}x$height")
        return true
    }

    private fun dropPicture() {
        val ids = IntArray(1)
        if (fbo != 0) { ids[0] = fbo; GLES30.glDeleteFramebuffers(1, ids, 0); fbo = 0 }
        if (colour != 0) { ids[0] = colour; GLES30.glDeleteTextures(1, ids, 0); colour = 0 }
        if (depth != 0) { ids[0] = depth; GLES30.glDeleteRenderbuffers(1, ids, 0); depth = 0 }
        fboWidth = 0; fboHeight = 0
    }

    private fun release() {
        if (context == null) { program = 0; buffer = 0; fbo = 0; colour = 0; depth = 0; return }
        dropPicture()
        val ids = IntArray(1)
        if (buffer != 0) { ids[0] = buffer; GLES30.glDeleteBuffers(1, ids, 0); buffer = 0 }
        if (program != 0) { GLES30.glDeleteProgram(program); program = 0 }
        context = null
    }

    companion object {
        private const val TAG = "XrPhone"

        private const val VERTEX = """#version 300 es
layout(location = 0) in vec2 position;
layout(location = 1) in vec2 uv;
out vec2 vUv;
void main() { vUv = uv; gl_Position = vec4(position, 0.0, 1.0); }
"""

        /*
         * The colours come in linear (the picture is sRGB, so sampling it undoes the display's curve), with their
         * alpha multiplied in, as the scene draws them. Sharpening works on those; contrast and brightness on
         * the colour as the eye sees it (the display's curve put back), then everything goes out as it came.
         */
        private const val FRAGMENT = """#version 300 es
precision mediump float;
uniform sampler2D tex;
uniform vec2 texel;
uniform float sharpen;
uniform float clarity;
uniform float contrast;
uniform float gamma;
uniform float mono;
in vec2 vUv;
out vec4 outColor;
void main() {
    vec4 c = texture(tex, vUv);
    vec3 rgb = c.rgb;
    if (sharpen > 0.0) {
        vec3 near = texture(tex, vUv + vec2(texel.x, 0.0)).rgb + texture(tex, vUv - vec2(texel.x, 0.0)).rgb
                  + texture(tex, vUv + vec2(0.0, texel.y)).rgb + texture(tex, vUv - vec2(0.0, texel.y)).rgb;
        vec3 blur = (rgb * 4.0 + near) * 0.125;
        rgb += (rgb - blur) * sharpen;
    }
    if (clarity > 0.0) {
        vec2 d = texel * 2.5;
        vec3 ring = texture(tex, vUv + vec2(d.x, 0.0)).rgb + texture(tex, vUv - vec2(d.x, 0.0)).rgb
                  + texture(tex, vUv + vec2(0.0, d.y)).rgb + texture(tex, vUv - vec2(0.0, d.y)).rgb
                  + texture(tex, vUv + d).rgb + texture(tex, vUv - d).rgb
                  + texture(tex, vUv + vec2(d.x, -d.y)).rgb + texture(tex, vUv + vec2(-d.x, d.y)).rgb;
        vec3 wide = (rgb * 2.0 + ring) * 0.1;
        rgb += (rgb - wide) * clarity;
    }
    float a = max(c.a, 0.002);
    vec3 s = clamp(rgb / a, 0.0, 1.0);
    vec3 p = pow(s, vec3(1.0 / 2.2));
    p = clamp((p - 0.5) * contrast + 0.5, 0.0, 1.0);
    p = pow(p, vec3(gamma));
    if (mono > 0.5) p = vec3(dot(p, vec3(0.299, 0.587, 0.114)));
    s = pow(p, vec3(2.2));
    outColor = vec4(s * c.a, c.a);
}
"""
    }
}
