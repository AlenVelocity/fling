package dev.fling.app.motion

import kotlin.math.PI
import kotlin.math.abs

/**
 * Where the phone is pointing, as two angles in radians.
 *
 * yaw: turning the phone to the right makes it larger. Its zero is wherever
 *      the gyroscope happened to start, so on its own it says nothing about
 *      the room. [Room] is what gives it a meaning.
 * pitch: how far the phone points above the horizon. Up is positive. This one
 *      is measured against gravity and is always right.
 */
data class Angles(val yaw: Float, val pitch: Float) {
    /**
     * The top edge points somewhere across the room, and not at the ceiling
     * or the floor. Only then does [yaw] say which way that is: a phone held
     * upright can swing through half a circle of it without having turned.
     */
    val isLevel: Boolean get() = abs(pitch) < LEVEL

    private companion object {
        /**
         * Recorded flicks draw the phone back until it stands upright, and by
         * then yaw is off by up to 180 degrees. Under 40 degrees of pitch it
         * stayed within about 16 of where it had been held.
         */
        const val LEVEL = 40f * DEGREE
    }
}

/** A position on the PC's desktop, in the pixels PROTOCOL.md section 2 defines. */
data class DeskPoint(val x: Float, val y: Float)

internal const val DEGREE = PI.toFloat() / 180f

/** Brings an angle into -180°..180°, so differences across the wrap stay small. */
fun wrap(angle: Float): Float {
    val full = 2f * PI.toFloat()
    var a = angle % full
    if (a > PI) a -= full
    if (a < -PI) a += full
    return a
}
