package dev.fling.app.motion

import dev.fling.app.FlingConfig
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Makes sense of the raw sensor numbers: where the phone is pointing, and
 * how it is moving through the room.
 *
 * It takes the three kinds of reading as plain arrays, so it runs the same
 * on the phone and in a unit test that replays a recording.
 *
 * The room's directions here are east, north and up. "North" is wherever the
 * phone happened to face when the sensor was switched on, and it wanders by a
 * degree or so a minute as the gyroscope drifts. Flicks and grabs do not mind:
 * they only ever use differences in direction. Which computer the phone points
 * at does mind, and [Room] takes care of that.
 */
class MotionModel(
    /** Called on a flick with its strength (0 to 1). */
    private val onFlick: (strength: Float) -> Unit,
    private val onPull: () -> Unit,
    /** Called as either of them begins. [heldAim] is then where it is aimed. */
    private val onBegin: () -> Unit = {},
) {
    /** 0, 1, 2 or 3: how many quarter turns the screen is rotated (Surface.ROTATION_*). */
    var screenRotation: Int = 0

    val detector = GestureDetector(
        onFlick = { strength, _ -> onFlick(strength) },
        onPull = onPull,
        onBegin = onBegin,
    )

    /** The latest smoothed aim, or null before the first reading. */
    var aim: Angles? = null
        private set

    /** The same before any smoothing. A grab does its own. */
    var rawAim: Angles? = null
        private set

    /**
     * Turns a direction on the phone into a direction in the room. Nine
     * numbers, row by row: rows are east, north, up; columns are the phone's
     * right edge, top edge and face.
     */
    private val matrix = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)

    private var turnRate = 0f
    private var push = 0f
    private var lastRotationMs = 0L

    /** How fast the phone turns, in degrees a second. */
    val turning: Float get() = turnRate / DEGREE

    /** The phone hardly turns. */
    val still: Boolean get() = turnRate < STILL

    /**
     * Where the phone was last held out to. A flick begins by swinging the
     * phone upright, and this does not follow that. So at the moment of a
     * flick it is still where the hand was pointing, also when it had only
     * just turned there.
     */
    var heldAim: Angles? = null
        private set

    /** Recent aims with their times, oldest first, for [aimBeforeTap]. */
    private val recent = ArrayDeque<Pair<Long, Angles>>()

    /** Called when the readings had stopped for a while. Every yaw may mean something else since. */
    var onLost: (() -> Unit)? = null

    /** Forgets everything, for when the sensors have been off. */
    fun reset() {
        aim = null
        rawAim = null
        heldAim = null
        lastRotationMs = 0L
        recent.clear()
        onLost?.invoke()
    }

    /**
     * Where the phone was pointing just before a tap on its screen. The tap
     * itself knocks the phone, so the moment of the tap is the worst one to
     * measure; this averages the stretch from 450 to 120 ms before it.
     */
    fun aimBeforeTap(): Angles? {
        val now = lastRotationMs
        val calm = recent.filter { now - it.first in TAP_WINDOW_END_MS..TAP_WINDOW_START_MS }
        if (calm.size < 4) return aim
        val yaw = atan2(calm.sumOf { sin(it.second.yaw).toDouble() }.toFloat(), calm.sumOf { cos(it.second.yaw).toDouble() }.toFloat())
        val pitch = calm.map { it.second.pitch }.average().toFloat()
        return Angles(yaw, pitch)
    }

    /** A gyroscope reading: turning about the phone's three axes, in rad/s. */
    fun onGyro(values: FloatArray) {
        turnRate = sqrt(values[0] * values[0] + values[1] * values[1] + values[2] * values[2])
    }

    /**
     * A rotation vector reading: the phone's orientation as a quaternion
     * (x, y, z and, on most phones, w).
     */
    fun onRotation(values: FloatArray, timeMs: Long) {
        // Android stops the sensors of an app that is out of sight for long,
        // without a word, and may start them again from another north.
        if (lastRotationMs != 0L && timeMs - lastRotationMs > LOST_MS) reset()

        fillMatrix(values, matrix)
        // Which way the top of the screen points.
        val raw = directionOf(matrix)
        rawAim = raw

        // Smooth the aim: move part of the way to each new reading. How far
        // depends on the time since the last one, so the smoothing is the
        // same at any sensor rate. Yaw goes through wrap() so that crossing
        // ±180° does not swing all the way round.
        val dt = (timeMs - lastRotationMs) / 1000f
        lastRotationMs = timeMs
        val previous = aim
        val smooth = if (previous == null || dt <= 0f || dt > 0.25f) raw else {
            val part = 1f - exp(-dt / FlingConfig.AIM_SMOOTHING_SECONDS)
            Angles(
                yaw = wrap(previous.yaw + part * wrap(raw.yaw - previous.yaw)),
                pitch = previous.pitch + part * (raw.pitch - previous.pitch),
            )
        }
        aim = smooth
        if (raw.isLevel || isRead(raw)) heldAim = raw
        recent.addLast(timeMs to smooth)
        while (recent.size > 1 && timeMs - recent.first().first > RECENT_MS) recent.removeFirst()
    }

    /**
     * Held up for reading, the phone still faces somewhere: as long as it
     * rests, and does not lean to one side. After a yank it often stops upright
     * and leaning, and then its top edge points anywhere.
     */
    private fun isRead(aim: Angles) = still && push < CALM && aim.pitch in 0f..READING &&
        abs(matrix[if (screenRotation % 2 == 0) 6 else 7]) < LEANING

    /** A linear acceleration reading (gravity already removed), in m/s². */
    fun onAccel(values: FloatArray, timeMs: Long) {
        push = sqrt(values[0] * values[0] + values[1] * values[1] + values[2] * values[2])

        // The same acceleration, in the room's east and north.
        val east = matrix[0] * values[0] + matrix[1] * values[1] + matrix[2] * values[2]
        val north = matrix[3] * values[0] + matrix[4] * values[1] + matrix[5] * values[2]

        // "Toward the screen" is the level direction the phone is held out in.
        // It used to be where the phone was last held still, which could be
        // seconds ago, before it had turned: flicks were missed or taken for
        // yanks then.
        val heading = (heldAim ?: aim ?: return).yaw
        val toward = east * sin(heading) + north * cos(heading)

        detector.onSample(toward, push, timeMs)
    }

    /**
     * Fills [into] from a rotation vector reading (a quaternion: x, y, z
     * and, on most phones, w) with the standard quaternion-to-matrix formula.
     */
    private fun fillMatrix(values: FloatArray, into: FloatArray) {
        val x = values[0]
        val y = values[1]
        val z = values[2]
        // Some phones leave w out. It follows from the other three.
        val w = if (values.size >= 4) values[3] else sqrt((1f - x * x - y * y - z * z).coerceAtLeast(0f))
        into[0] = 1 - 2 * y * y - 2 * z * z
        into[1] = 2 * x * y - 2 * z * w
        into[2] = 2 * x * z + 2 * y * w
        into[3] = 2 * x * y + 2 * z * w
        into[4] = 1 - 2 * x * x - 2 * z * z
        into[5] = 2 * y * z - 2 * x * w
        into[6] = 2 * x * z - 2 * y * w
        into[7] = 2 * y * z + 2 * x * w
        into[8] = 1 - 2 * x * x - 2 * y * y
    }

    /**
     * Which way the top of the screen points in the room, for a matrix made
     * by [fillMatrix]. Yaw grows as the phone turns to the right; pitch
     * grows as it tips up.
     */
    private fun directionOf(m: FloatArray): Angles {
        val up = screenUp()
        val east = m[0] * up[0] + m[1] * up[1] + m[2] * up[2]
        val north = m[3] * up[0] + m[4] * up[1] + m[5] * up[2]
        val sky = m[6] * up[0] + m[7] * up[1] + m[8] * up[2]
        return Angles(yaw = atan2(east, north), pitch = asin(sky.coerceIn(-1f, 1f)))
    }

    private companion object {
        /** Radians a second, and m/s². */
        const val STILL = 0.8f
        const val CALM = 1.5f

        /** Steeper than this it is not even read any more. The other one is the sine of 9 degrees. */
        const val READING = 60f * DEGREE
        const val LEANING = 0.15f

        /** The sensor reads 200 times a second. After a gap this long it was off. */
        const val LOST_MS = 1000L

        const val RECENT_MS = 900L
        const val TAP_WINDOW_START_MS = 450L
        const val TAP_WINDOW_END_MS = 120L
    }

    /**
     * The screen's up direction as a direction on the phone itself, where
     * x is toward the phone's right edge and y toward its top edge when it
     * is held upright. Rotating the screen changes which edge is "up": at
     * Surface.ROTATION_90 the phone was turned to the left, and its right
     * edge is on top.
     */
    private fun screenUp(): FloatArray = when (screenRotation) {
        1 -> floatArrayOf(1f, 0f, 0f)
        2 -> floatArrayOf(0f, -1f, 0f)
        3 -> floatArrayOf(-1f, 0f, 0f)
        else -> floatArrayOf(0f, 1f, 0f)
    }
}
