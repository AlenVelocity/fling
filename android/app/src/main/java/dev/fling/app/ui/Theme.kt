package dev.fling.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Fling's colours. The prints have their own, in library/FileSheet.kt. */
data class Palette(
    /** The whole screen, and the inside of the pocket. */
    val field: Color,
    /** Text, the lip, and the one button. */
    val ink: Color,
    /** Small text on the field. */
    val soft: Color,
    /** The edge of the pocket, and its stitches. */
    val hem: Color,
    val stitch: Color,
    /** The front of the pocket. Pages are printed on it. */
    val front: Color,
    /** What photos and words are printed on. */
    val paper: Color,
)

val LightPalette = Palette(
    field = Color(0xFFFFD21F), ink = Color(0xFF1A1209), soft = Color(0xFF604909),
    hem = Color(0xFFB98911), stitch = Color(0xFF886810), front = Color(0xFFFFD21F), paper = Color(0xFFFFF7E6),
)
val DarkPalette = Palette(
    field = Color(0xFF15110C), ink = Color(0xFFFFD21F), soft = Color(0xFFD5BD85),
    hem = Color(0xFF896825), stitch = Color(0xFFAE8837), front = Color(0xFF1D1811), paper = Color(0xFFFFF7E6),
)

val LocalPalette = staticCompositionLocalOf { LightPalette }

/** Shorthand: `colors.ink` anywhere inside [FlingTheme]. */
val colors: Palette
    @Composable get() = LocalPalette.current

/** Yellow, or [dark] for somebody who chose that. The phone's own setting has no say in it. */
@Composable
fun FlingTheme(dark: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalPalette provides if (dark) DarkPalette else LightPalette, content = content)
}
