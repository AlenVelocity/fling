package dev.fling.app.ui.page

import kotlin.math.ceil

/**
 * The sizes on a page that is [width] by [height] dp, for somebody who reads
 * letters [letters] times as large. Nothing here touches Android.
 */
data class Fit(val width: Float, val height: Float, val letters: Float) {
    val small get() = width < 360
    val side get() = if (small) 16f else 24f

    /** What can be pressed stays within reach on an unfolded phone. */
    val wide get() = minOf(width - 2 * side, MOST)

    /** There is less room up and down than the pages were made for. */
    val low get() = height < 560 || letters > 1.15f && height < 640

    val heading get() = if (small) 30f else if (width >= 600) 42f else 36f

    /** The monitor on the Landing page: as wide as the page, unless that leaves nothing for what is under it. */
    val monitor get() = minOf(wide, (height - 24 - 48 - 84 - 54 - 150 - (letters - 1) * 90) * 1.5f).coerceAtLeast(150f)

    /** The names of the five landings, side by side. "Surface" is 3.45 times as wide as its letters are high. */
    val choice get() = minOf(15f, (wide / 5 - 5) / 3.45f / letters)

    /** A key to type digits with. */
    val key get() = ((height - 24 - 48 - 190 - (letters - 1) * 120) / 4).coerceIn(48f, 68f)

    companion object {
        const val MOST = 470f

        /** From the middle of the lip to the heading. */
        const val TOP = 24f
    }
}

/**
 * [text], or what is left of it when it is cut in the middle until it [fits].
 * The end of a name often says more than its middle: "DESKTOP-…M9A" is one of
 * several, and a file keeps its ending.
 */
fun shorten(text: String, fits: (String) -> Boolean): String {
    if (fits(text)) return text
    val points = text.codePoints().toArray()
    fun cut(n: Int): String {
        val front = ceil(n * .54).toInt()
        val back = n - front
        return String(points, 0, front).trimEnd() + "…" + String(points, points.size - back, back).trimStart()
    }
    // The longest that fits. More letters are never narrower.
    var low = 0
    var high = points.size - 1
    while (low < high) {
        val middle = (low + high + 1) / 2
        if (fits(cut(middle))) low = middle else high = middle - 1
    }
    return if (low == 0) "…" else cut(low)
}
