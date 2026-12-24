package dev.fling.app.ui.browse

import java.util.Locale

/**
 * Where the tiles of the library are, in dp, for a screen that is [width]
 * wide and somebody who reads letters [letters] times as large. It is known
 * before anything is drawn, so that a print can already fly to its tile.
 */
data class LibraryPlan(val width: Float, val letters: Float = 1f) {
    val columns get() = if (width >= 600) 5 else 3
    val side get() = if (width < 360) 16f else 20f
    val tile get() = (width - 2 * side - (columns - 1) * GAP) / columns

    /** One of the pockets that stand in a row. On a narrow phone the third one still looks in, to say that there are more. */
    val pouch get() = minOf(144f, (width - side) / 2.32f)

    /**
     * A whole page is too much for one frame. So it is made in steps, one a
     * frame and in the order in which it comes up: how many of the [pockets]
     * and of the [tiles] there are at [step]. In a folder ([inside]) the
     * pockets lie in rows like the tiles, and elsewhere they are one row.
     */
    fun made(step: Int, pockets: Int, tiles: Int, inside: Boolean): Pair<Int, Int> {
        if (step >= STEPS) return pockets to tiles
        val before = if (inside) (pockets + columns - 1) / columns else minOf(pockets, 3)
        val open = minOf(pockets, if (inside) (step + 1) * columns else if (step < 2) step + 1 else pockets)
        return open to minOf(tiles, maxOf(0, step + 1 - before) * columns)
    }

    /** The heading and, under it, the tabs or what takes a whole album. */
    val head get() = HEADING + TABS * maxOf(1f, 1 + (letters - 1) * .6f)

    /** The left and the top of the tile at [at], when nothing is above the tiles and nothing is scrolled. */
    fun place(at: Int): Pair<Float, Float> =
        side + at % columns * (tile + GAP) to head + ABOVE + at / columns * (tile + GAP)

    companion object {
        /** More rows than there are on any screen, unfolded and on its side as well. */
        const val STEPS = 12

        const val GAP = 8f
        const val ROUND = 6f
        const val HEADING = 52f
        const val TABS = 48f

        /** Between the tabs and the first tile. */
        const val ABOVE = 12f
    }
}

/** "Done", "Done (3)", "Done (1,204)". */
internal fun doneWords(count: Int) = if (count == 0) "Done" else "Done (${digits(count)})"

/** What the bar says that takes all of a place, [taken] of [count] being taken. */
internal fun allWords(taken: Int, count: Int) = when (taken) {
    0 -> "Take all ${digits(count)}"
    count -> "All ${digits(count)} selected"
    else -> "${digits(taken)} of ${digits(count)} selected"
}

internal fun digits(n: Int): String = "%,d".format(Locale.UK, n)

/** "214 photos", "1 file". */
internal fun counted(n: Int, one: String): String = "${digits(n)} $one${if (n == 1) "" else "s"}"
