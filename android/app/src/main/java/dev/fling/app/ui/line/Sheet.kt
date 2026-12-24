package dev.fling.app.ui.line

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Where a sheet is to be. All in dp, y down. */
class Pose {
    /** The middle of its top edge. */
    var x = 0f
    var y = 0f

    /** How far it is above where everything stands. */
    var z = 0f

    /** Turned to the right around that middle, in radians. */
    var lean = 0f

    /** How far its two top corners droop. */
    var bow = 0f

    /** How large it is, 1 for its own size, across and down. */
    var kx = 1f
    var ky = 1f

    fun set(to: Pose) {
        x = to.x
        y = to.y
        z = to.z
        lean = to.lean
        bow = to.bow
        kx = to.kx
        ky = to.ky
    }

    /** Nobody could tell the two apart. */
    fun near(to: Pose) = abs(x - to.x) + abs(y - to.y) + abs(z - to.z) + abs(bow - to.bow) < .02f &&
        abs(lean - to.lean) < .0001f && abs(kx - to.kx) + abs(ky - to.ky) < .0001f
}

/** What a sheet is held by. The rest of it comes after. */
enum class Grip {
    /** It stands in the pocket: its bottom edge is in there, and it wants to be upright. */
    Foot,

    /** Somebody has it, or has thrown it: its top edge leads. */
    Top,
}

/**
 * A sheet of paper that gives a little. Whoever has the world says where it is
 * to be, in [pose], and the paper gets there with a swing. Make it with
 * [LineWorld.add].
 */
class Sheet internal constructor(val id: Int, look: Look, at: Pose) {
    /** What is on it. Another one has to be as large as the first. */
    var look = look
        set(value) {
            if (field !== value) before = field
            field = value
        }

    /** What was on it before, for as long as the picture of [look] is not there yet. */
    internal var before: Look? = null

    internal val cloth = Cloth(look.w, look.h, min(look.w, look.h) / 18)
    val pose = Pose().apply { set(at) }
    private val was = Pose().apply { set(at) }

    var grip = Grip.Foot
        set(value) {
            if (field == value) return
            field = value
            regripped = true
        }

    /** Of two that overlap, the one with more is in front. */
    var rank = 0f

    /** It is in front of others, and throws its shadow on them too. */
    var over = false

    /** 1 without what is written on it. Large letters that something else cuts off only make noise. */
    var hush = 0f

    /** The number on it, for the ones that go together, and how much of its badge there is. */
    var number = 0
    val badge = Spring(0f, 520f, 26f)

    /** The part of it that is to be seen, as left, top, width and height from 0 to 1, and how round its corners are, in dp. */
    val crop = floatArrayOf(0f, 0f, 1f, 1f)
    var round = 0f

    /** How much of a shadow it has. */
    var shadow = 1f

    /** The world lets go of it before the next frame. */
    var gone = false

    /** Moves on by itself: see [LineWorld.moving]. */
    internal var asleep = false
        private set

    /** For the renderer: its points are not where they were. */
    internal var dirty = true

    private val w = look.w
    private val h = look.h
    private val phase = id * 7.31f % 60

    // Where each point is with nothing going on.
    private val rx = FloatArray(cloth.n)
    private val ry = FloatArray(cloth.n)

    // How far the held edge still is from where it is to be held.
    private val ox = FloatArray(cloth.row)
    private val oy = FloatArray(cloth.row)
    private val oz = FloatArray(cloth.row)
    private var astray = 0f
    private var regripped = false
    private var quiet = 0f

    init {
        lay()
    }

    /** The first point of the edge it is held by. */
    private val held get() = if (grip == Grip.Foot) cloth.n - cloth.row else 0

    fun wake() {
        asleep = false
        quiet = 0f
    }

    /** Is where [pose] says at once, flat and without any swing. */
    fun lay() {
        val c = cloth
        was.set(pose)
        c.kx = pose.kx
        c.ky = pose.ky
        rest()
        rx.copyInto(c.x)
        ry.copyInto(c.y)
        c.z.fill(FLOOR + pose.z)
        c.still()
        astray = 0f
        regripped = false
        dirty = true
        wake()
    }

