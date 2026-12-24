package dev.fling.app.ui.line

import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow

/**
 * The cloth is worked out in steps of this many seconds, whatever the screen
 * does, so it moves the same at 30, 60 and 120 frames a second.
 */
const val STEP = 1f / 360f

/** The most steps taken in one go. One frame at 120 a second is exactly this. */
const val SLICE = 3

internal fun smooth(a: Float, b: Float, v: Float): Float {
    val t = ((v - a) / (b - a)).coerceIn(0f, 1f)
    return t * t * (3 - 2 * t)
}

/** What is left after [dt] seconds of something that dies away at [rate]. */
internal fun left(rate: Float, dt: Float): Float = exp(-dt * rate)

/** A value on a spring. [x] is where it is, [to] where it is going. */
class Spring(x: Float = 0f, var k: Float = 200f, var c: Float = 20f) {
    var x = x
    var v = 0f
    var to = x

    val still get() = x == to && v == 0f

    fun jump(at: Float) {
        x = at
        to = at
        v = 0f
    }

    fun step(dt: Float) {
        if (still) return
        val n = max(1, kotlin.math.ceil(dt / .004f - 1e-4f).toInt())
        val h = dt / n
        repeat(n) {
            v += (k * (to - x) - c * v) * h
            x += v * h
        }
    }

    /** Ends the last crawl, once nobody could see it: [near] is in the value's own unit. */
    fun settle(near: Float) {
        if (kotlin.math.abs(to - x) < near && kotlin.math.abs(v) < near * 12) jump(to)
    }
}

/** A push of air. It blows from [x], [y] towards [vx], [vy] and dies away over [life] seconds. */
class Gust(var x: Float, var y: Float, val vx: Float, val vy: Float, val r: Float, val life: Float, val seed: Float) {
    var f = 1f
        private set
    private var t = 0f
    val over get() = t >= life

    fun step(dt: Float) {
        t += dt
        f = max(0f, 1 - t / life).pow(1.6f)
        x += vx * dt * .5f
        y += vy * dt * .5f
    }
}

/** Smooth noise from -1 to 1, always the same. It is what keeps air from being even. */
internal object Air {
    private val noise: FloatArray

    init {
        var s = 77
        noise = FloatArray(4096) {
            s += 0x6d2b79f5
            var t = (s xor (s ushr 15)) * (1 or s)
            t = t + (t xor (t ushr 7)) * (61 or t) xor t
            ((t xor (t ushr 14)).toUInt().toDouble() / 4294967296.0 * 2 - 1).toFloat()
        }
    }

    fun at(x: Float, y: Float): Float {
        val xi = floor(x).toInt()
        val yi = floor(y).toInt()
        var fx = x - xi
        var fy = y - yi
        fx = fx * fx * (3 - 2 * fx)
        fy = fy * fy * (3 - 2 * fy)
        val a = xi and 63
        val b = (xi + 1) and 63
        val c = (yi and 63) shl 6
        val d = ((yi + 1) and 63) shl 6
        return (noise[c + a] * (1 - fx) + noise[c + b] * fx) * (1 - fy) +
            (noise[d + a] * (1 - fx) + noise[d + b] * fx) * fy
    }
}
