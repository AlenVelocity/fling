package dev.fling.app.ui.line

import android.opengl.GLES30
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

// What the renderer needs of OpenGL, and no more.

internal fun floats(count: Int): FloatBuffer =
    ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

/** Makes a texture and leaves it bound. */
internal fun newTexture(small: Int, large: Int): Int {
    val id = IntArray(1)
    GLES30.glGenTextures(1, id, 0)
    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[0])
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, small)
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, large)
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    return id[0]
}

/** How many ever smaller copies a texture of [w] by [h] has, itself included. */
internal fun levels(w: Int, h: Int) = 32 - Integer.numberOfLeadingZeros(maxOf(w, h))

/** Something to draw into, with its smaller copies. */
internal class Target(val w: Int, val h: Int) {
    val texture = newTexture(GLES30.GL_LINEAR_MIPMAP_LINEAR, GLES30.GL_LINEAR)
    val frame: Int

    init {
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, levels(w, h), GLES30.GL_RGBA8, w, h)
        val id = IntArray(1)
        GLES30.glGenFramebuffers(1, id, 0)
        frame = id[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frame)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture, 0)
    }

    fun delete() {
        GLES30.glDeleteFramebuffers(1, intArrayOf(frame), 0)
        GLES30.glDeleteTextures(1, intArrayOf(texture), 0)
    }
}

/**
 * A picture of the screen with four samples to a pixel, for phones whose
 * surfaces have only one.
 */
internal class SmoothTarget(private val w: Int, private val h: Int) {
    private val frame = IntArray(1)
    private val buffers = IntArray(2)

    init {
        val most = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_SAMPLES, most, 0)
        val samples = minOf(4, most[0])
        GLES30.glGenFramebuffers(1, frame, 0)
        GLES30.glGenRenderbuffers(2, buffers, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frame[0])
        buffer(0, GLES30.GL_RGBA8, samples, GLES30.GL_COLOR_ATTACHMENT0)
        buffer(1, GLES30.GL_DEPTH_COMPONENT16, samples, GLES30.GL_DEPTH_ATTACHMENT)
    }

    private fun buffer(i: Int, format: Int, samples: Int, at: Int) {
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, buffers[i])
        GLES30.glRenderbufferStorageMultisample(GLES30.GL_RENDERBUFFER, samples, format, w, h)
        GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, at, GLES30.GL_RENDERBUFFER, buffers[i])
    }

    fun fits(pw: Int, ph: Int) = pw == w && ph == h

    fun use() = GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frame[0])

    fun toScreen() {
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, frame[0])
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
        GLES30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    fun delete() {
        GLES30.glDeleteFramebuffers(1, frame, 0)
        GLES30.glDeleteRenderbuffers(2, buffers, 0)
    }
}

internal class Program(vertex: String, fragment: String) {
    private val id = GLES30.glCreateProgram()
    private val places = HashMap<String, Int>()

    init {
        for ((kind, source) in listOf(GLES30.GL_VERTEX_SHADER to vertex, GLES30.GL_FRAGMENT_SHADER to fragment)) {
            val s = GLES30.glCreateShader(kind)
            GLES30.glShaderSource(s, source)
            GLES30.glCompileShader(s)
            GLES30.glAttachShader(id, s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) Log.e(TAG, GLES30.glGetShaderInfoLog(s))
            GLES30.glDeleteShader(s)
        }
        // Two programs draw the same meshes and two the same bands, so their one input has one place.
        GLES30.glBindAttribLocation(id, 0, "a")
        GLES30.glBindAttribLocation(id, 0, "aR")
        GLES30.glLinkProgram(id)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) Log.e(TAG, GLES30.glGetProgramInfoLog(id))
    }

    private fun at(name: String) = places.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }

    fun use() = GLES30.glUseProgram(id)
    fun set(name: String, a: Float) = GLES30.glUniform1f(at(name), a)
    fun set(name: String, a: Float, b: Float) = GLES30.glUniform2f(at(name), a, b)
    fun set(name: String, a: Float, b: Float, c: Float) = GLES30.glUniform3f(at(name), a, b, c)
    fun set(name: String, a: Float, b: Float, c: Float, d: Float) = GLES30.glUniform4f(at(name), a, b, c, d)
    fun set(name: String, v: FloatArray) = GLES30.glUniform3fv(at(name), 1, v, 0)
    fun matrix(name: String, m: FloatArray) = GLES30.glUniformMatrix4fv(at(name), 1, false, m, 0)
    fun texture(name: String, unit: Int, texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(at(name), unit)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    private companion object {
        const val TAG = "FlingLine"
    }
}

/** A grid of [nx] by [ny] cells, each cut into [fine] by [fine]. */
internal class Mesh(nx: Int, ny: Int, fine: Int) {
    private val array = IntArray(1)
    private val buffers = IntArray(2)
    private val count: Int

    init {
        val w = nx * fine
        val h = ny * fine
        val at = floats((w + 1) * (h + 1) * 2)
        for (j in 0..h) for (i in 0..w) at.put(i / fine.toFloat()).put(j / fine.toFloat())
        at.flip()
        count = w * h * 6
        val index = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
        for (j in 0 until h) for (i in 0 until w) {
            val k = j * (w + 1) + i
            index.put(k).put(k + 1).put(k + w + 1).put(k + 1).put(k + w + 2).put(k + w + 1)
        }
        index.flip()
        GLES30.glGenVertexArrays(1, array, 0)
        GLES30.glGenBuffers(2, buffers, 0)
        GLES30.glBindVertexArray(array[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffers[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, at.remaining() * 4, at, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, buffers[1])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, count * 4, index, GLES30.GL_STATIC_DRAW)
        GLES30.glBindVertexArray(0)
    }

    fun draw() {
        GLES30.glBindVertexArray(array[0])
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, count, GLES30.GL_UNSIGNED_INT, 0)
    }

    fun delete() {
        GLES30.glDeleteVertexArrays(1, array, 0)
        GLES30.glDeleteBuffers(2, buffers, 0)
    }
}
