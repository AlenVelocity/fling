package dev.fling.app.motion

import dev.fling.app.FlingConfig
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Turns a stream of motion readings into two events: a flick (throw) and a
 * pull.
 *
 * This class knows nothing about Android sensors. [MotionModel] feeds it two
 * numbers per reading, and the unit tests feed it made-up and recorded ones:
 *
 *  - toward: the phone's acceleration toward the screen you are aiming at,
 *    in m/s². Negative is toward you. This is measured in the room, not
 *    along the phone, so it stays true while the phone turns in your hand.
 *  - push: how hard the phone is being accelerated in any direction, m/s².
 *    Only used for the tuning readout.
 *
 * How it works
 * ------------
 * Adding up `toward` over time gives the phone's speed toward the screen.
 * Recordings of real flicks and yanks on a Galaxy Z Fold 7 show that the two
 * are mirror images:
 *
 *      speed toward the screen
 *
 *        +2 |          /\                  flick: a gentle draw back,
 *           |         /  \                 then a BURST toward the screen
 *         0 |--\_____/----\------
 *        -1 |
 *
 *        +1 |    ___
 *         0 |---/   \-------/--\---        yank: often a gentle push forward,
 *           |        \     /               then a BURST toward you,
 *        -2 |         \___/                then the hand drifts back
 *
 * What marks a gesture is the burst: a lot of speed gained in a very short
 * time, in the gesture's own direction. So:
 *
 *  - a flick is: moving toward the screen faster than FLICK_MIN_SPEED, having
 *    gained at least FLICK_BURST of that within the last BURST_MS;
 *  - a pull is the same toward you, with PULL_MIN_SPEED and PULL_BURST.
 *
 * The burst is what tells a gesture from the slow moves around it. The draw
 * back before a flick and the drift forward after a yank both reach real
 * speeds, but gradually.
 *
 * One catch remains. A hard wind-up before a flick can itself be a burst
 * toward you, so a pull is only announced once PULL_CONFIRM_MS has passed
 * without a flick following.
 *
 * Earlier versions failed in instructive ways. Two measured along the phone's
 * own length and read every flick as a pull, because a phone swinging on a
 * wrist is pulled toward the hand the whole way round. A third asked only
 * for speed plus a hard push in any direction, and now and then took the
 * drift after a yank for a flick.
 *
 * All the thresholds are in [FlingConfig].
 */
