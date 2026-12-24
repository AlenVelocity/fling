package dev.fling.app.motion

import dev.fling.app.FlingConfig
import dev.fling.app.net.PcDisplay
import kotlin.math.PI
import kotlin.math.abs

/**
 * Where the phone is pointing, as two angles in radians.
 *
 * yaw: the compass-like direction. Turning the phone to the right makes it
 *      larger. Its zero is arbitrary, which is why calibration is needed.
 * pitch: how far the phone points above the horizon. Up is positive.
 */
data class Angles(val yaw: Float, val pitch: Float)

/** A position on the PC's desktop, in the pixels PROTOCOL.md section 2 defines. */
data class DeskPoint(val x: Float, val y: Float)

/**
 * The result of a calibration: a way to turn angles into a desktop position.
 *
 * The model is deliberately simple. Moving the aim by one radian moves the
 * landing point by [pixelsPerRadian], the same sideways and up and down.
 * That holds well for monitors arranged in an arc around you and well enough
 * for flat ones at desk distance.
 *
 * One refinement: monitors seldom sit exactly as Windows draws them. One
 * stands a little higher than its picture in Display Settings, or is turned
 * toward you. [slantY] and [slantX] tilt the mapping so that every spot you
 * pointed at during calibration comes back exactly, instead of splitting
 * the difference between them.
 */
class AimMapping(
    /** Yaw is measured from this reference so that wrap-around at ±180° cannot land between two samples. */
    private val yawReference: Float,
    private val meanRight: Float,
    private val meanDown: Float,
    private val meanX: Float,
    private val meanY: Float,
    val pixelsPerRadian: Float,
    /** Pixels the aim moves down for each radian it turns to the right. */
    val slantY: Float = 0f,
    /** Pixels the aim moves right for each radian it tips down. */
    val slantX: Float = 0f,
) {
    fun toDesk(angles: Angles): DeskPoint {
        val right = wrap(angles.yaw - yawReference) - meanRight
        val down = -angles.pitch - meanDown // the desktop's y axis grows downward
        return DeskPoint(
            x = meanX + pixelsPerRadian * right + slantX * down,
            y = meanY + pixelsPerRadian * down + slantY * right,
        )
    }

    /** How far the aim moves for a turn of [right] and [down], in radians. */
    fun across(right: Float, down: Float) = DeskPoint(
        x = pixelsPerRadian * right + slantX * down,
        y = pixelsPerRadian * down + slantY * right,
    )

    /** The same mapping after every yaw has been moved by [shift]. */
    fun shifted(shift: Float) = AimMapping(
        wrap(yawReference + shift), meanRight, meanDown, meanX, meanY, pixelsPerRadian, slantY, slantX,
    )

    /** The eight numbers as text, to keep between launches. */
    fun store(): String = listOf(yawReference, meanRight, meanDown, meanX, meanY, pixelsPerRadian, slantY, slantX).joinToString(",")

    companion object {
        /** For a computer that was never calibrated: its [main] monitor is where the phone points now. */
        fun guess(main: PcDisplay, aim: Angles) = AimMapping(
            aim.yaw, 0f, -aim.pitch, main.centerX, main.centerY, main.width / (FlingConfig.SINGLE_SCREEN_SPAN_DEGREES * (PI.toFloat() / 180f)),
        )

        /** The reverse of [store]. Null for anything it did not write. */
        fun restore(text: String?): AimMapping? {
            val n = text?.split(',')?.map { it.toFloatOrNull() ?: return null } ?: return null
            if (n.size != 8 || n.any { !it.isFinite() } || n[5] <= 0f) return null
            return AimMapping(n[0], n[1], n[2], n[3], n[4], n[5], n[6], n[7])
        }
    }
}

sealed interface CalibrationResult {
    data class Ok(val mapping: AimMapping) : CalibrationResult

    /** [reason] is a sentence to show the person. */
    data class Failed(val reason: String) : CalibrationResult
}

object Calibration {

