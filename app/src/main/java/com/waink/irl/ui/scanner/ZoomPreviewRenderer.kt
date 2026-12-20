package com.waink.irl.ui.scanner

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLSurface
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES20
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Single-pass external-texture preview renderer with an optional GPU-only 2D snapshot FBO.
 *
 * No CPU readback or per-frame bitmap allocation: capturing a wide frame before a tighter
 * queued camera frame overwrites the `SurfaceTexture` is a single GPU blit (< 0.3 ms) so
 * rapid pinch-in-and-out reversals can smoothly uncrop back to wide without freezing or
 * rebounding onto stale zoomed-in frames.
 */
internal class ZoomPreviewRenderer {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private lateinit var config: EGLConfig
    private var context = EGL14.EGL_NO_CONTEXT
    private var idle = EGL14.EGL_NO_SURFACE
    private var window = EGL14.EGL_NO_SURFACE
    private var windowWidth = 0
    private var windowHeight = 0

    // External OES program (live camera SurfaceTexture -> window or snapshot FBO)
    private var oesProgram = 0
    private var oesPosition = -1
    private var oesTransform = -1
    private var oesScale = -1

    // Standard 2D texture program (wide GPU snapshot -> window)
    private var snapshotProgram = 0
    private var snapshotPosition = -1
    private var snapshotScale = -1
    private var snapshotFbo = 0
    private var snapshotTexture = 0
    private var snapshotWidth = 0
    private var snapshotHeight = 0

