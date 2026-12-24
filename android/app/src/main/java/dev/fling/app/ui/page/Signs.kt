package dev.fling.app.ui.page

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import dev.fling.app.ui.Landing

/**
 * Fling's few signs, all cut from the same cloth: filled shapes with edges
 * that are not quite straight. The window on the computer has the same ones
 * (signs.ts). They are drawn in a square of 24.
 */
enum class Signs(private val cut: String, val line: Boolean = false) {
    Silk("M1 8C9 -2 15 11 23 2L20 16C13 25 8 12 1 22L5 9C11 5 16 16 23 2C13 14 9 1 1 8"),
    Flock("M1 9h3v3H1zM6 4h4v4H6zM6 11h6v6H6zM13 1h3v3h-3zM14 8h5v5h-5zM20 5h3v3h-3zM15 16h4v4h-4zM10 20h3v3h-3zM2 17h2v2H2z"),
    Glass("M1 1L11 9L8 2L22 1L13 11L23 5V20L13 13L17 23L3 22L11 12L1 18Z"),
    Slam("M4 2H20V15H4ZM0 17L5 19H19L24 17L20 22H4Z"),
    Surface("M2 12Q5 9 10 12T22 11V15Q18 18 12 16T2 16ZM2 18Q6 16 12 18T22 17V20Q18 23 12 21T2 21ZM12 1Q21 12 12 10Q4 11 12 1"),

    Computer("M1 3Q12 4 23 2L22 17L14 18V20H19V22H5V20H10V18L2 17ZM4 6L5 14Q12 15 19 14L20 5Q12 7 4 6"),
    Library("M0 6L4.5 5L6 19L3 20ZM7 3L19 2L20 18L8 19ZM21 6L24 7L22 20L21 19Z"),
    Receive("M1 12Q6 15 10 15L14 14Q17 14 15 16L10 18L15 17L21 13Q25 11 23 15L15 21Q13 23 8 21L1 19ZM6 2L18 1L17 11L6 12Z"),
    Fling("M3 12Q8 5 15 1L22 12L16 10Q13 16 7 22L9 16L4 20Q10 11 10 9Z"),
    Disc("M12 1A11 11 0 1 0 12 23A11 11 0 1 0 12 1ZM12 4Q7 12 12 20A8 8 0 0 0 12 4Z"),
    More("M2 10L6 9.6L6.4 14L2.2 14.3ZM10 9.8L14.2 9.6L14 14.2L9.8 14ZM18 9.6L22 10L21.7 14.3L17.8 14Z"),

    Close("M5 5L19 19M5 19L19 5", line = true),
    Back("M10 5L3 12L10 19M3 12H21", line = true),
    Check("M4 12L9 17L20 6", line = true);

    val path: Path by lazy {
        // The first five cross themselves, and are whole where they do. The others have holes.
        PathParser().parsePathString(cut).toPath().apply { fillType = if (ordinal < 5) PathFillType.NonZero else PathFillType.EvenOdd }
    }

    companion object {
        fun of(landing: Landing): Signs = when (landing) {
            Landing.Silk -> Silk
            Landing.Flock -> Flock
            Landing.Glass -> Glass
            Landing.Slam -> Slam
            Landing.Surface -> Surface
        }
    }
}

/** [sign], [size] by [size] pixels large, with its corner at [x], [y]. */
fun DrawScope.sign(sign: Signs, size: Float, tint: Color, x: Float = 0f, y: Float = 0f, thick: Float = 2f) {
    withTransform({
        translate(x, y)
        scale(size / 24, size / 24, Offset.Zero)
    }) {
        if (sign.line) drawPath(sign.path, tint, style = Stroke(thick, cap = StrokeCap.Round, join = StrokeJoin.Round))
        else drawPath(sign.path, tint)
    }
}

/** A sign by itself. It says nothing: what it is on has the words. */
@Composable
fun Sign(sign: Signs, size: Dp, tint: Color, modifier: Modifier = Modifier, thick: Float = 2f) {
    Spacer(modifier.size(size).drawBehind { sign(sign, this.size.width, tint, thick = thick) })
}
