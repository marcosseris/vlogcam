package com.vlogcam.app.camera

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.util.Size
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Copies camera frames into a video encoder, cropped to [zoom]. Zooming here rather than on the
 * camera request keeps it off the ultrawide, which shares that request with the main lens.
 *
 * Frames are passed on in the sensor's own (landscape) orientation, exactly as the camera would
 * deliver them to an encoder directly, so the file's rotation tag means the same for both feeds.
 */
internal class CropRenderer(private val size: Size, encoderSurface: Surface) {

    @Volatile var zoom = 1f

    /** Until this is set, frames are taken from the camera but not encoded. */
    @Volatile var encoding = false

    /** Give this to the camera as an output. */
    lateinit var input: Surface
        private set

    private val thread = HandlerThread("larp-gl", Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var texture: SurfaceTexture? = null
    private var program = 0
    private var zoomLocation = 0
    private var active = true

    init {
        val ready = CountDownLatch(1)
        var failure: Exception? = null
        handler.post {
            try {
                setUp(encoderSurface)
            } catch (e: Exception) {
                failure = e
            } finally {
                ready.countDown()
            }
        }
        val finished = ready.await(3, TimeUnit.SECONDS)
        if (!finished || failure != null) {
            release()
            throw failure ?: IllegalStateException("Graphics setup timed out")
        }
    }

    private fun setUp(encoderSurface: Surface) {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize failed" }
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGLExt.EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) { "No recordable EGL config" }
        eglContext = EGL14.eglCreateContext(
            display, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }
        eglSurface = EGL14.eglCreateWindowSurface(display, configs[0], encoderSurface, intArrayOf(EGL14.EGL_NONE), 0)
        check(eglSurface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface failed" }
        check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, eglContext)) { "eglMakeCurrent failed" }

        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, compile(GLES20.GL_VERTEX_SHADER, VERTEX))
        GLES20.glAttachShader(program, compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT))
        GLES20.glLinkProgram(program)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
        check(linked[0] == GLES20.GL_TRUE) { "Shader link failed: ${GLES20.glGetProgramInfoLog(program)}" }
        GLES20.glUseProgram(program)
        zoomLocation = GLES20.glGetUniformLocation(program, "uZoom")

        val position = GLES20.glGetAttribLocation(program, "aPosition")
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, QUAD)
        GLES20.glViewport(0, 0, size.width, size.height)

        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, ids[0])
        for ((key, value) in listOf(
            GLES20.GL_TEXTURE_MIN_FILTER to GLES20.GL_LINEAR,
            GLES20.GL_TEXTURE_MAG_FILTER to GLES20.GL_LINEAR,
            GLES20.GL_TEXTURE_WRAP_S to GLES20.GL_CLAMP_TO_EDGE,
            GLES20.GL_TEXTURE_WRAP_T to GLES20.GL_CLAMP_TO_EDGE,
        )) GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, key, value)

        texture = SurfaceTexture(ids[0]).also {
            it.setDefaultBufferSize(size.width, size.height)
            it.setOnFrameAvailableListener({ st -> draw(st) }, handler)
            input = Surface(it)
        }
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] == GLES20.GL_TRUE) { "Shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}" }
        return shader
    }

    private fun draw(st: SurfaceTexture) {
        try {
            st.updateTexImage()
            if (!active || !encoding) return
            GLES20.glUniform1f(zoomLocation, zoom)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            EGLExt.eglPresentationTimeANDROID(display, eglSurface, st.timestamp)
            EGL14.eglSwapBuffers(display, eglSurface)
        } catch (e: RuntimeException) {
            Log.w("VlogCam", "Dropped a main camera frame", e)
        }
    }

    /** Stops feeding the encoder, then runs [then] on the GL thread once no draw is in flight. */
    fun finish(then: () -> Unit) {
        val queued = handler.post {
            active = false
            then()
        }
        if (!queued) then()
    }

    fun release() {
        handler.post {
            active = false
            if (::input.isInitialized) input.release()
            texture?.release()
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
                EGL14.eglReleaseThread()
                // The display is shared with the UI renderer, so it must not be terminated here.
            }
        }
        thread.quitSafely()
    }

    private companion object {
        val QUAD: FloatBuffer = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

        // Row 0 of a camera buffer is the top of the picture, hence the flipped y.
        const val VERTEX = """
            attribute vec4 aPosition;
            uniform float uZoom;
            varying vec2 vTex;
            void main() {
                gl_Position = aPosition;
                vTex = vec2(0.5) + vec2(aPosition.x, -aPosition.y) * 0.5 / uZoom;
            }
        """
        const val FRAGMENT = """#extension GL_OES_EGL_image_external : require
            precision highp float;
            varying vec2 vTex;
            uniform samplerExternalOES uTexture;
            void main() { gl_FragColor = texture2D(uTexture, vTex); }
        """
    }
}
