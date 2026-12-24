package dev.fling.app.ui.line

/**
 * The finger's path. Samples come when the touch screen has them and frames
 * when the display wants them; this says where the finger was at the moment
 * a frame stands for, so that what it holds moves as evenly as it does.
 * Times are seconds, places dp.
 */
class Finger {
    private val t = DoubleArray(KEEP)
    private val px = FloatArray(KEEP)
    private val py = FloatArray(KEEP)
    private var n = 0

    var x = 0f
        private set
    var y = 0f
        private set

    fun down(at: Double, x: Float, y: Float) {
        n = 0
        add(at, x, y)
        this.x = x
        this.y = y
    }

    fun add(at: Double, x: Float, y: Float) {
        if (n > 0 && at <= t[n - 1]) {
            px[n - 1] = x
            py[n - 1] = y
            return
        }
        if (n == KEEP) {
            t.copyInto(t, 0, 1)
            px.copyInto(px, 0, 1)
            py.copyInto(py, 0, 1)
            n--
        }
        t[n] = at
        px[n] = x
        py[n] = y
        n++
    }

    /** Sets [x] and [y] to where it was at [at], or is by now if it has moved on evenly. */
    fun look(at: Double) {
        val last = n - 1
        if (last < 0) return
        if (last == 0 || at <= t[0]) return set(0)
        var i = last
        while (i > 1 && t[i - 1] > at) i--
        val span = t[i] - t[i - 1]
        // Two samples very close or very far apart say nothing about speed.
        if (at > t[last] && (span < .002 || span > .02)) return set(last)
        val f = ((minOf(at, t[last] + minOf(AHEAD, span / 2)) - t[i - 1]) / span).toFloat()
        x = px[i - 1] + (px[i] - px[i - 1]) * f
        y = py[i - 1] + (py[i] - py[i - 1]) * f
    }

    /** Sets [x] and [y] to the last sample itself. */
    fun end() = set(n - 1)

    private fun set(i: Int) {
        if (i < 0) return
        x = px[i]
        y = py[i]
    }

    /** Its speed at the end, dp a second. Nothing if it lay still before it was lifted. */
    fun speed(out: FloatArray) {
        out[0] = 0f
        out[1] = 0f
        if (n < 2) return
        val last = n - 1
        var i = last
        while (i > 0 && t[last] - t[i - 1] < SPAN) i--
        val dt = maxOf(1 / 60.0, t[last] - t[i]).toFloat()
        out[0] = (px[last] - px[i]) / dt
        out[1] = (py[last] - py[i]) / dt
    }

    private companion object {
        const val KEEP = 48
        const val AHEAD = .008
        const val SPAN = .055
    }
}
