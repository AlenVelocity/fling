package dev.fling.app.motion

import dev.fling.app.FlingConfig
import dev.fling.app.net.PcDisplay
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Knows which way each computer is, and so which one the phone points at.
 *
 * The gyroscope is very good at how far the phone has turned and has no idea
 * where it started from. So two things are kept apart here:
 *
 *  - [ways]: the angles from one computer to the next. Somebody points at each
 *    of them once. That stays right until the desk is moved, and is kept.
 *  - [north]: how the gyroscope's directions fit onto those, which is new each
 *    time the sensors come on. The phone cannot find that out alone. So the
 *    first thing it is pointed at is taken for the computer that things go to,
 *    and when that is the wrong one, a tap on the right one's name says so.
 *
 * The compass used to be asked for the second one. Next to monitors and
 * laptops it was wrong by many degrees and changed with every turn, which is
 * worse than not knowing.
 *
 * Nothing in here touches Android, so the tests can drive it directly.
 */
class Room {
    /** The way to the middle of each computer's main screen, by the computer's id. */
    var ways: Map<String, Angles> = emptyMap()

    /** Added to the gyroscope's yaw to give one that means the same as in [ways]. Null until something was pointed at. */
    private var north: Float? = null

    /** False until the phone has been pointed at the computer it was told about. */
    var sure = false
        private set

    // The first look at a computer: since when the phone has rested, and where.
    private var patience = OPENED_MS
    private var restsAt = 0f
    private var restsSince = 0L
    private var restsOn: String? = null

    /** The gyroscope was off, and starts from somewhere else now. */
    fun lost() {
        north = null
        sure = false
        patience = OPENED_MS
        restsSince = 0L
    }

    /**
     * Somebody chose [id] by its name, and is going to point at it next. This
     * takes a little longer than after opening the app, because the phone is
     * often level already while its screen is being tapped.
     */
    fun told(id: String) {
        if (id !in ways) return
        sure = false
        patience = TOLD_MS
        restsSince = 0L
    }

    /** Where the phone points, many times a second, until it is [sure]. [chosen] is where things go now. */
    fun look(aim: Angles, still: Boolean, timeMs: Long, chosen: String?) {
        val way = ways[chosen ?: return] ?: return
        if (sure) return
        // It has to rest there all the while.
        if (!still || !aim.isLevel || chosen != restsOn) restsSince = 0L
        restsOn = chosen
        if (!still || !aim.isLevel) return
        // What was known before says the same.
        if (north?.let { abs(wrap(aim.yaw + it - way.yaw)) < AGREES } == true) {
            sure = true
            return
        }
        if (restsSince == 0L || abs(wrap(aim.yaw - restsAt)) > MOVED) {
            restsAt = aim.yaw
            restsSince = timeMs
        }
        if (timeMs - restsSince < patience) return
        north = wrap(way.yaw - aim.yaw)
        sure = true
    }

    /** Something was thrown at [id] or taken from it, with the phone pointing there. That settles it. */
    fun acted(id: String, aim: Angles?) {
        val way = ways[id] ?: return
        if (sure || aim == null) return
        north = wrap(way.yaw - aim.yaw)
        sure = true
    }

    /**
     * Something was taken from [id], which nobody does without looking at it.
     * [aim] is where the phone pointed when the marker stood in the middle of
     * its screen. Most of the difference is a hand that did not point exactly
     * there, and some of it is the gyroscope having crept. So a part of it is
     * made up for, and never much. Returns how much, in radians.
     */
    fun nudge(id: String, aim: Angles?): Float {
        val way = ways[id] ?: return 0f
        val from = north ?: return 0f
        if (!sure || aim == null || !aim.isLevel) return 0f
        val by = (wrap(way.yaw - aim.yaw - from) * NUDGE).coerceIn(-MOST, MOST)
        north = wrap(from + by)
        return by
    }

