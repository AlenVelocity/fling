package dev.fling.app.motion

import dev.fling.app.FlingConfig
import dev.fling.app.net.DeskBox
import dev.fling.app.net.PcDisplay
import kotlin.math.exp
import kotlin.math.hypot

/**
 * Works out where the grab marker is while the Grab button is held.
 *
 * There are two ways to steer it, and one aimer does one or the other:
 *
 *  - Pointing ([pointing] true): the marker follows where the phone points,
 *    steadied so it can rest on something as small as a link. Sliding the
 *    thumb away from where it pressed starts a box: the marker's place at
 *    that moment becomes one corner, and the thumb drags the opposite one.
 *
 *  - Thumb only ([pointing] false, for an uncalibrated phone or when motion
 *    is switched off): the marker starts at [start] and the thumb moves it,
 *    the way a finger moves a pointer on a laptop's trackpad.
 *
 * Nothing in here touches Android, so the tests can drive it directly.
 */
class GrabAimer(
    private val pointing: Boolean,
    start: DeskPoint,
    private val displays: List<PcDisplay>,
) {
    /** Where the marker is now, in desktop pixels. */
    var marker: DeskPoint = start
        private set

    /** The box being drawn, or null while pointing at one thing. */
    var box: DeskBox? = null
        private set

    private var lastPointingMs = 0L

    /** Recent marker places, oldest first, for [release]. */
    private val history = ArrayDeque<Pair<Long, DeskPoint>>()

    // Box drawing: the corner that stays put, and where the thumb was when
    // the box began, so the box starts at nothing instead of jumping.
    private var anchor: DeskPoint? = null
    private var thumbAtStartX = 0f
    private var thumbAtStartY = 0f

    /** A fresh reading of where the phone points. Ignored once a box is being drawn. */
    fun onPointing(raw: DeskPoint, timeMs: Long) {
        if (!pointing || anchor != null) return
        val dt = if (lastPointingMs == 0L) 0f else (timeMs - lastPointingMs) / 1000f
        lastPointingMs = timeMs
        // The first reading is taken as it is; later ones close part of the gap.
        val blend = if (dt <= 0f) 1f else 1f - exp(-dt / FlingConfig.GRAB_SMOOTHING_SECONDS)
        marker = DeskPoint(marker.x + (raw.x - marker.x) * blend, marker.y + (raw.y - marker.y) * blend)
        remember(timeMs)
    }

    /** How far the thumb is from where it pressed, in dp. */
    fun onThumb(dxDp: Float, dyDp: Float, timeMs: Long) {
        if (!pointing) {
            if (origin == null) origin = marker
            val from = origin!!
            marker = clampToDesk(
                DeskPoint(
                    from.x + dxDp * FlingConfig.GRAB_PIXELS_PER_DP,
                    from.y + dyDp * FlingConfig.GRAB_PIXELS_PER_DP,
                ),
            )
            remember(timeMs)
            return
        }

        if (anchor == null) {
            if (hypot(dxDp, dyDp) < FlingConfig.GRAB_BOX_START_DP) return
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

    /** Where the marker started, for thumb-only steering. */
    private var origin: DeskPoint? = null

    /**
     * The thumb lifted. Returns what to take: the box if one was drawn,
     * otherwise the point the marker was on a moment before, because the act
     * of letting go moves the phone.
     */
    fun release(timeMs: Long): Pair<DeskPoint, DeskBox?> {
        box?.let { return marker to it }
        if (!pointing) return marker to null
        val before = timeMs - FlingConfig.GRAB_RELEASE_LOOKBACK_MS
        val steady = history.lastOrNull { it.first <= before } ?: history.firstOrNull()
        return (steady?.second ?: marker) to null
    }

    private fun remember(timeMs: Long) {
        history.addLast(timeMs to marker)
        while (history.size > 1 && timeMs - history.first().first > HISTORY_MS) history.removeFirst()
    }

    private fun clampToDesk(p: DeskPoint): DeskPoint = nearestOnDesk(p, displays)

    private companion object {
        const val HISTORY_MS = 600L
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
