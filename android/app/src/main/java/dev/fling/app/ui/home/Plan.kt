package dev.fling.app.ui.home

import kotlin.math.max
import kotlin.math.min

/** Every print is drawn this large, and then stands there as large as there is room for. */
const val PRINT_W = 268f
const val PRINT_H = 303f

/**
 * Where everything is on a screen of this size, in dp from its top left. [top]
 * and [bottom] are what Android keeps for itself there, and [font] is how much
 * larger than usual somebody wants the letters.
 */
data class Plan(val width: Float, val height: Float, val top: Float = 24f, val bottom: Float = 24f, val font: Float = 1f) {
    val large = font > 1.12f

    /** A phone that is unfolded, or something larger still. */
    val wide = width >= 600
    val narrow = width < 340 || large

    /** The header. */
    val head = max(top + 5, 16f)
    val headHeight = if (large) 74f else 62f

    /** What is below the lip at home: words from here on, and one row of buttons this high, so far above the bottom. */
    val words = 35f
    val row = if (height < 720) 61f else 72f
    val foot = max(bottom + 16, if (height < 720) 35f else 49f)

    /** How high the middle of the lip is with a page open. */
    val up = head + headHeight + if (large) 26f else 20f

    /** And at home. Words that are larger than usual need more of the front. */
    val home = min(height * .613f, height - foot - row - words - (94 * font + 14)).coerceAtLeast(up + 90).coerceAtMost(max(up + 90, height - 150))

    /** And with the library open. */
    val down = height - (13 + (if (large) 60 else 54) + max(if (large) 38f else 32f, bottom + 8))

    /** How wide a print stands there, how far its neighbours are away, and how much larger than drawn that is. */
    val print = min(min(width - 108, if (wide) 320f else 282f), (home - up - 41) / 1.04f).coerceAtLeast(64f)
    val apart = if (wide) max(221f, print * .69f) else print * .655f
    val scale = print / PRINT_W
    val tall = PRINT_H * scale

    /** How far words and buttons keep from the sides. */
    val side = if (width < 340) 16f else 24f

    /** Rows of buttons do not get wider than this. */
    val most = 470f

    /** How wide the row is with a word at each side of the button, and how much wider than each of them that is. */
    val across = min(width - if (narrow) 12 else 32, most)
    val button = if (narrow) 1.3f else 1.6f

    /** How high the lip hangs at [y], from its sides to its middle. It hangs deepest at home. */
    fun bend(y: Float): Float = if (y <= home) {
        10 + 25 * ((y - up) / (home - up)).coerceIn(0f, 1f)
    } else {
        35 - 20 * ((y - home) / (down - home)).coerceIn(0f, 1f)
    }
}
