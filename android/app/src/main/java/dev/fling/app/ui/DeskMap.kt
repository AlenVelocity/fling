package dev.fling.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import dev.fling.app.motion.DeskPoint
import dev.fling.app.net.PcDisplay
import kotlin.math.min

/**
 * A small drawing of the PC's monitors, laid out as they really are.
 *
 * It is used twice: in the calibration screen, where [highlight] fills in
 * the monitor to point at, and in the bar at the bottom, where a dot shows
 * where the phone is aiming right now.
 */
@Composable
fun DeskMap(
    displays: List<PcDisplay>,
    modifier: Modifier = Modifier,
    /** Index of the display to draw filled in, or null. */
    highlight: Int? = null,
    aim: DeskPoint? = null,
    color: Color = colors.ink,
    strokeWidth: Float = 2f,
) {
    // The fill fades between monitors when calibration moves to the next one.
    val fills = displays.indices.map { index ->
        val shown by animateFloatAsState(if (index == highlight) 1f else 0f, spring(stiffness = 500f), label = "fill")
        shown
    }

    Canvas(modifier) {
        if (displays.isEmpty()) return@Canvas

        val pad = strokeWidth.dp.toPx()
        val fit = DeskFit(displays, size.width, size.height, pad)
        val factor = fit.factor
        fun place(x: Float, y: Float) = fit.place(x, y)

        // A hair of space between neighbours so they read as separate screens.
        val gap = 1.5.dp.toPx()
        val corner = CornerRadius(min(4.dp.toPx(), size.height * 0.12f))

        displays.forEachIndexed { index, d ->
            val origin = place(d.x.toFloat(), d.y.toFloat()) + Offset(gap / 2, gap / 2)
            val box = Size(d.width * factor - gap, d.height * factor - gap)
            if (fills[index] > 0f) {
                drawRoundRect(color.copy(alpha = fills[index]), origin, box, corner)
            }
            drawRoundRect(color, origin, box, corner, style = Stroke(strokeWidth.dp.toPx()))
        }

        if (aim != null) {
            // Keep the dot inside the drawing even when aiming off the desk.
            val at = place(aim.x, aim.y)
            val dot = Offset(at.x.coerceIn(pad, size.width - pad), at.y.coerceIn(pad, size.height - pad))
            drawCircle(color, radius = 3.5.dp.toPx(), center = dot)
        }
    }
}

/**
 * How the desk is fitted into a drawing: scaled to fit, centred, with
 * [pad] pixels of room for the outline. It converts both ways, so a tap on
 * the drawing can be turned back into a place on the desk.
 */
class DeskFit(displays: List<PcDisplay>, width: Float, height: Float, pad: Float) {
    // The box that holds every monitor, in desktop pixels.
    private val left = displays.minOf { it.x }.toFloat()
    private val top = displays.minOf { it.y }.toFloat()
    private val right = displays.maxOf { it.x + it.width }.toFloat()
    private val bottom = displays.maxOf { it.y + it.height }.toFloat()

    val factor = min((width - 2 * pad) / (right - left), (height - 2 * pad) / (bottom - top))
    private val offsetX = (width - (right - left) * factor) / 2f
    private val offsetY = (height - (bottom - top) * factor) / 2f

    /** Desktop pixels to a place in the drawing. */
    fun place(x: Float, y: Float) = Offset(offsetX + (x - left) * factor, offsetY + (y - top) * factor)

    /** A place in the drawing to desktop pixels. */
    fun toDesk(at: Offset) = DeskPoint(left + (at.x - offsetX) / factor, top + (at.y - offsetY) / factor)
}

/** "the left screen", "the right screen", "the middle screen", "screen 2". */
fun screenName(index: Int, count: Int): String = when {
    count == 1 -> "the screen"
    count == 2 -> if (index == 0) "the left screen" else "the right screen"
    count == 3 -> listOf("the left screen", "the middle screen", "the right screen")[index]
    else -> "screen ${index + 1}"
}
