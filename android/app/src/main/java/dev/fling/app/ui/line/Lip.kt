package dev.fling.app.ui.line

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * The lip of the pocket: a cord from one side of the screen to the other,
 * tied higher than its middle is. It can be pulled down anywhere, is hit by
 * what falls into the pocket, and carries that along as a wave.
 *
 * All in dp, y down.
 */
class Lip(width: Float) {
    var width = width
        private set
    val n = 71
    val x0 = -OVER
    var dx = 0f
        private set

    /** How high its middle is when nothing pulls at it, and how much higher it is at the sides of the screen. */
    var level = 0f
    var bend = 0f

    /** How much of [level] is the weight of what stands in the pocket. */
    var load = 0f

    /** How far each point is away from that. */
    private val d = FloatArray(n)
    private val v = FloatArray(n)
    private var stillFor = 0f

    private var tugged = false
    private var tugX = 0f
    private var tugY = 0f

    /** It does not swing. Whether it is being moved is for whoever moves it to know. */
    val still get() = !tugged && stillFor > .1f

    init {
        resize(width)
    }

    fun resize(to: Float) {
        width = to
        dx = (to + 2 * OVER) / (n - 1)
        d.fill(0f)
        v.fill(0f)
        stillFor = 0f
    }

    /** The height of point [i] of the cord. */
    fun point(i: Int): Float = shape(x0 + i * dx) + d[i]

    fun at(x: Float): Float {
        val q = min(max((x - x0) / dx, 0f), n - 1.001f)
        val i = q.toInt()
        val f = q - i
        return shape(x) + d[i] * (1 - f) + d[i + 1] * f
    }

    private fun shape(x: Float): Float {
        val u = 2 * x / width - 1
        return level - bend * u * u
    }

    /** Knocks it at [x], over [half] to each side, by [by] dp a second. Down is positive. */
    fun hit(x: Float, half: Float, by: Float) {
        for (i in 1 until n - 1) {
            val u = (x0 + i * dx - x) / half
            if (abs(u) < 1.8f) v[i] += by * exp(-u * u * 1.4f)
        }
        stillFor = 0f
    }

    /** A thumb has it at [x] and pulls it [down]. */
    fun tug(x: Float, down: Float) {
        tugged = true
        tugX = x
        tugY = down
        stillFor = 0f
    }

    fun letGo() {
        if (!tugged) return
        tugged = false
        stillFor = 0f
    }

    fun step(steps: Int, flat: Boolean) {
        if (flat) {
            d.fill(0f)
            v.fill(0f)
            stillFor = 1f
            return
        }
        if (still) return
        // How fast a wave runs along it. The number of small steps this needs
        // does not depend on the width.
        val c = 2 * (n - 1) * dx * TUNE
        val m = steps * ceil(STEP * c / dx / .7f).toInt()
        val h = steps * STEP / m
        val k = c * c / dx / dx
        repeat(m) {
            var before = v[0]
            for (i in 1 until n - 1) {
                val was = v[i]
                v[i] = was + (k * (d[i - 1] + d[i + 1] - 2 * d[i]) - DAMP * was + 260 * (before + v[i + 1] - 2 * was)) * h
                before = was
            }
            if (tugged) for (i in 1 until n - 1) {
                // It gives way around the thumb, and not only right under it.
                val u = (x0 + i * dx - tugX) / width
                val w = exp(-24 * u * u)
                if (w > .1f) v[i] += ((tugY * w - d[i]) * .06f / h - v[i]) * w
            }
            for (i in 1 until n - 1) d[i] += v[i] * h
        }
        var fastest = 0f
        var furthest = 0f
        for (i in 1 until n - 1) {
            fastest = max(fastest, abs(v[i]))
            furthest = max(furthest, abs(d[i]))
        }
        if (!(fastest + furthest).isFinite()) {
            d.fill(0f)
            v.fill(0f)
            fastest = 0f
        }
        if (fastest < 1.5f && furthest < .1f && !tugged) stillFor += steps * STEP else stillFor = 0f
    }

    private companion object {
        /** How far it goes on past each side of the screen. */
        const val OVER = 36f

        /** Swings a second. */
        const val TUNE = 5.6f

        /** Half a front of cloth hangs from it, so it does not swing for long. */
        const val DAMP = 15f
    }
}