    private fun rest() {
        val c = cloth
        val cos = cos(pose.lean)
        val sin = sin(pose.lean)
        for (i in 0 until c.n) {
            val u = c.u[i] * pose.kx
            val droop = 2 * c.u[i] / w
            val v = c.v[i] * pose.ky + pose.bow * droop * droop
            rx[i] = pose.x + u * cos - v * sin
            ry[i] = pose.y + u * sin + v * cos
        }
    }

    /** Whether [x], [y] is on it. */
    fun covers(x: Float, y: Float): Boolean {
        val dx = x - pose.x
        val dy = y - pose.y
        val cos = cos(pose.lean)
        val sin = sin(pose.lean)
        val u = dx * cos + dy * sin
        val v = dy * cos - dx * sin
        return abs(u) <= w * pose.kx / 2 && v >= 0 && v <= h * pose.ky
    }

    internal fun step(steps: Int, world: LineWorld) {
        val dt = steps * STEP
        if (world.flat) badge.jump(badge.to) else badge.step(dt)
        badge.settle(.002f)
        val moved = !pose.near(was) || regripped
        if (world.flat) {
            if (moved || !asleep) lay()
            asleep = true
            return
        }
        if (moved || world.gusts.isNotEmpty()) wake()
        if (asleep) return
        dirty = true
        quiet += dt
        goAlong(dt)
        val c = cloth
        c.bend = if (grip == Grip.Foot) .16f else .09f
        c.shear = .42f
        for (s in 0 until steps) {
            // The air changes slowly enough to be asked every other step.
            if (s % 2 == 0) blow(world)
            c.step(.9985f)
            hold()
            settle()
        }
        c.calm(.3f)
        if (!(c.x[0] + c.y[c.n / 2] + c.z[c.row] + c.x[c.n - 1]).isFinite()) {
            world.tangled++
            lay()
        }
        if (quiet > REST) {
            var far = 0f
            for (i in 0 until c.n step 3) far = max(far, abs(c.x[i] - c.px[i]) + abs(c.y[i] - c.py[i]) + abs(c.z[i] - c.pz[i]))
            if (far < .02f) asleep = true
        }
    }

    /** When it is moved, the paper goes nearly all the way at once. What is left makes it swing. */
    private fun goAlong(dt: Float) {
        val c = cloth
        val carry = if (grip == Grip.Foot) .93f else .985f
        // Where everything was to be, to see how far that has moved.
        rx.copyInto(c.ax)
        ry.copyInto(c.ay)
        c.kx = pose.kx
        c.ky = pose.ky
        rest()
        val rise = (pose.z - was.z) * carry
        for (i in 0 until c.n) {
            val mx = (rx[i] - c.ax[i]) * carry
            val my = (ry[i] - c.ay[i]) * carry
            c.x[i] += mx
            c.px[i] += mx
            c.y[i] += my
            c.py[i] += my
            c.z[i] += rise
            c.pz[i] += rise
        }
        was.set(pose)
        if (regripped) {
            // From here on another edge is held, and that may be a little off.
            regripped = false
            val o = held
            for (q in 0 until c.row) {
                ox[q] = c.x[o + q] - rx[o + q]
                oy[q] = c.y[o + q] - ry[o + q]
                oz[q] = c.z[o + q] - FLOOR - pose.z
            }
            astray = 1f
        }
        astray = if (astray < .002f) 0f else astray * left(26f, dt)
    }

    private fun hold() {
        val c = cloth
        val o = held
        val z = FLOOR + pose.z
        for (q in 0 until c.row) {
            val i = o + q
            c.x[i] = rx[i] + ox[q] * astray
            c.y[i] = ry[i] + oy[q] * astray
            c.z[i] = z + oz[q] * astray
            c.px[i] = c.x[i]
            c.py[i] = c.y[i]
            c.pz[i] = c.z[i]
        }
        c.reach(o)
        for (i in 0 until c.n) if (c.z[i] < WALL) {
            c.z[i] = WALL
            c.pz[i] = WALL
        }
    }

