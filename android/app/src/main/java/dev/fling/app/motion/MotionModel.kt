package dev.fling.app.motion

import dev.fling.app.FlingConfig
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
 * The room's directions here are east, north and up. With the game rotation
 * vector "north" is wherever the phone happened to face when the sensor was
 * switched on, and it wanders as the gyroscope drifts. Flick detection does
 * not mind: it only ever uses differences in direction. Aiming does mind,
 * which is what the compass anchor further down is for.
 */
class MotionModel(
    /** Called on a flick with its strength (0 to 1) and where the phone was aimed. */
    private val onFlick: (strength: Float, aimedAt: Angles?) -> Unit,
    private val onPull: () -> Unit,
) {
    /** 0, 1, 2 or 3: how many quarter turns the screen is rotated (Surface.ROTATION_*). */
    var screenRotation: Int = 0

    val detector = GestureDetector(
        onFlick = { strength, _ -> onFlick(strength, aimForThrow()) },
        onPull = onPull,
    )

    /** The latest smoothed aim, or null before the first reading. */
    var aim: Angles? = null
        private set

    /** The same before any smoothing. A grab does its own. */
    var rawAim: Angles? = null
        private set

    /** How the phone is tilted, each -1 to 1, for the card's lean. */
    var tiltRight = 0f
        private set
    var tiltBack = 0f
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
    private var lastAccelMs = 0L

    /** The aim the last time the phone was held still, and when that was. */
    var steadyAim: Angles? = null
        private set
    private var steadyAtMs = 0L

    /** Recent aims with their times, oldest first, for [aimBeforeTap]. */
    private val recent = ArrayDeque<Pair<Long, Angles>>()

    // ---- the compass anchor -------------------------------------------------
    //
    // The gyroscope's idea of "which way is north" is smooth but has two
    // faults: it creeps, by a degree or so a minute, and it starts from
    // somewhere new every time the sensor is switched on, which happens
    // whenever the app comes back to the front. Either one makes a
    // calibration go stale.
    //
    // The compass has the opposite character: its north is the same today
    // and tomorrow, but it twitches, and a speaker or a monitor stand bends
    // it. So the two are combined. The aim moves with the gyroscope, and the
    // angle between gyroscope-north and compass-north ([yawOffset]) is
    // measured when the sensors come on and then followed slowly. The
    // result is as smooth as the gyroscope and as lasting as the compass.
    //
    // The compass is read straight from the magnetometer, not from Android's
    // own compass-backed rotation vector: that one blends the compass in
    // gradually, so for the first seconds after it is switched on it is
    // still on its way to the right answer. A raw reading is right at once,
    // only noisy, and averaging takes care of noise.

    /** Added to the gyroscope's yaw to give the yaw everything else sees. */
    var yawOffset = 0f
        private set

    /**
     * True once [yawOffset] has been measured, so yaw means the same thing
     * it meant the last time the app ran. A calibration made while this is
     * true can be kept for good.
     */
    var anchored = false
        private set

    /**
     * Set when the phone's main rotation sensor already includes the
     * compass. There is then nothing to combine.
     */
    var compassBuiltIn = false
        set(value) {
            field = value
            if (value) anchored = true
        }

    /** While true the anchor stands still, so nothing shifts under a held marker. */
    var anchorFrozen = false

    /** Called when the anchor is first measured, with how far yaw just jumped. */
    var onAnchored: ((shift: Float) -> Unit)? = null

    /** The latest gyroscope-only direction, before the offset is added. */
    private var gyroAim: Angles? = null

    /** Which way the phone points by the compass alone, for the diary. NaN until known. */
    var compassYaw = Float.NaN
        private set

    /** Whether the last compass reading was believed. */
    var compassTrusted = false
        private set

    private val seed = ArrayList<Float>()
    private var seedStartMs = 0L
    private var anchoredAtMs = 0L
    private var lastAnchorMs = 0L

    /** Forgets everything, for when the sensors have been off. */
    fun reset() {
        aim = null
        rawAim = null
        steadyAim = null
        lastRotationMs = 0L
        recent.clear()
        gyroAim = null
        seed.clear()
        compassYaw = Float.NaN
        compassTrusted = false
        if (!compassBuiltIn) {
            // The gyroscope's north may be somewhere new when it comes back.
            yawOffset = 0f
            anchored = false
        }
    }

    /**
     * A magnetometer reading: the magnetic field along the phone's three
     * axes, in microtesla, and Android's verdict on it ([accuracy], 0 to 3).
     * It is never used to aim, only to measure and slowly correct
     * [yawOffset].
     */
    fun onMagneticField(values: FloatArray, accuracy: Int, timeMs: Long) {
        if (!FlingConfig.COMPASS_ANCHOR || compassBuiltIn) return
        val gyro = gyroAim ?: return

        // The field in the room's east, north and up, using the gyroscope's
        // matrix. That takes the phone's tilt out, whichever way it is held.
        val east = matrix[0] * values[0] + matrix[1] * values[1] + matrix[2] * values[2]
        val north = matrix[3] * values[0] + matrix[4] * values[1] + matrix[5] * values[2]
        val up = matrix[6] * values[0] + matrix[7] * values[1] + matrix[8] * values[2]
        val level = sqrt(east * east + north * north)
        val strength = sqrt(level * level + up * up)

        // The earth's field is 25 to 65 microtesla everywhere people live.
        // Far outside that a magnet is close and the direction is bent. And
        // it needs a level part to point anywhere at all.
        compassTrusted = accuracy >= MIN_COMPASS_ACCURACY &&
            strength in FlingConfig.COMPASS_FIELD_MIN..FlingConfig.COMPASS_FIELD_MAX &&
            level >= MIN_LEVEL_FIELD
        if (!compassTrusted) return

        // Where magnetic north lies in the gyroscope's frame. Taking it off
        // the gyroscope's yaw gives a yaw measured from magnetic north.
        val magneticNorth = atan2(east, north)
        val difference = wrap(-magneticNorth)
        compassYaw = wrap(gyro.yaw + difference)

        if (!anchored) {
            // A third of a second of readings, averaged, gives the starting
            // offset. Angles are averaged as points on a circle so that
            // 179° and -179° come out as 180°, not 0°.
            if (turnRate > MAX_ANCHOR_TURN_RATE) {
                seed.clear()
                return
            }
            if (seed.isEmpty()) seedStartMs = timeMs
            seed += difference
            if (timeMs - seedStartMs < FlingConfig.COMPASS_SEED_MS || seed.size < 5) return
            val measured = atan2(seed.sumOf { sin(it).toDouble() }.toFloat(), seed.sumOf { cos(it).toDouble() }.toFloat())
            // Right after they are switched on, sensors can take a moment
            // to settle. Readings that disagree among themselves are not a
            // measurement yet: start the third of a second again.
            val settled = seed.all { kotlin.math.abs(wrap(it - measured)) < SEED_AGREEMENT }
            seed.clear()
            if (!settled) return
            val shift = wrap(measured - yawOffset)
            yawOffset = measured
            anchored = true
            anchoredAtMs = timeMs
            lastAnchorMs = timeMs
            // Everything remembered so far was in the old frame.
            aim = null
            steadyAim = steadyAim?.let { Angles(wrap(it.yaw + shift), it.pitch) }
            recent.clear()
            onAnchored?.invoke(shift)
            return
        }

        val dt = ((timeMs - lastAnchorMs) / 1000f).coerceIn(0f, 0.5f)
        lastAnchorMs = timeMs
        // While the phone swings round, the two sensors' readings are a few
        // milliseconds apart and their difference means little.
        if (anchorFrozen || turnRate > MAX_ANCHOR_TURN_RATE) return

        // Follow more slowly as readings pile up: the time constant is a
        // third of the time since the anchor was set, up to the limit in
        // FlingConfig.
        //
        // The first seconds are different. Some gyroscopes are still
        // sliding into place after being switched on, and take their north
        // with them. A large gap between the two sensors that early is the
        // gyroscope moving, not the compass being bent, so it is closed at
        // once. Later a gap that size is treated with suspicion.
        val age = (timeMs - anchoredAtMs) / 1000f
        val gap = wrap(difference - yawOffset)
        val settling = age < SETTLING_SECONDS && kotlin.math.abs(gap) > SETTLING_GAP
        val follow = if (settling) SETTLING_FOLLOW_SECONDS else (age / 3f).coerceIn(1f, FlingConfig.COMPASS_FOLLOW_SECONDS)
        val part = 1f - exp(-dt / follow)
        yawOffset = wrap(yawOffset + part * gap)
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
        fillMatrix(values, matrix)
        // Which way the top of the screen points, as the gyroscope sees it,
        // and then with the compass anchor applied.
        val gyro = directionOf(matrix)
        gyroAim = gyro
        val sky = sin(gyro.pitch)
        val raw = Angles(yaw = wrap(gyro.yaw + yawOffset), pitch = gyro.pitch)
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
        recent.addLast(timeMs to smooth)
        while (recent.size > 1 && timeMs - recent.first().first > RECENT_MS) recent.removeFirst()

        // Remember the aim whenever the phone is held still. A flick starts
        // with a wind-up that swings the phone away from the target, so the
        // steady aim from just before is the one that counts.
        if (turnRate < FlingConfig.STEADY_TURN_RATE && push < FlingConfig.STEADY_ACCEL) {
            steadyAim = smooth
            steadyAtMs = timeMs
        }

        // "Straight up in the room", seen from the phone, is the matrix's
        // bottom row. Its sideways and lengthways parts say how the phone is
        // tilted.
        val right = screenRight()
        tiltRight = matrix[6] * right[0] + matrix[7] * right[1] + matrix[8] * right[2]
        tiltBack = sky
    }

    /** A linear acceleration reading (gravity already removed), in m/s². */
    fun onAccel(values: FloatArray, timeMs: Long) {
        lastAccelMs = timeMs
        push = sqrt(values[0] * values[0] + values[1] * values[1] + values[2] * values[2])

        // The same acceleration, in the room's east and north.
        val east = matrix[0] * values[0] + matrix[1] * values[1] + matrix[2] * values[2]
        val north = matrix[3] * values[0] + matrix[4] * values[1] + matrix[5] * values[2]

        // "Toward the screen" is the level direction of the steady aim. The
        // matrix is the gyroscope's, so the anchor's offset comes off again.
        val heading = (steadyAim ?: aim ?: return).yaw - yawOffset
        val toward = east * sin(heading) + north * cos(heading)

        detector.onSample(toward, push, timeMs)
    }

    /**
     * Where a throw should land: the last steady aim, if it is recent.
     * Otherwise the phone has been moving for a while and the current aim is
     * the best there is.
     */
    private fun aimForThrow(): Angles? {
        val steady = steadyAim
        val recent = steady != null && lastAccelMs - steadyAtMs <= FlingConfig.STEADY_AIM_MAX_AGE_MS
        return if (recent) steady else aim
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
        /** Radians a second. Faster than this the anchor waits. */
        const val MAX_ANCHOR_TURN_RATE = 1.5f

        /** Android's SENSOR_STATUS_ACCURACY_MEDIUM. Below it the compass wants recalibrating. */
        const val MIN_COMPASS_ACCURACY = 2

        /** Microtesla of level field needed for a direction. Near the poles there is less. */
        const val MIN_LEVEL_FIELD = 8f

        /** About 2.5 degrees. The readings that set the anchor must agree this closely. */
        const val SEED_AGREEMENT = 0.045f

        /** For this long after the anchor is set, a large gap is closed quickly. */
        const val SETTLING_SECONDS = 12f

        /** About 3 degrees: what counts as a large gap while settling. */
        const val SETTLING_GAP = 0.05f

        /** The time constant used to close it. */
        const val SETTLING_FOLLOW_SECONDS = 0.12f

        const val RECENT_MS = 900L
        const val TAP_WINDOW_START_MS = 450L
        const val TAP_WINDOW_END_MS = 120L
    }

    /**
     * The screen's up direction as a direction on the phone itself, where
     * x is toward the phone's right edge and y toward its top edge when it
     * is held upright. Rotating the screen changes which edge is "up".
     */
    private fun screenUp(): FloatArray = when (screenRotation) {
        1 -> floatArrayOf(-1f, 0f, 0f)
        2 -> floatArrayOf(0f, -1f, 0f)
        3 -> floatArrayOf(1f, 0f, 0f)
        else -> floatArrayOf(0f, 1f, 0f)
    }

    private fun screenRight(): FloatArray = when (screenRotation) {
        1 -> floatArrayOf(0f, 1f, 0f)
        2 -> floatArrayOf(-1f, 0f, 0f)
        3 -> floatArrayOf(0f, -1f, 0f)
        else -> floatArrayOf(1f, 0f, 0f)
    }
}
