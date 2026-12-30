package dev.fling.app.motion

import dev.fling.app.FlingConfig
import dev.fling.app.net.PcDisplay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Works out where the grab marker is while Receive is held.
 *
 * There are two ways to steer it, and one aimer does one or the other:
 *
 *  - By the hand that holds the phone ([byHand]). The marker begins in the
 *    middle of the main screen, wherever the phone points, and goes as far as
 *    the phone turns from there: always the same distance for the same turn,
 *    so turning back brings it back. What the thumb does meanwhile makes no
 *    difference. At an edge the marker stops, and the first turn back takes
 *    it along again. A phone that is still turning, or being read, when the
 *    button is pressed gets to its place first: the marker waits for it.
 *
 *  - By the thumb ([byThumb]), when motion is switched off. It moves the
 *    marker the way a finger moves a pointer on a laptop's trackpad.
 *
 * Nothing in here touches Android, so the tests can drive it directly.
 */
class GrabAimer private constructor(
    private val hand: Hand?,
    start: DeskPoint,
    private val displays: List<PcDisplay>,
) {
    /** Where the marker is now, in desktop pixels. */
    var marker: DeskPoint = start
        private set

    /** The phone was swung away from the screens, which is how a grab is called off. */
    val away: Boolean get() = hand?.away == true

    /** The phone is turned further than the edge the marker stands at. */
    val leaning: Boolean get() = hand?.leaning == true

    /** The phone was held up for reading or was turning quickly, and has just now come to where it is meant to point. */
    val arrived: Boolean get() = hand?.arrived == true

    /** It is steered by the phone, which has come to where it is meant to point. */
    val pointing: Boolean get() = hand != null && !hand.raised && !hand.swinging

    /** Where the phone pointed when the marker was in the middle. Null when that is not known, or not true any more. */
    val from: Angles? get() = hand?.from

    /** The marker stands at the end of the screens, and could go no further that way. */
    val atEdge: Boolean
        get() = listOf(-2f to 0f, 2f to 0f, 0f to -2f, 0f to 2f).any { (x, y) ->
            val beside = nearestOnDesk(DeskPoint(marker.x + x, marker.y + y), displays)
            hypot(beside.x - marker.x, beside.y - marker.y) < 1f
        }

    /** Recent marker places, oldest first, for [release]. */
    private val history = ArrayDeque<Pair<Long, DeskPoint>>()

    private var thumbX = 0f
    private var thumbY = 0f
    private var thumbMs = 0L

    /** A fresh reading of where the phone points, not smoothed. Every one the sensor has is wanted. */
    fun onAim(aim: Angles, timeMs: Long) {
        if (hand == null) return
        marker = hand.turn(aim, timeMs)
        history.addLast(timeMs to marker)
        while (history.size > 1 && timeMs - history.first().first > HISTORY_MS) history.removeFirst()
    }

    /** A finger on a drawing of the desk says where the marker is, instead of moving it. */
    fun put(at: DeskPoint) {
        if (hand == null) marker = nearestOnDesk(at, displays)
    }

    /** Every direction means something else from now on. The marker stays, and goes on from there. */
    fun startOver() {
        hand?.startOver()
    }

    /** With motion off: how far the thumb is from where it pressed, in dp. */
    fun onThumb(dxDp: Float, dyDp: Float, timeMs: Long) {
        if (hand != null) return
        val dt = if (thumbMs == 0L) 0f else ((timeMs - thumbMs) / 1000f).coerceIn(0f, 0.5f)
        val moved = hypot(dxDp - thumbX, dyDp - thumbY)
        // Slowly for what is close, quickly to get somewhere.
        val quick = ramp(if (dt > 0f) moved / dt else 0f, SLOW_THUMB, QUICK_THUMB)
        val reach = FlingConfig.GRAB_PIXELS_PER_DP * (SLOW_REACH + (QUICK_REACH - SLOW_REACH) * quick)
        marker = nearestOnDesk(DeskPoint(marker.x + (dxDp - thumbX) * reach, marker.y + (dyDp - thumbY) * reach), displays)
        thumbX = dxDp
        thumbY = dyDp
        thumbMs = timeMs
    }

    /**
     * The thumb lifted. Returns the point to take: where the marker was a
     * moment before, because the act of letting go moves the phone.
     */
    fun release(): DeskPoint {
        val last = history.lastOrNull() ?: return marker
        val before = last.first - FlingConfig.GRAB_RELEASE_LOOKBACK_MS
        return (history.lastOrNull { it.first <= before } ?: history.first()).second
    }

    /** Turns the phone's turning into a place on the desk. */
    private class Hand(aim: Angles?, main: PcDisplay, private val displays: List<PcDisplay>, turning: Float) {
        private val pixelsPerDegree = main.width / FlingConfig.GRAB_SPAN_DEGREES

        private val middle = DeskPoint(main.centerX, main.centerY)

        /** Where the marker would be if there were no edges. */
        private var free = middle
        private var on = middle

        var away = false
            private set
        var leaning = false
            private set
        var arrived = false
            private set
        var from = aim
            private set

        /** Null before the first reading, and when the next one is to be taken for the first. */
        private var last = aim
        private var lastMs = 0L

        // Where the phone points, counted on from the start so that nothing
        // wraps, and the same after smoothing.
        private var yaw = aim?.yaw ?: 0f
        private var pitch = aim?.pitch ?: 0f
        private var smoothYaw = yaw
        private var smoothPitch = pitch

        // How fast it turns, in degrees a second.
        private var turnRight = 0f
        private var turnUp = 0f

        // Whether it is still held up for reading, how high it was then, and
        // whether it is coming down right now.
        var raised = pitch > RAISED
            private set
        private var highest = pitch
        private var lowered = false

        // Whether it is still turning from somewhere else, and how fast by now.
        var swinging = !raised && turning > SWUNG
            private set
        private var pace = turning

        fun startOver() {
            last = null
            from = null
        }

        fun turn(aim: Angles, timeMs: Long): DeskPoint {
            val dt = if (lastMs == 0L) FIRST_SECONDS else (timeMs - lastMs) / 1000f
            val before = last ?: return begin(aim, timeMs)
            val byYaw = wrap(aim.yaw - before.yaw)
            val byPitch = aim.pitch - before.pitch
            last = aim
            lastMs = timeMs
            arrived = false
            // After a pause it goes on from here, and so it does when every
            // direction jumps.
            if (dt <= 0f || dt > 0.25f || abs(byYaw) > JUMP || abs(byPitch) > JUMP) return on
            yaw += byYaw
            pitch += byPitch

            val quicken = 1f - exp(-TURN * SPEED_HERTZ * dt)
            turnRight += (byYaw / dt / DEGREE - turnRight) * quicken
            turnUp += (byPitch / dt / DEGREE - turnUp) * quicken
            val speed = hypot(turnRight, turnUp)

            // Smoothed the more the slower it turns: at rest trembling is all
            // there is, and on the way any delay would be felt.
            val part = 1f - exp(-TURN * (FlingConfig.GRAB_STEADY_HERTZ + QUICKER_HERTZ * speed) * dt)
            val right = (yaw - smoothYaw) * part
            val up = (pitch - smoothPitch) * part
            smoothYaw += right
            smoothPitch += up

            // The marker waits in the middle for the turn to end, or the rest
            // of it would carry it off.
            if (swinging) {
                pace += (hypot(byYaw, byPitch) / dt / DEGREE - pace) * quicken
                if (pace > SWUNG) return on
                swinging = false
                raised = pitch > RAISED
                highest = pitch
                arrived = true
                from = aim
                smoothYaw = yaw
                smoothPitch = pitch
                return on
            }

            if (raised) {
                highest = max(highest, pitch)
                // It comes down quickly, or is still going down where a hand would point.
                if (turnUp < -LOWERED || pitch <= RAISED && turnUp < -STOPPED) lowered = true
                if (lowered) {
                    free = middle
                    on = middle
                    if (speed > STOPPED) return on
                    // Pressing the button jolts it too. That was not it yet.
                    lowered = highest - pitch >= JOLT
                }
                raised = !lowered && pitch > RAISED
                if (lowered) {
                    arrived = true
                    from = aim
                    // What is left of the smoothing belongs to the way down.
                    smoothYaw = yaw
                    smoothPitch = pitch
                    return on
                }
            }

            // Held steeply upright, a small turn of the wrist is a large
            // change of direction. The marker need not follow that.
            val steep = sqrt((cos(smoothPitch) / UPRIGHT).coerceIn(0.15f, 1f))
            val byX = right * steep / DEGREE * pixelsPerDegree
            val byY = -up / DEGREE * pixelsPerDegree
            val x = free.x + byX
            val y = free.y + byY
            on = nearestOnDesk(DeskPoint(x, y), displays)
            var overX = x - on.x
            var overY = y - on.y
            // Nobody knows how high the screens are, and the phone may only be
            // finding its way there. Only one that points at the floor or the
            // ceiling has left them.
            if (pitch in FLOOR..CEILING) {
                val most = FlingConfig.GRAB_AWAY_DEGREES * 0.5f * pixelsPerDegree
                overY = overY.coerceIn(-most, most)
            }
            val over = hypot(overX, overY) / pixelsPerDegree
            if (away) {
                away = over > FlingConfig.GRAB_AWAY_DEGREES * 0.5f
            } else if (over > FlingConfig.GRAB_AWAY_DEGREES) {
                away = true
            } else {
                // Leaning on an edge is forgotten slowly, and at once when it turns back.
                val kept = exp(-dt / EDGE_SECONDS)
                overX = if (byX * overX < 0f) 0f else overX * kept
                overY = if (byY * overY < 0f) 0f else overY * kept
            }
            leaning = over > LEANING
            free = DeskPoint(on.x + overX, on.y + overY)
            return on
        }

        /** The first reading, or the first since [startOver]. */
        private fun begin(aim: Angles, timeMs: Long): DeskPoint {
            if (lastMs == 0L) {
                from = aim
                raised = !swinging && aim.pitch > RAISED
                highest = aim.pitch
            }
            last = aim
            lastMs = timeMs
            yaw = aim.yaw
            pitch = aim.pitch
            smoothYaw = yaw
            smoothPitch = pitch
            arrived = false
            return on
        }
    }

    companion object {
        /**
         * Steered by turning the phone, which points at [aim] now and turns at
         * [turning] degrees a second. Without an aim it begins with the first
         * reading. Null when there is no screen.
         */
        fun byHand(aim: Angles?, displays: List<PcDisplay>, turning: Float = 0f): GrabAimer? {
            val main = mainOf(displays) ?: return null
            return GrabAimer(Hand(aim, main, displays, turning), DeskPoint(main.centerX, main.centerY), displays)
        }

        /** Steered by the thumb, from [start] on. */
        fun byThumb(start: DeskPoint, displays: List<PcDisplay>) = GrabAimer(null, start, displays)

        /** 0 below [low], 1 above [high], and soft at both ends. */
        private fun ramp(value: Float, low: Float, high: Float): Float {
            val t = ((value - low) / (high - low)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        private const val TURN = 2f * PI.toFloat()

        private const val HISTORY_MS = 600L

        /** From the reading it began with to the next one. */
        private const val FIRST_SECONDS = 0.005f

        /** How much less it smooths, in hertz, for each degree a second. */
        private const val QUICKER_HERTZ = 0.3f
        private const val SPEED_HERTZ = 4f
        private const val EDGE_SECONDS = 0.6f
        /** So many degrees past an edge are not an accident any more. */
        private const val LEANING = 4f
        /** Nobody turns this far between two readings. */
        private const val JUMP = 10f * DEGREE

        /**
         * Held steeper than this, a phone is being read and has yet to point
         * anywhere. In the recordings a hand that points holds it at up to 45 degrees.
         */
        private const val RAISED = 45f * DEGREE
        /** It is lowered at this many degrees a second or more, and there below that many. */
        private const val LOWERED = 20f
        private const val STOPPED = 12f
        private const val JOLT = 4f * DEGREE
        /** Turning at more degrees a second than this, it is on its way from somewhere else. */
        private const val SWUNG = 18f
        /** A phone that points this steeply is not pointed at a screen any more. */
        private const val FLOOR = -42f * DEGREE
        private const val CEILING = 72f * DEGREE
        /** The cosine of 25 degrees. Up to there a turn counts in full. */
        private const val UPRIGHT = 0.906f

        /** A thumb's speeds, in dp a second, and how much of GRAB_PIXELS_PER_DP it moves by then. */
        private const val SLOW_THUMB = 50f
        private const val QUICK_THUMB = 420f
        private const val SLOW_REACH = 0.45f
        private const val QUICK_REACH = 1.5f
    }
}

/**
 * The closest point to [p] that is on one of the monitors. Monitors of
 * different sizes leave corners of the desk's outline that belong to none.
 */
fun nearestOnDesk(p: DeskPoint, displays: List<PcDisplay>): DeskPoint {
    var best = p
    var bestDistance = Float.MAX_VALUE
    for (d in displays) {
        val x = p.x.coerceIn(d.x.toFloat(), d.x + d.width - 1f)
        val y = p.y.coerceIn(d.y.toFloat(), d.y + d.height - 1f)
        val distance = hypot(x - p.x, y - p.y)
        if (distance < bestDistance) {
            bestDistance = distance
            best = DeskPoint(x, y)
        }
    }
    return best
}
