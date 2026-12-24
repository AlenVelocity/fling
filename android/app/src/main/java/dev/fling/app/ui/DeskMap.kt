package dev.fling.app.ui

import androidx.compose.ui.geometry.Offset
import dev.fling.app.motion.DeskPoint
import dev.fling.app.net.PcDisplay
import kotlin.math.min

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
