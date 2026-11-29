package dev.fling.app.motion

import dev.fling.app.FlingConfig
import dev.fling.app.net.PcDisplay
import kotlin.math.PI
import kotlin.math.hypot

/**
 * Which of several computers the phone is pointing at.
 *
 * Each calibrated computer turns the phone's aim into a place on its own
 * desk. The computer whose screens that place is on, or closest to, is the
 * one being pointed at. Because every calibration is measured against the
 * same compass direction, two computers on one table are simply two patches
 * of the same view, and swinging the phone from one to the other is enough
 * to say which one a throw is for.
 *
 * Nothing in here touches Android, so the tests can drive it directly.
 */
object Pointing {

    /**
     * How far outside its screens a computer is being pointed at, as an
     * angle in radians. Zero means the phone points at one of its screens.
     */
    fun offBy(point: DeskPoint, displays: List<PcDisplay>, pixelsPerRadian: Float): Float {
        if (displays.isEmpty() || pixelsPerRadian <= 0f) return Float.MAX_VALUE
        val nearest = nearestOnDesk(point, displays)
        return hypot(nearest.x - point.x, nearest.y - point.y) / pixelsPerRadian
    }

    /**
     * Picks the computer being pointed at.
     *
     * [offBy] has one entry per computer, from the function above, or null
     * for a computer that is not calibrated. [current] is the entry that
     * was picked last time, or null.
     *
     * The answer changes only when another computer is clearly closer, so a
     * hand that wavers on the line between two screens does not flip back
     * and forth. Pointing at nothing in particular (the ceiling, the floor)
     * leaves the answer as it was.
     */
    fun choose(offBy: List<Float?>, current: Int?): Int? {
        val held = current?.takeIf { it in offBy.indices && offBy[it] != null }
        var best: Int? = null
        for (i in offBy.indices) {
            val off = offBy[i] ?: continue
            if (best == null || off < offBy[best]!!) best = i
        }
        if (best == null) return held
        val bestOff = offBy[best]!!
        if (bestOff > REACH) return held
        if (held == null || held == best) return best
        return if (bestOff + SWITCH < offBy[held]!!) best else held
    }

    private const val DEGREE = (PI / 180.0).toFloat()
    private const val REACH = FlingConfig.TARGET_REACH_DEGREES * DEGREE
    private const val SWITCH = FlingConfig.TARGET_SWITCH_DEGREES * DEGREE
}
