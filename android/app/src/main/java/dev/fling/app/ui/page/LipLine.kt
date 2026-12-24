package dev.fling.app.ui.page

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import dev.fling.app.ui.Palette

/** The lip of a pocket that stands in front of another, drawn from the middle of its hem at 0. */
internal class LipLine(private val colors: Palette) {
    private val line = Path()
    private val whole = Path()

    /** [below] is how far under the pocket's own lip it is. There its shade falls on the page before. */
    fun DrawScope.draw(below: Float) {
        val ends = ENDS * density
        // The middle of the curve hangs half as low as its handle.
        line.reset()
        line.moveTo(0f, -ends)
        line.quadraticTo(size.width / 2, ends, size.width, -ends)
        whole.reset()
        whole.addPath(line)
        whole.lineTo(size.width, size.height)
        whole.lineTo(0f, size.height)
        whole.close()
        val shade = .11f * (below / (24 * density)).coerceIn(0f, 1f)
        if (shade > 0) for (i in 1..5) translate(0f, -i * 1.4f * density) {
            drawPath(line, SHADE.copy(alpha = shade), style = Stroke(2.8f * density))
        }
        drawPath(whole, colors.front)
        drawPath(line, colors.hem, style = Stroke(2 * density))
        translate(0f, 9 * density) {
            drawPath(
                line, colors.stitch,
                style = Stroke(1.55f * density, cap = StrokeCap.Butt, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6 * density, 5 * density))),
            )
        }
    }

    companion object {
        /** How much higher the lip is at the sides. */
        const val ENDS = 10f
        private val SHADE = Color(0xFF231404)
    }
}