    private val vertices = ByteBuffer.allocateDirect(8 * Float.SIZE_BYTES)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            rewind()
        }

    fun initialize() {
        check(EGL14.eglInitialize(display, null, 0, null, 0))
        val attributes = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, IntArray(1), 0))
        config = checkNotNull(configs[0])
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
        )
        check(context != EGL14.EGL_NO_CONTEXT)
        // CameraX may supply the input texture before there is an output window.
        idle = EGL14.eglCreatePbufferSurface(
            display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
        )
        check(idle != EGL14.EGL_NO_SURFACE)
        makeCurrent(idle)

        oesProgram = buildProgram(
            vertexSource = """
                attribute vec2 position;
                uniform mat4 transform;
                uniform float scale;
                varying mediump vec2 uv;
                void main() {
                    gl_Position = vec4(position, 0.0, 1.0);
                    vec2 centered = vec2(0.5) + position * (0.5 / scale);
                    uv = (transform * vec4(centered, 0.0, 1.0)).xy;
                }
            """,
            fragmentSource = """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                uniform samplerExternalOES image;
                varying mediump vec2 uv;
                void main() {
                    gl_FragColor = texture2D(image, uv);
                }
            """
        )
        oesPosition = GLES20.glGetAttribLocation(oesProgram, "position")
        oesTransform = GLES20.glGetUniformLocation(oesProgram, "transform")
        oesScale = GLES20.glGetUniformLocation(oesProgram, "scale")
        GLES20.glUseProgram(oesProgram)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(oesProgram, "image"), 0)

        snapshotProgram = buildProgram(
            vertexSource = """
                attribute vec2 position;
                uniform float scale;
                varying mediump vec2 uv;
                void main() {
                    gl_Position = vec4(position, 0.0, 1.0);
                    uv = vec2(0.5) + position * (0.5 / scale);
                }
            """,
            fragmentSource = """
                precision mediump float;
                uniform sampler2D image;
                varying mediump vec2 uv;
                void main() {
                    gl_FragColor = texture2D(image, uv);
                }
            """
        )
        snapshotPosition = GLES20.glGetAttribLocation(snapshotProgram, "position")
        snapshotScale = GLES20.glGetUniformLocation(snapshotProgram, "scale")
        GLES20.glUseProgram(snapshotProgram)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(snapshotProgram, "image"), 0)
    }

    private fun buildProgram(vertexSource: String, fragmentSource: String): Int {
        val program = GLES20.glCreateProgram()
        attach(program, GLES20.GL_VERTEX_SHADER, vertexSource)
        attach(program, GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { GLES20.glGetProgramInfoLog(program) }
        return program
    }

    private fun attach(program: Int, type: Int, source: String) {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source.trimIndent())
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        check(status[0] != 0) { GLES20.glGetShaderInfoLog(shader) }
        GLES20.glAttachShader(program, shader)
        GLES20.glDeleteShader(shader)
    }

    fun createTexture(): Int {
        val names = IntArray(1)
        GLES20.glGenTextures(1, names, 0)
        GLES20.glBindTexture(GL_TEXTURE_EXTERNAL_OES, names[0])
        GLES20.glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return names[0]
    }

    fun deleteTexture(name: Int) = GLES20.glDeleteTextures(1, intArrayOf(name), 0)

    fun setWindow(surface: Surface, width: Int, height: Int): Boolean {
        if (!surface.isValid || width <= 0 || height <= 0) return false
        window = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        if (window == EGL14.EGL_NO_SURFACE) return windowError()
        windowWidth = width
        windowHeight = height
        makeCurrent(window)
        GLES20.glViewport(0, 0, width, height)
        if (snapshotWidth != width || snapshotHeight != height) {
            releaseSnapshotTarget()
        }
        return true
    }

    /**
     * Blits the current unscaled live camera texture into an offscreen 2D texture matching the
     * output window orientation and aspect ratio. Returns `true` if captured cleanly.
     */
    fun captureSnapshot(externalTexture: Int, matrix: FloatArray): Boolean {
        if (window == EGL14.EGL_NO_SURFACE || windowWidth <= 0 || windowHeight <= 0) return false
        if (!ensureSnapshotTarget(windowWidth, windowHeight)) return false

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, snapshotFbo)
        GLES20.glViewport(0, 0, snapshotWidth, snapshotHeight)
        drawOesQuad(externalTexture, matrix, zoom = 1f)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, windowWidth, windowHeight)
        return GLES20.glGetError() == GLES20.GL_NO_ERROR
    }

    fun draw(texture: Int, matrix: FloatArray, zoom: Float): Boolean {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, windowWidth, windowHeight)
        drawOesQuad(texture, matrix, zoom)
        check(GLES20.glGetError() == GLES20.GL_NO_ERROR)
        return EGL14.eglSwapBuffers(display, window) || windowError()
    }

    fun drawSnapshot(zoom: Float): Boolean {
        if (snapshotTexture == 0 || window == EGL14.EGL_NO_SURFACE) return false
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, windowWidth, windowHeight)
        GLES20.glUseProgram(snapshotProgram)
        GLES20.glEnableVertexAttribArray(snapshotPosition)
        GLES20.glVertexAttribPointer(snapshotPosition, 2, GLES20.GL_FLOAT, false, 0, vertices)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, snapshotTexture)
        GLES20.glUniform1f(snapshotScale, zoom)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        check(GLES20.glGetError() == GLES20.GL_NO_ERROR)
        return EGL14.eglSwapBuffers(display, window) || windowError()
    }

    private fun drawOesQuad(texture: Int, matrix: FloatArray, zoom: Float) {
        GLES20.glUseProgram(oesProgram)
        GLES20.glEnableVertexAttribArray(oesPosition)
        GLES20.glVertexAttribPointer(oesPosition, 2, GLES20.GL_FLOAT, false, 0, vertices)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GL_TEXTURE_EXTERNAL_OES, texture)
        GLES20.glUniformMatrix4fv(oesTransform, 1, false, matrix, 0)
        GLES20.glUniform1f(oesScale, zoom)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun ensureSnapshotTarget(width: Int, height: Int): Boolean {
        if (snapshotFbo != 0 && snapshotTexture != 0 && snapshotWidth == width && snapshotHeight == height) {
            return true
        }
        releaseSnapshotTarget()

        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null
        )

        val fbo = IntArray(1)
        GLES20.glGenFramebuffers(1, fbo, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0])
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex[0], 0
        )
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            GLES20.glDeleteFramebuffers(1, fbo, 0)
            GLES20.glDeleteTextures(1, tex, 0)
            return false
        }
        snapshotTexture = tex[0]
        snapshotFbo = fbo[0]
        snapshotWidth = width
        snapshotHeight = height
        return true
    }

    private fun releaseSnapshotTarget() {
        if (snapshotFbo != 0) {
            GLES20.glDeleteFramebuffers(1, intArrayOf(snapshotFbo), 0)
            snapshotFbo = 0
        }
        if (snapshotTexture != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(snapshotTexture), 0)
            snapshotTexture = 0
        }
        snapshotWidth = 0
        snapshotHeight = 0
    }

    // SurfaceView can disconnect the producer before CameraX delivers its close event.
    // Drop that window and keep the context for the replacement on resume.
    private fun windowError(): Boolean {
        val error = EGL14.eglGetError()
        if (error == EGL14.EGL_BAD_SURFACE || error == EGL14.EGL_BAD_NATIVE_WINDOW) return false
        error("EGL window failure 0x${error.toString(16)}")
    }

    private fun makeCurrent(surface: EGLSurface) {
        check(EGL14.eglMakeCurrent(display, surface, surface, context))
    }

    fun clearWindow() {
        if (window == EGL14.EGL_NO_SURFACE) return
        releaseSnapshotTarget()
        makeCurrent(idle)
        EGL14.eglDestroySurface(display, window)
        window = EGL14.EGL_NO_SURFACE
        windowWidth = 0
        windowHeight = 0
    }

    fun release() {
        if (context != EGL14.EGL_NO_CONTEXT && idle != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(display, idle, idle, context)
            releaseSnapshotTarget()
            if (oesProgram != 0) {
                GLES20.glDeleteProgram(oesProgram)
                oesProgram = 0
            }
            if (snapshotProgram != 0) {
                GLES20.glDeleteProgram(snapshotProgram)
                snapshotProgram = 0
            }
        }
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
        if (idle != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, idle)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
        EGL14.eglTerminate(display)
    }
}
