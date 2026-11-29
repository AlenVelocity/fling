package dev.fling.app.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.fling.app.R

/**
 * Fling's colours. The same values are in pc/src/tokens.css, and DESIGN.md
 * says what each one is for. Change both files together.
 */
data class Palette(
    /** The whole screen. */
    val field: Color,
    /** Pressed surfaces and the empty-hand outline. */
    val fieldSunk: Color,
    /** The card. */
    val card: Color,
    /** Text, and the primary button. */
    val ink: Color,
    /** Secondary text on the field. */
    val inkSoft: Color,
    /** Secondary text on the card. */
    val cardSoft: Color,
    /** Text and icons drawn on a card, which stays light or dark with the theme. */
    val onCard: Color,
    /** The yellow of tags and the aim dot. The same in both themes. */
    val sun: Color,
    val danger: Color,
)

val LightPalette = Palette(
    field = Color(0xFFFFD644),
    fieldSunk = Color(0xFFF2C22B),
    card = Color(0xFFFFFDF7),
    ink = Color(0xFF17140D),
    inkSoft = Color(0xFF5C5120),
    cardSoft = Color(0xFF6B665A),
    onCard = Color(0xFF17140D),
    sun = Color(0xFFFFD644),
    danger = Color(0xFFC7341C),
)

/** Dark mode is the light design with the field switched off. */
val DarkPalette = Palette(
    field = Color(0xFF14120C),
    fieldSunk = Color(0xFF0C0B07),
    card = Color(0xFF24211A),
    ink = Color(0xFFF5EED8),
    inkSoft = Color(0xFFA69E88),
    cardSoft = Color(0xFFA69E88),
    onCard = Color(0xFFF5EED8),
    sun = Color(0xFFFFD644),
    danger = Color(0xFFFF8A70),
)

/** The ink of the light theme, for anything drawn on yellow in either theme. */
val InkOnSun = Color(0xFF17140D)

val LocalPalette = staticCompositionLocalOf { LightPalette }

/** Shorthand: `colors.ink` anywhere inside [FlingTheme]. */
val colors: Palette
    @Composable get() = LocalPalette.current

/**
 * Gabarito is a variable font: one file holds every weight. Each entry
 * below asks that file for one weight. Compose still marks choosing a
 * weight this way as experimental, hence the opt-in.
 */
@OptIn(ExperimentalTextApi::class)
private fun gabarito(weight: Int) = Font(
    resId = R.font.gabarito,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val Gabarito = FontFamily(gabarito(400), gabarito(500), gabarito(600), gabarito(700), gabarito(800))

/** The type scale from DESIGN.md: 13 / 15 / 17 / 22 / 30 / 44. */
object Type {
    val wordmark = TextStyle(fontFamily = Gabarito, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp, letterSpacing = (-0.02).em)
    val title = TextStyle(fontFamily = Gabarito, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 33.sp, letterSpacing = (-0.02).em)
    val heading = TextStyle(fontFamily = Gabarito, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 26.sp, letterSpacing = (-0.01).em)
    val body = TextStyle(fontFamily = Gabarito, fontWeight = FontWeight.Normal, fontSize = 17.sp, lineHeight = 24.sp)
    val label = TextStyle(fontFamily = Gabarito, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 22.sp)
    val small = TextStyle(fontFamily = Gabarito, fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 20.sp)
    val tiny = TextStyle(fontFamily = Gabarito, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 17.sp)
    val digit = TextStyle(fontFamily = Gabarito, fontWeight = FontWeight.ExtraBold, fontSize = 30.sp)
}

/**
 * The one easing curve for things that are not springs: quick to start,
 * gentle to stop. The same curve as --ease-out on the PC.
 */
val EaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)

@Composable
fun FlingTheme(content: @Composable () -> Unit) {
    val palette = if (isSystemInDarkTheme()) DarkPalette else LightPalette
    CompositionLocalProvider(LocalPalette provides palette, content = content)
}