class GestureDetector(
    /** Called with the flick strength, 0 to 1, and when the flick began. */
    private val onFlick: (strength: Float, startedAtMs: Long) -> Unit,
    private val onPull: () -> Unit,
    /**
     * Called as a movement first looks like a flick or a pull, which is known a
     * moment later. By then the phone may be on its way somewhere else.
     */
    private val onBegin: () -> Unit = {},
) {
    private enum class State { IDLE, FLICKING, MAYBE_PULL }

    /** Speed toward the screen in m/s. Negative means moving toward you. */
    private var speed = 0f
    private var lastSampleMs = 0L

    /** The speed at each recent reading, oldest first, to measure a burst. */
    private val recentTimes = ArrayDeque<Long>()
    private val recentSpeeds = ArrayDeque<Float>()

    private var state = State.IDLE
    private var stateSinceMs = 0L

    /** While FLICKING: the top speed so far. While MAYBE_PULL: the fastest move back. */
    private var extreme = 0f

    private var ignoreUntilMs = 0L

    // ---- for tuning (FlingConfig.SHOW_TUNING_READOUT) ------------------------
    // The strongest readings of the latest movement. They stay until the next
    // movement begins, so there is time to read them.

    /** Top speed toward the screen (compare with FLICK_MIN_SPEED and FLICK_FULL_SPEED). */
    var peakForwardSpeed = 0f
        private set

    /** Top speed toward you, as a positive number (compare with PULL_MIN_SPEED). */
    var peakBackwardSpeed = 0f
        private set

    /** Most speed gained toward the screen within BURST_MS (compare with FLICK_BURST). */
    var peakForwardBurst = 0f
        private set

    /** Most speed gained toward you within BURST_MS, as a positive number (compare with PULL_BURST). */
    var peakBackwardBurst = 0f
        private set

    /** Counts movements, so a caller can tell a new one from the last. */
    var movement = 0L
        private set

    /** True once the phone has been still for a moment after a movement. */
    val settled: Boolean get() = lastSampleMs - lastActiveMs > 400L

    private var lastActiveMs = 0L
    private var decision: String? = null

    /** What the detector made of the latest movement, in words. */
    val verdict: String
        get() = decision ?: when {
            movement == 0L -> "Move the phone to see readings."
            // No gesture: say which requirement the nearest gesture missed.
            peakForwardSpeed >= peakBackwardSpeed && peakForwardSpeed < FlingConfig.FLICK_MIN_SPEED ->
                "No flick: under FLICK_MIN_SPEED (%.1f m/s)".format(FlingConfig.FLICK_MIN_SPEED)
            peakForwardSpeed >= peakBackwardSpeed ->
                "No flick: too gradual, burst under FLICK_BURST (%.1f m/s)".format(FlingConfig.FLICK_BURST)
            peakBackwardSpeed < FlingConfig.PULL_MIN_SPEED ->
                "No pull: under PULL_MIN_SPEED (%.1f m/s)".format(FlingConfig.PULL_MIN_SPEED)
            else -> "No pull: too gradual, burst under PULL_BURST (%.1f m/s)".format(FlingConfig.PULL_BURST)
        }

    /**
     * Feed one reading.
     *
     * @param toward acceleration toward the screen being aimed at, in m/s².
     * @param push the size of the whole acceleration, in m/s².
     * @param timeMs when the reading was taken.
     */
    fun onSample(toward: Float, push: Float, timeMs: Long) {
        val dt = if (lastSampleMs == 0L) 0f else (timeMs - lastSampleMs) / 1000f
        lastSampleMs = timeMs
        // A long gap means the sensor was off. Start over.
        if (dt <= 0f || dt > 0.25f) {
            speed = 0f
            state = State.IDLE
            recentTimes.clear()
            recentSpeeds.clear()
            return
        }

        // Add this push to the speed, then let the total fade a little so
        // small sensor errors cannot pile up into a phantom movement.
        speed = speed * exp(-dt / FlingConfig.SPEED_MEMORY_SECONDS) + toward * dt

        // How much speed was gained over the last BURST_MS. Positive is
        // toward the screen.
        recentTimes.addLast(timeMs)
        recentSpeeds.addLast(speed)
        while (timeMs - recentTimes.first() > FlingConfig.BURST_MS) {
            recentTimes.removeFirst()
            recentSpeeds.removeFirst()
        }
        val burst = speed - recentSpeeds.first()

        trackPeaks(push, burst, timeMs)

        if (timeMs < ignoreUntilMs) return

        // A flick is in progress: wait for its top speed, then fire.
        if (state == State.FLICKING) {
            extreme = max(extreme, speed)
            val pastItsPeak = speed < extreme * 0.85f
            val watchedLongEnough = timeMs - stateSinceMs >= FlingConfig.FLICK_WINDOW_MS
            if (pastItsPeak || watchedLongEnough) {
                val strength = strengthOf(extreme)
                decision = "Flick: %.1f m/s, strength %.2f".format(extreme, strength)
                finish(timeMs)
                onFlick(strength, stateSinceMs)
            }
            return
        }

        val burstForward = speed > FlingConfig.FLICK_MIN_SPEED && burst > FlingConfig.FLICK_BURST
        val burstBackward = speed < -FlingConfig.PULL_MIN_SPEED && burst < -FlingConfig.PULL_BURST

        when {
            // Checked first, so that a wind-up followed by a flick is a flick.
            burstForward -> enter(State.FLICKING, timeMs)

            state == State.MAYBE_PULL -> {
                extreme = min(extreme, speed)
                if (timeMs - stateSinceMs >= FlingConfig.PULL_CONFIRM_MS) {
                    decision = "Pull: %.1f m/s toward you".format(-extreme)
                    finish(timeMs)
                    onPull()
                }
            }

            // A burst toward you. A pull, unless a flick follows.
            burstBackward -> enter(State.MAYBE_PULL, timeMs)
        }
    }

    private fun enter(next: State, timeMs: Long) {
        state = next
        stateSinceMs = timeMs
        extreme = speed
        onBegin()
    }

    /** A gesture fired: back to idle, and deaf for the cooldown. */
    private fun finish(timeMs: Long) {
        state = State.IDLE
        ignoreUntilMs = timeMs + FlingConfig.GESTURE_COOLDOWN_MS
    }

    /** Maps a top speed onto 0..1 between the two speeds in the config. */
    private fun strengthOf(topSpeed: Float): Float {
        val range = FlingConfig.FLICK_FULL_SPEED - FlingConfig.FLICK_MIN_SPEED
        if (range <= 0f) return 1f
        return ((topSpeed - FlingConfig.FLICK_MIN_SPEED) / range).coerceIn(0f, 1f)
    }

    /**
     * Keeps the strongest readings of the current movement. A movement
     * starts when the phone is pushed noticeably after being still, and
     * that is also when the previous one's readings are cleared.
     */
    private fun trackPeaks(push: Float, burst: Float, timeMs: Long) {
        val active = push > MOVEMENT_ACCEL
        if (active && timeMs - lastActiveMs > 800L) {
            movement++
            peakForwardSpeed = 0f
            peakBackwardSpeed = 0f
            peakForwardBurst = 0f
            peakBackwardBurst = 0f
            decision = null
        }
        if (active) lastActiveMs = timeMs

        peakForwardSpeed = max(peakForwardSpeed, speed)
        peakBackwardSpeed = max(peakBackwardSpeed, -speed)
        peakForwardBurst = max(peakForwardBurst, burst)
        peakBackwardBurst = max(peakBackwardBurst, -burst)
    }

    private companion object {
        /** A push stronger than this, in m/s², counts as the phone being moved. */
        const val MOVEMENT_ACCEL = 4f
    }
}
