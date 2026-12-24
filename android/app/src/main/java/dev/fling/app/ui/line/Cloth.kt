package dev.fling.app.ui.line

import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * A piece of cloth: a grid of points that remember where they were a step
 * ago, held together by links. [u], [v] are where each point is on the flat
 * cloth, from the middle of its top edge.
 */
class Cloth(val w: Float, val h: Float, cell: Float) {
    val nx = max(5, (w / cell).roundToInt())
    val ny = max(5, (h / cell).roundToInt())

    /** Points in a row. */
    val row = nx + 1
    val n = row * (ny + 1)
    val x = FloatArray(n)
    val y = FloatArray(n)
    val z = FloatArray(n)
    val px = FloatArray(n)
    val py = FloatArray(n)
    val pz = FloatArray(n)
    val ax = FloatArray(n)
    val ay = FloatArray(n)
    val az = FloatArray(n)
    val u = FloatArray(n)
    val v = FloatArray(n)

    /** How large it is, 1 for its own size, across and down. */
    var kx = 1f
    var ky = 1f

    /** How much it resists being bent, and being pulled out of square. */
    var bend = .03f
    var shear = .22f
    private var flip = false

    /** The points as the renderer wants them: with a border, four numbers each. */
    val packWidth = nx + 3
    val packHeight = ny + 3

    init {
        var i = 0
        for (j in 0..ny) for (q in 0..nx) {
            u[i] = (q / nx.toFloat() - .5f) * w
            v[i] = j / ny.toFloat() * h
            i++
        }
    }

    /** Takes all speed out of it. */
    fun still() {
        x.copyInto(px)
        y.copyInto(py)
        z.copyInto(pz)
    }

    fun step(damp: Float) {
        val hh = STEP * STEP
        move(x, px, ax, damp, hh)
        move(y, py, ay, damp, hh)
        move(z, pz, az, damp, hh)
        solve()
    }

    private fun move(p: FloatArray, was: FloatArray, a: FloatArray, damp: Float, hh: Float) {
        for (i in 0 until n) {
            val at = p[i]
            p[i] = at + (at - was[i]) * damp + a[i] * hh
            was[i] = at
        }
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun link(x: FloatArray, y: FloatArray, z: FloatArray, a: Int, b: Int, l: Float, pull: Float, push: Float) {
        val dx = x[b] - x[a]
        val dy = y[b] - y[a]
        val dz = z[b] - z[a]
        val d = sqrt(dx * dx + dy * dy + dz * dz) + 1e-9f
        val e = d - l
        val f = (if (e > 0) pull else push) * e / d
        x[a] += dx * f
        y[a] += dy * f
        z[a] += dz * f
        x[b] -= dx * f
        y[b] -= dy * f
        z[b] -= dz * f
    }

    /** Bending: draws a point towards the middle of its two neighbours. */
    @Suppress("NOTHING_TO_INLINE")
    private inline fun straighten(a: FloatArray, i: Int, p: Int, q: Int) {
        val d = (a[i] - .5f * (a[p] + a[q])) * bend * 2
        a[i] -= d
        a[p] += d * .5f
        a[q] += d * .5f
    }

    // One pass over every link. The order turns round each time, or the cloth
    // would lean to one side.
    private fun solve() {
        val x = x
        val y = y
        val z = z
        val s = row
        val lx = w / nx * kx
        val ly = h / ny * ky
        val dg = sqrt(lx * lx + ly * ly)
        val kd = shear * .5f
        flip = !flip
        if (flip) {
            for (j in 0..ny) for (i in j * s + 1 until j * s + nx) {
                straighten(x, i, i - 1, i + 1)
                straighten(y, i, i - 1, i + 1)
                straighten(z, i, i - 1, i + 1)
            }
            for (j in 0 until ny) for (i in j * s until j * s + nx) link(x, y, z, i, i + s + 1, dg, kd, kd * .5f)
            for (j in 0..ny) for (i in j * s + nx - 1 downTo j * s) link(x, y, z, i, i + 1, lx, PULL, PUSH)
        } else {
            for (i in s until n - s) {
                straighten(x, i, i - s, i + s)
                straighten(y, i, i - s, i + s)
                straighten(z, i, i - s, i + s)
            }
            for (j in 0 until ny) for (i in j * s + 1..j * s + nx) link(x, y, z, i, i + s - 1, dg, kd, kd * .5f)
            for (j in 0..ny) for (i in j * s until j * s + nx) link(x, y, z, i, i + 1, lx, PULL, PUSH)
        }
        for (i in 0 until ny * s) link(x, y, z, i, i + s, ly, PULL, PUSH)
    }

    /** Nothing is further from its own point in the held row, which begins at [held], than the cloth is long. */
    fun reach(held: Int) {
        for (i in 0 until n) {
            val o = held + i % row
            val most = kotlin.math.abs(v[i] - v[o]) * ky
            if (most == 0f) continue
            val dx = x[i] - x[o]
            val dy = y[i] - y[o]
            val dz = z[i] - z[o]
            val d = sqrt(dx * dx + dy * dy + dz * dz)
            if (d <= most) continue
            val e = (most / d - 1) * .7f
            x[i] += dx * e
            y[i] += dy * e
            z[i] += dz * e
        }
    }

    /** Evens out the speed of neighbours, which takes the shiver out and leaves the folds. */
    fun calm(c: Float) {
        even(x, px, c)
        even(y, py, c)
        even(z, pz, c)
    }

    private fun even(p: FloatArray, q: FloatArray, c: Float) {
        val s = row
        for (i in s + 1 until n - s - 1) {
            val own = p[i] - q[i]
            val mean = .25f * (
                p[i - 1] - q[i - 1] + p[i + 1] - q[i + 1] +
                    p[i - s] - q[i - s] + p[i + s] - q[i + s]
                )
            q[i] -= (mean - own) * c
        }
    }

    /** Writes the points into [out], with a border that carries the edges on. */
    fun pack(out: FloatArray) {
        val tw = packWidth
        for (j in 0..ny) {
            var i = j * row
            var o = ((j + 1) * tw + 1) * 4
            repeat(row) {
                out[o] = x[i]
                out[o + 1] = y[i]
                out[o + 2] = z[i]
                i++
                o += 4
            }
        }
        for (j in 1 until packHeight - 1) {
            carryOn(out, j * tw, j * tw + 1, j * tw + 2)
            carryOn(out, j * tw + tw - 1, j * tw + tw - 2, j * tw + tw - 3)
        }
        val last = (packHeight - 1) * tw
        for (i in 0 until tw) {
            carryOn(out, i, i + tw, i + 2 * tw)
            carryOn(out, last + i, last - tw + i, last - 2 * tw + i)
        }
    }

    private fun carryOn(out: FloatArray, o: Int, a: Int, b: Int) {
        for (c in 0 until 3) out[o * 4 + c] = 2 * out[a * 4 + c] - out[b * 4 + c]
    }

    private companion object {
        const val PULL = .5f
        const val PUSH = .25f
    }
}