    /**
     * Works out the mapping from one sample per display: the display, and
     * the angles the phone had when the person pointed at its middle.
     */
    fun solve(samples: List<Pair<PcDisplay, Angles>>): CalibrationResult {
        if (samples.isEmpty()) return CalibrationResult.Failed("There is no screen to calibrate against.")

        val yawReference = samples.first().second.yaw
        // Each sample as (right, down) angles and the (x, y) pixels they mean.
        val right = samples.map { wrap(it.second.yaw - yawReference) }
        val down = samples.map { -it.second.pitch }
        val x = samples.map { it.first.centerX }
        val y = samples.map { it.first.centerY }

        val meanRight = right.average().toFloat()
        val meanDown = down.average().toFloat()
        val meanX = x.average().toFloat()
        val meanY = y.average().toFloat()

        var slantY = 0f
        var slantX = 0f
        val pixelsPerRadian: Float = if (samples.size == 1) {
            // One screen: nothing to measure between, so assume how much of
            // the view it fills.
            val span = FlingConfig.SINGLE_SCREEN_SPAN_DEGREES * (PI.toFloat() / 180f)
            samples.first().first.width / span
        } else {
            // Screens side by side are told apart by yaw; stacked ones by
            // pitch. Use whichever direction they are spread along, and fit
            // the best straight line through the samples (least squares).
            val sideBySide = (x.max() - x.min()) >= (y.max() - y.min())
            val angle = if (sideBySide) right else down
            val pixel = if (sideBySide) x else y
            val meanAngle = if (sideBySide) meanRight else meanDown
            val meanPixel = if (sideBySide) meanX else meanY

            var spread = 0f
            var together = 0f
            for (i in samples.indices) {
                spread += (angle[i] - meanAngle) * (angle[i] - meanAngle)
                together += (angle[i] - meanAngle) * (pixel[i] - meanPixel)
            }
            // Less than about two degrees between the samples.
            if (spread < 0.0006f * samples.size) {
                return CalibrationResult.Failed("The phone pointed at nearly the same spot each time. Aim at the middle of each screen.")
            }
            val slope = together / spread
            if (slope <= 0f) {
                return CalibrationResult.Failed("The screens came out in the wrong order. Point at the one with the ring.")
            }

            // What the straight mapping gets wrong across the spread: for
            // screens side by side, how far off each one's height is. Fit
            // a slant to that, the same least-squares way.
            val across = if (sideBySide) down else right
            val acrossPixel = if (sideBySide) y else x
            val meanAcross = if (sideBySide) meanDown else meanRight
            val meanAcrossPixel = if (sideBySide) meanY else meanX
            var leftOver = 0f
            for (i in samples.indices) {
                val predicted = meanAcrossPixel + slope * (across[i] - meanAcross)
                leftOver += (angle[i] - meanAngle) * (acrossPixel[i] - predicted)
            }
            val slant = leftOver / spread
            // A slant steeper than 1 in 2 is a slip of the hand, not a desk.
            if (abs(slant) <= slope * 0.5f) {
                if (sideBySide) slantY = slant else slantX = slant
            }
            slope
        }

        // Guard against a wild result from a slip of the hand: one radian is
        // 57 degrees, so this allows a desk between 6 and 340 degrees wide
        // for a 5120 pixel desktop.
        if (pixelsPerRadian < 300f || pixelsPerRadian > 50_000f) {
            return CalibrationResult.Failed("That did not look right. Try again, pointing at the middle of each screen.")
        }

        return CalibrationResult.Ok(AimMapping(yawReference, meanRight, meanDown, meanX, meanY, pixelsPerRadian, slantY, slantX))
    }
}

/** Brings an angle into -180°..180°, so differences across the wrap stay small. */
fun wrap(angle: Float): Float {
    val full = 2f * PI.toFloat()
    var a = angle % full
    if (a > PI) a -= full
    if (a < -PI) a += full
    return a
}

/** Whether a point is on the desk, or within [margin] desk-widths of it. */
fun isNearDesk(point: DeskPoint, displays: List<PcDisplay>, margin: Float): Boolean {
    if (displays.isEmpty()) return false
    val left = displays.minOf { it.x }.toFloat()
    val right = displays.maxOf { it.x + it.width }.toFloat()
    val top = displays.minOf { it.y }.toFloat()
    val bottom = displays.maxOf { it.y + it.height }.toFloat()
    val slack = abs(right - left) * margin
    return point.x in (left - slack)..(right + slack) && point.y in (top - slack)..(bottom + slack)
}
