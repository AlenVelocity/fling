package dev.fling.app.ui.line

import kotlin.math.abs
import kotlin.math.roundToInt

/** The seam under the header that a print passes behind on its way out. It is only there while one does. */
class Mouth {
    /** How high its sides are. */
    var y = 0f

    /** 0 there is none, 1 it is open and its middle hangs down. */
    val open = Spring(0f, 720f, 41f)

    fun at(x: Float, width: Float): Float {
        val u = 2 * x / width - 1
        return y + open.x.coerceIn(0f, 1.2f) * HANG * (1 - u * u)
    }

    private companion object {
        const val HANG = 9f
    }
}

/**
 * The pocket, what stands in it and the air around that. Units are dp, y down,
 * z towards the person; the wall is z = 0.
 *
 * Nothing here knows about Android or about threads. On a phone it belongs to
 * the thread of [Line] and is only touched from there.
 */
class LineWorld(width: Float, height: Float) {
    var width = width
        private set
    var height = height
        private set
    var time = 0f
        private set

    /** Steps taken so far. */
    internal var ticks = 0L
        private set

    /** How often a sheet had to be laid out again because its numbers ran away. Should stay 0. */
    internal var tangled = 0
    val lip = Lip(width)
    val mouth = Mouth()
    val sheets = ArrayList<Sheet>()
    val gusts = ArrayList<Gust>()

    /** What may be wanted soon, so that its picture is there by then. */
    var soon: List<Look> = emptyList()

    /** Motion is off on this phone: everything is where it is to be at once, and flat. */
    var flat = false
        set(value) {
            field = value
            sheets.forEach { it.wake() }
        }

    private var ids = 1
    private var left = 0f
    private val timers = ArrayList<Timer>()

    private class Timer(var at: Double, val run: () -> Unit)

    // The clock timers go by. It also runs while nothing moves.
    private var clock = 0.0

    fun resize(w: Float, h: Float) {
        width = w
        height = h
        lip.resize(w)
    }

    /** A sheet that is at [at] now, flat. */
    fun add(look: Look, at: Pose): Sheet = Sheet(ids++, look, at).also { sheets += it }

    fun gust(x: Float, y: Float, vx: Float, vy: Float, r: Float = 200f, life: Float = .5f) {
        if (flat) return
        gusts += Gust(x, y, vx, vy, r, life, gusts.size * 9 + time * 3)
    }

    /** Runs [run] in [ms] milliseconds, on the same thread as everything else here. */
    fun after(ms: Long, run: () -> Unit): Any = Timer(clock + ms / 1000.0, run).also { timers += it }

    fun cancel(timer: Any?) {
        timers.removeAll { it === timer }
    }

    /** Seconds until the next [after] is due, or null. */
    val nextTimer: Double? get() = timers.minOfOrNull { it.at }?.let { maxOf(0.0, it - clock) }

    /** Lets time pass for [after] alone, while nothing moves. */
    fun wait(seconds: Double) {
        clock += seconds
        ring()
    }

    private fun ring() {
        val now = clock
        while (true) {
            val due = timers.filter { it.at <= now }.minByOrNull { it.at } ?: break
            timers.remove(due)
            // What it sets counts from when it was due, not from when we got to it.
            clock = due.at
            due.run()
        }
        clock = now
    }

    /** False once every sheet sleeps, the lip is still and the air is too. */
    val moving: Boolean
        get() = gusts.isNotEmpty() || !lip.still || !mouth.open.still || sheets.any { !it.asleep || !it.badge.still }

    /**
     * Moves everything on by [dt] seconds. [each] runs before every slice with
     * its length, for whoever says where the sheets and the lip are to be.
     */
    fun step(dt: Float, each: (Float) -> Unit = {}) {
        // A clock that stands still or goes back takes nothing back.
        if (!(dt > 0)) return
        val want = dt / STEP + left
        // Close to a whole number is a whole number: a 120 Hz screen is not
        // exactly 120 Hz, and the odd step now and then would show.
        val steps = want.roundToInt()
        left = if (abs(want - steps) < .15f) 0f else want - steps
        var togo = steps
        while (togo > 0) {
            val now = minOf(SLICE, togo)
            togo -= now
            clock += now * STEP
            ring()
            each(now * STEP)
            slice(now)
        }
    }

    private fun slice(steps: Int) {
        val dt = steps * STEP
        time += dt
        for (g in gusts) g.step(dt)
        gusts.removeAll { it.over }
        if (flat) mouth.open.jump(mouth.open.to) else mouth.open.step(dt)
        mouth.open.settle(.002f)
        lip.step(steps, flat)
        sheets.removeAll { it.gone }
        for (s in sheets) s.step(steps, this)
        ticks += steps
    }
}