    /** Each computer was pointed at just now, at the middle of its main screen. The sentence is for the person. */
    fun place(taps: Map<String, Angles>): String? {
        val all = taps.values.toList()
        if (all.any { !it.isLevel }) return "Hold the phone flatter, with its top edge toward the ring."
        for (i in all.indices) for (j in 0 until i) {
            if (hypot(wrap(all[i].yaw - all[j].yaw), all[i].pitch - all[j].pitch) < APART) {
                return "Both came out in the same direction. Point at each ring in turn."
            }
        }
        // One that is off or asleep now stays where it was beside the others.
        val shift = taps.entries.firstNotNullOfOrNull { (id, at) -> ways[id]?.let { wrap(it.yaw - at.yaw) } }
        val others = if (shift == null) emptyMap() else ways - taps.keys
        ways = others + taps.mapValues { (_, at) -> Angles(wrap(at.yaw + (shift ?: 0f)), at.pitch) }
        north = shift ?: 0f
        sure = true
        return null
    }

    /**
     * Which computer the phone points at, by id. [among] has the screens of
     * each one that is there. [now] is the last answer, and stays the answer
     * until another one is clearly nearer, or while the phone is turned away
     * from all of them.
     */
    fun pointsAt(aim: Angles, among: Map<String, List<PcDisplay>>, now: String?): String? {
        if (!sure) return now
        val off = among.mapNotNull { (id, screens) -> beside(id, aim, screens)?.let { id to it } }.toMap()
        val best = off.minByOrNull { it.value.by } ?: return now
        if (best.value.across > REACH) return now
        val held = off[now] ?: return best.key
        return if (best.value.by + SWITCH < held.by) best.key else now
    }

    /** It faces [id]'s own screens, and is not only nearer to them than to any other. */
    fun isAcross(id: String, aim: Angles, screens: List<PcDisplay>) = sure && (beside(id, aim, screens)?.across ?: 1f) < 0f

    /** It is known where [id] is, and that is somewhere else altogether. */
    fun isTurnedAway(id: String, aim: Angles, screens: List<PcDisplay>) = sure && (beside(id, aim, screens)?.across ?: 0f) > REACH

    /** How far beside a computer's screens the phone points, in radians. Below zero it points at them, by that much from their edge. */
    private class Beside(val across: Float, upright: Float) {
        /** Added up, so that a phone held high or low is judged by where it faces, and by its height only where that decides. */
        val by = if (across < 0f && upright < 0f) max(across, upright) else max(across, 0f) + max(upright, 0f)
    }

    private fun beside(id: String, aim: Angles, screens: List<PcDisplay>): Beside? {
        val way = ways[id] ?: return null
        val from = north ?: return null
        val main = mainOf(screens) ?: return null
        val scale = perPixel(main)
        val right = wrap(aim.yaw + from - way.yaw)
        val down = way.pitch - aim.pitch
        return Beside(
            max((screens.minOf { it.x } - main.centerX) * scale - right, right - (screens.maxOf { it.x + it.width } - main.centerX) * scale),
            max((screens.minOf { it.y } - main.centerY) * scale - down, down - (screens.maxOf { it.y + it.height } - main.centerY) * scale),
        )
    }

    companion object {
        private const val REACH = FlingConfig.TARGET_REACH_DEGREES * DEGREE
        private const val SWITCH = FlingConfig.TARGET_SWITCH_DEGREES * DEGREE

        /** How long the phone rests on the first computer it is pointed at: after opening the app, and after a name was tapped. */
        private const val OPENED_MS = 600L
        private const val TOLD_MS = 1600L
        private const val MOVED = 6f * DEGREE
        private const val AGREES = 12f * DEGREE

        private const val NUDGE = 0.3f
        private const val MOST = 4f * DEGREE

        /** Two computers are at least this far apart, or pointing cannot tell them apart. */
        private const val APART = 8f * DEGREE

        /** Radians for each pixel: nobody measures how far away a screen stands, so it is taken to fill a usual part of the view. */
        fun perPixel(main: PcDisplay): Float = FlingConfig.SCREEN_SPAN_DEGREES * DEGREE / main.width
    }
}

/** The screen everything is about: throws land on it, and a grab begins there. */
fun mainOf(screens: List<PcDisplay>): PcDisplay? = screens.firstOrNull { it.primary } ?: screens.firstOrNull()