    /** Paper wants to be flat all the time, and once nothing goes on it is. */
    private fun settle() {
        val c = cloth
        val o = held
        val a = (if (grip == Grip.Foot) .012f else .007f) + .02f * smooth(.15f, 1f, quiet)
        val b = a * 2.4f
        val z = FLOOR + pose.z
        for (i in 0 until c.n) {
            if (i >= o && i < o + c.row) continue
            c.x[i] += (rx[i] - c.x[i]) * a
            c.y[i] += (ry[i] - c.y[i]) * a
            c.z[i] += (z - c.z[i]) * a * .8f
            c.px[i] += (c.x[i] - c.px[i]) * b
            c.py[i] += (c.y[i] - c.py[i]) * b
            c.pz[i] += (c.z[i] - c.pz[i]) * b
        }
    }

    private fun blow(world: LineWorld) {
        val c = cloth
        val x = c.x
        val y = c.y
        val z = c.z
        val s = c.row
        val t = world.time
        val foot = grip == Grip.Foot
        // What stands is drawn upwards, or it would sink into itself.
        val gx = if (foot) sin(pose.lean) * LIFT else 0f
        val gy = if (foot) -cos(pose.lean) * LIFT else FALL
        val thick = if (foot) .55f else .8f
        val idle = 26f * (1 - smooth(.2f, REST, quiet))
        var i = 0
        for (j in 0..c.ny) for (q in 0..c.nx) {
            val l = if (q > 0) i - 1 else i
            val r = if (q < c.nx) i + 1 else i
            val u = if (j > 0) i - s else i
            val d = if (j < c.ny) i + s else i
            val ax = x[r] - x[l]
            val ay = y[r] - y[l]
            val az = z[r] - z[l]
            val bx = x[d] - x[u]
            val by = y[d] - y[u]
            val bz = z[d] - z[u]
            var nx = ay * bz - az * by
            var ny = az * bx - ax * bz
            var nz = ax * by - ay * bx
            val il = 1 / (kotlin.math.sqrt(nx * nx + ny * ny + nz * nz) + 1e-6f)
            nx *= il
            ny *= il
            nz *= il
            val vx = (x[i] - c.px[i]) / STEP
            val vy = (y[i] - c.py[i]) / STEP
            val vz = (z[i] - c.pz[i]) / STEP
            var wx = 0f
            var wy = 0f
            var wz = if (idle > 0) idle * Air.at(x[i] / 210 + t * .33f + phase, y[i] / 260 - t * .21f) else 0f
            for (g in world.gusts) {
                val ex = x[i] - g.x
                val ey = y[i] - g.y
                val f = g.f * exp(-(ex * ex + ey * ey) / (g.r * g.r))
                if (f < .004f) continue
                wx += g.vx * f
                wy += g.vy * f
                wz += hypot(g.vx, g.vy) * f * (.12f + .9f * Air.at(x[i] / 88 + g.seed, y[i] / 120 - t * 5))
            }
            // Air pushes a sheet from the front, hardly along it.
            val across = (wx - vx) * nx + (wy - vy) * ny + (wz - vz) * nz
            val f = across * min(26f, .0052f * abs(across) + 2.1f) * thick
            c.ax[i] = f * nx + (wx - vx) * .35f + gx
            c.ay[i] = f * ny + gy - vy * .12f
            c.az[i] = f * nz - vz * .6f
            i++
        }
    }

    internal companion object {
        /** How far everything stands off the wall. What is this far off it is drawn as large as it is. */
        const val FLOOR = 24f

        /** Nothing gets nearer to the wall than this. */
        const val WALL = 3f

        /** What draws a standing sheet up, and one that is held by its top down. */
        const val LIFT = 1500f
        const val FALL = 2600f

        /** Seconds after which nothing goes on any more. */
        const val REST = 1f
    }
}
