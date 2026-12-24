package dev.fling.app.ui.line

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.util.Log
import android.view.Surface

/** The line's own OpenGL context, which outlives the surfaces it draws into. */
internal class Egl {
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE

    /** What Android wants drawn into. It is still good when the context is lost. */
    private var window: Surface? = null

    /** Whether the surface smooths edges itself. If not, the renderer has to. */
    var smooths = false
        private set

    val hasSurface get() = surface != EGL14.EGL_NO_SURFACE

    /** There is a place to draw into, and no context for it. */
    val lost get() = window != null && !hasSurface

    /** Draws into [into] from now on. True if the context is a new one. */
    fun attach(into: Surface): Boolean {
        window = into
        return begin()
    }

    /** Makes everything anew after the context was lost. True if there is a context again, which has nothing in it. */
    fun again(): Boolean = lost && window!!.isValid && begin() && hasSurface

    private fun begin(): Boolean {
        release()
        val fresh = context == EGL14.EGL_NO_CONTEXT
        if (fresh) start()
        surface = EGL14.eglCreateWindowSurface(display, config, window, intArrayOf(EGL14.EGL_NONE), 0)
        if (!hasSurface || !EGL14.eglMakeCurrent(display, surface, surface, context)) {
            Log.w(TAG, "No surface to draw into: ${EGL14.eglGetError()}")
            // It may have been lost while nothing was drawn. The next try starts from the beginning.
            forget()
        }
        return fresh
    }

    fun detach() {
        window = null
        release()
    }

    private fun release() {
        if (!hasSurface) return
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, surface)
        surface = EGL14.EGL_NO_SURFACE
    }

    /** Shows what was drawn. False if the context was lost and everything has to be made again. */
    fun show(): Boolean {
        if (EGL14.eglSwapBuffers(display, surface)) return true
        val why = EGL14.eglGetError()
        Log.w(TAG, "Could not show a frame: $why")
        if (why == EGL14.EGL_CONTEXT_LOST) {
            forget()
            return false
        }
        return true
    }

    /** The context is gone with all that was in it. */
    fun forget() {
        release()
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        context = EGL14.EGL_NO_CONTEXT
    }

    fun end() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        detach()
        forget()
        EGL14.eglReleaseThread()
    }

    private fun start() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(display, version, 0, version, 1)
        config = choose(samples = 4)
        smooths = config != null
        if (config == null) config = choose(samples = 0)
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0,
        )
    }

    private fun choose(samples: Int): EGLConfig? {
        val want = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, 16,
            EGL14.EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0, EGL14.EGL_SAMPLES, samples,
            EGL14.EGL_NONE,
        )
        val found = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        EGL14.eglChooseConfig(display, want, 0, found, 0, 1, count, 0)
        return if (count[0] > 0) found[0] else null
    }

    private companion object {
        const val TAG = "FlingLine"
    }
}
