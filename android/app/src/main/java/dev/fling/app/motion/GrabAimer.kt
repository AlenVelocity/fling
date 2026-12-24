package dev.fling.app.motion

import dev.fling.app.FlingConfig
import dev.fling.app.net.DeskBox
import dev.fling.app.net.PcDisplay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Works out where the grab marker is while the Grab button is held.
 *
 * There are two ways to steer it, and one aimer does one or the other:
 *
 *  - By the hand that holds the phone ([byHand]). Turning the phone moves the
 *    marker. A quick turn carries it as far as the phone turned, and a slow
 *    one moves it less than half as far, so the last bit can be done with
 *    care. Trembling hardly shows. Sliding the thumb away starts a box: the
 *    marker's place at that moment becomes one corner, and the thumb drags
 *    the opposite one.
 *
 *  - By the thumb ([byThumb]), when motion is switched off. It moves the
 *    marker the way a finger moves a pointer on a laptop's trackpad.
 *
 * A calibration helps the hand and is not needed. With one, the marker starts
 * where the phone points, and quick turns keep pulling it back to there.
 * Without one it starts in the middle of the main monitor and waits there
 * while a phone that was held up for reading is lowered to the screen. In both
 * cases it is always on a screen, and an edge that is pushed against gives
 * way: how the phone is held then counts as pointing at that edge. So a
 * calibration that has gone a little stale is made up for on the way.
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

    /** The box being drawn, or null while pointing at one thing. */
    var box: DeskBox? = null
        private set

    /** The phone was swung away from the screens, which is how a grab is called off. */
    val away: Boolean get() = hand?.away == true

    /** Recent marker places, oldest first, for [release]. */
    private val history = ArrayDeque<Pair<Long, DeskPoint>>()

    // The thumb: where it was last, and where it would be resting. The place
    // it rests at follows it slowly, so a thumb that creeps while the wrist
    // turns does not start a box.
    private var thumbX = 0f
    private var thumbY = 0f
    private var restX = 0f
    private var restY = 0f
    private var thumbMs = 0L

    // Box drawing: the corner that stays put, and where the thumb was when
    // the box began, so the box starts at nothing instead of jumping.
    private var anchor: DeskPoint? = null
    private var thumbAtStartX = 0f
    private var thumbAtStartY = 0f

    /**
     * A fresh reading of where the phone points, not smoothed. Every one the
     * sensor has is wanted. Ignored once a box is being drawn.
     */
    fun onAim(aim: Angles, timeMs: Long) {
        if (hand == null || anchor != null) return
        marker = hand.turn(aim, timeMs, displays)
        history.addLast(timeMs to marker)
        while (history.size > 1 && timeMs - history.first().first > HISTORY_MS) history.removeFirst()
    }

    /** A finger on a drawing of the desk says where the marker is, instead of moving it. */
    fun put(at: DeskPoint) {
        if (hand == null) marker = nearestOnDesk(at, displays)
    }

    /**
     * Every direction is about to mean something else: the compass has settled,
     * or the phone's screen turned. The marker stays, and goes on from there.
     */
    fun startOver() {
        hand?.startOver()
    }

    /** How far the thumb is from where it pressed, in dp. */
    fun onThumb(dxDp: Float, dyDp: Float, timeMs: Long) {
        val dt = if (thumbMs == 0L) 0f else ((timeMs - thumbMs) / 1000f).coerceIn(0f, 0.5f)
        val moved = hypot(dxDp - thumbX, dyDp - thumbY)
        if (hand == null) {
            // Slowly for what is close, quickly to get somewhere.
            val quick = ramp(if (dt > 0f) moved / dt else 0f, SLOW_THUMB, QUICK_THUMB)
            val reach = FlingConfig.GRAB_PIXELS_PER_DP * (SLOW_REACH + (QUICK_REACH - SLOW_REACH) * quick)
            marker = nearestOnDesk(DeskPoint(marker.x + (dxDp - thumbX) * reach, marker.y + (dyDp - thumbY) * reach), displays)
        }
        thumbX = dxDp
        thumbY = dyDp
        thumbMs = timeMs
        if (hand == null) return

        if (anchor == null) {
            // Nobody draws a box on a screen the phone has turned away from.
            if (away) {
                restX = dxDp
                restY = dyDp
                return
            }
            val follow = 1f - exp(-dt / THUMB_RESTS_SECONDS)
            restX += (dxDp - restX) * follow
            restY += (dyDp - restY) * follow
            if (hypot(dxDp - restX, dyDp - restY) < FlingConfig.GRAB_BOX_START_DP) return
            anchor = marker
            thumbAtStartX = dxDp
            thumbAtStartY = dyDp
        }
        val corner = anchor!!
        val width = (dxDp - thumbAtStartX) * FlingConfig.GRAB_PIXELS_PER_DP
        val height = (dyDp - thumbAtStartY) * FlingConfig.GRAB_PIXELS_PER_DP
        box = DeskBox(corner.x, corner.y, width, height)
        // The marker rides on the corner the thumb is dragging.
        marker = DeskPoint(corner.x + width, corner.y + height)
    }

    /**
     * The thumb lifted. Returns what to take: the box if one was drawn,
     * otherwise the point the marker was on a moment before, because the act
     * of letting go moves the phone.
     */
    fun release(): Pair<DeskPoint, DeskBox?> {
        box?.let { return marker to it }
        val last = history.lastOrNull() ?: return marker to null
        val before = last.first - FlingConfig.GRAB_RELEASE_LOOKBACK_MS
        val steady = history.lastOrNull { it.first <= before } ?: history.first()
        return steady.second to null
    }

    /** Turns the phone's turning into a place on the desk. */
    private class Hand(
        aim: Angles,
        private val mapping: AimMapping,
        /** Whether [mapping] knows where the screens are. A guess only knows how large they are. */
        private val knows: Boolean,
        private var free: DeskPoint,
        /** Added to where the calibration says the phone points, to make up for what it gets wrong. */
        private var shift: DeskPoint,
        /** False until the phone points at a screen for the first time. */
        private var arrived: Boolean,
        /** The edges of all the screens together. */
        private val desk: ClosedFloatingPointRange<Float>,
    ) {
        /** Whether the phone was swung away. */
        var away = false
            private set

        private val pixelsPerDegree = mapping.pixelsPerRadian * DEGREE

        private var last = aim
        private var lastMs = 0L

        // Where the phone points, counted on from the start so that nothing
        // wraps, and the same after smoothing.
        private var yaw = aim.yaw
        private var pitch = aim.pitch
        private var smoothYaw = aim.yaw
        private var smoothPitch = aim.pitch

        // How fast it turns, in degrees a second.
        private var turnRight = 0f
        private var turnUp = 0f

        // Without a calibration: whether it may still be on its way down from
        // where it was read, and whether it is coming down right now.
        private var raised = !knows && aim.pitch > RAISED
        private var loweredFrom: Float? = null

        private var anew = false

        fun startOver() {
            anew = true
        }

        fun turn(aim: Angles, timeMs: Long, displays: List<PcDisplay>): DeskPoint {
            val dt = if (lastMs == 0L) 0f else (timeMs - lastMs) / 1000f
            val byYaw = wrap(aim.yaw - last.yaw)
            val byPitch = aim.pitch - last.pitch
            last = aim
            lastMs = timeMs
            // After a pause it goes on from here, and so it does when every
            // direction jumps.
            if (anew || dt <= 0f || dt > 0.25f || abs(byYaw) > JUMP || abs(byPitch) > JUMP) {
                anew = false
                return if (arrived) nearestOnDesk(free, displays) else entrance(free, displays)
            }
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

            if (raised) {
                if (turnUp < -LOWERED && loweredFrom == null) loweredFrom = pitch
                loweredFrom?.let { from ->
                    if (speed > STOPPED) return nearestOnDesk(free, displays)
                    // Pressing the button jolts it too. That was not it yet.
                    if (from - pitch < JOLT) loweredFrom = null
                }
                raised = loweredFrom == null && pitch > RAISED
            }

            var truth = mapping.toDesk(Angles(smoothYaw, smoothPitch)).let { DeskPoint(it.x + shift.x, it.y + shift.y) }
            if (!arrived) {
                // Still being raised or lowered to the screens. It comes in
                // where the phone does. Beside them is where the calibration
                // is wrong.
                val aside = truth.x.coerceIn(desk) - truth.x
                shift = DeskPoint(shift.x + aside, shift.y)
                truth = DeskPoint(truth.x + aside, truth.y)
                free = truth
                val on = entrance(truth, displays)
                arrived = abs(on.y - truth.y) < pixelsPerDegree
                return on
            }

            val quick = ramp(speed, SLOW_TURN, QUICK_TURN)
            val gain = FlingConfig.GRAB_SLOW_GAIN + (1f - FlingConfig.GRAB_SLOW_GAIN) * quick
            // Held steeply upright, a small turn of the wrist is a large
            // change of direction. A guess need not follow that.
            val level = if (knows) 1f else sqrt(cos(smoothPitch).coerceAtLeast(0.15f))
            val by = mapping.across(right * level, -up)
            var x = free.x + by.x * gain
            var y = free.y + by.y * gain
            // Quick turns end up where the phone points. It is made up for on
            // the way there and never by holding the marker back.
            if (knows && (truth.x - x) * by.x + (truth.y - y) * by.y > 0f) {
                val pull = (1f - exp(-dt / PULLED_BACK_SECONDS)) * quick
                x += (truth.x - x) * pull
                y += (truth.y - y) * pull
            }

            val on = nearestOnDesk(DeskPoint(x, y), displays)
            val overX = x - on.x
            var overY = y - on.y
            // Without a calibration nobody knows how high the screens are, and
            // the phone may only be finding its way there. Only one that points
            // at the floor or the ceiling has left them.
            if (!knows && pitch in FLOOR..CEILING) {
                val most = FlingConfig.GRAB_AWAY_DEGREES * 0.5f * pixelsPerDegree
                overY = overY.coerceIn(-most, most)
                y = on.y + overY
            }
            val over = hypot(overX, overY) / pixelsPerDegree
            if (away) {
                away = over > FlingConfig.GRAB_AWAY_DEGREES * 0.5f
            } else if (over > FlingConfig.GRAB_AWAY_DEGREES) {
                away = true
            } else if (over > 0f) {
                // The edge gives way slowly, and at once when it turns back.
                val back = by.x * overX + by.y * overY < 0f
                val given = if (back) 1f else 1f - exp(-dt / EDGE_GIVES_SECONDS)
                x -= overX * given
                y -= overY * given
                val edge = nearestOnDesk(truth, displays)
                shift = DeskPoint(shift.x + (edge.x - truth.x) * given, shift.y + (edge.y - truth.y) * given)
            }
            free = DeskPoint(x, y)
            return on
        }
    }

    companion object {
        /** Steered by turning the phone, which points at [aim] now. [calibration] is null when there is none. */
        fun byHand(aim: Angles, calibration: AimMapping?, displays: List<PcDisplay>): GrabAimer {
            val desk = displays.minOf { it.x }.toFloat()..displays.maxOf { it.x + it.width } - 1f
            if (calibration != null) {
                val truth = calibration.toDesk(aim)
                val x = truth.x.coerceIn(desk)
                if (abs(truth.x - x) / calibration.pixelsPerRadian < BELIEVED_ASIDE) {
                    // Up and down is measured against gravity and is right.
                    // Sideways is what goes stale, so the screen's edge comes
                    // to the phone.
                    val start = DeskPoint(x, truth.y)
                    val on = entrance(start, displays)
                    val hand = Hand(aim, calibration, true, start, DeskPoint(x - truth.x, 0f), arrived = on == start, desk)
                    return GrabAimer(hand, on, displays)
                }
            }
            val main = displays.firstOrNull { it.primary } ?: displays.first()
            val middle = DeskPoint(main.centerX, main.centerY)
            val hand = Hand(aim, calibration ?: AimMapping.guess(main, aim), false, middle, DeskPoint(0f, 0f), arrived = true, desk)
            return GrabAimer(hand, middle, displays)
        }

        /** Steered by the thumb, from [start] on. */
        fun byThumb(start: DeskPoint, displays: List<PcDisplay>) = GrabAimer(null, start, displays)

        /**
         * Where a phone that is above or below the screens will come onto them:
         * straight up or down. The nearest edge may be that of a taller monitor
         * beside the one it is lowered to.
         */
        private fun entrance(p: DeskPoint, displays: List<PcDisplay>): DeskPoint {
            val ahead = displays.filter { p.x >= it.x && p.x < it.x + it.width }
            return nearestOnDesk(p, ahead.ifEmpty { displays })
        }

        /** 0 below [low], 1 above [high], and soft at both ends. */
        private fun ramp(value: Float, low: Float, high: Float): Float {
            val t = ((value - low) / (high - low)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        private const val TURN = 2f * PI.toFloat()
        private const val DEGREE = PI.toFloat() / 180f

        private const val HISTORY_MS = 600L

        // These came out of a model of a hand that corrects what it sees,
        // with drift and trembling added. See "Pointing at small things" in
        // README.md.

        /** Below this many degrees a second the marker moves with care, above that all the way. */
        private const val SLOW_TURN = 5f
        private const val QUICK_TURN = 26f
        /** How much less it smooths, in hertz, for each degree a second. */
        private const val QUICKER_HERTZ = 0.3f
        private const val SPEED_HERTZ = 4f
        /** How quickly a quick turn pulls the marker to where the phone points. */
        private const val PULLED_BACK_SECONDS = 0.25f
        private const val EDGE_GIVES_SECONDS = 0.6f
        /** Nobody turns this far between two readings. */
        private const val JUMP = 10f * DEGREE
        /** Further aside than this from every screen, the calibration is no longer true. */
        private const val BELIEVED_ASIDE = 35f * DEGREE

        /** Held steeper than this, a phone is being read and has yet to point anywhere. */
        private const val RAISED = 20f * DEGREE
        /** It is lowered at this many degrees a second or more, and there below that many. */
        private const val LOWERED = 20f
        private const val STOPPED = 12f
        private const val JOLT = 4f * DEGREE
        /** A phone that points this steeply is not pointed at a screen any more. */
        private const val FLOOR = -42f * DEGREE
        private const val CEILING = 72f * DEGREE

        /** A thumb's speeds, in dp a second, and how much of GRAB_PIXELS_PER_DP it moves by then. */
        private const val SLOW_THUMB = 50f
        private const val QUICK_THUMB = 420f
        private const val SLOW_REACH = 0.45f
        private const val QUICK_REACH = 1.5f
        private const val THUMB_RESTS_SECONDS = 0.35f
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
