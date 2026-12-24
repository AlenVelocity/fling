package dev.fling.app.browse

import dev.fling.app.library.Item
import dev.fling.app.library.Recent
import dev.fling.app.library.Tab
import dev.fling.app.ui.browse.LibraryPlan
import dev.fling.app.ui.browse.Stroke
import dev.fling.app.ui.browse.allWords
import dev.fling.app.ui.browse.doneWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryTest {
    @Test
    fun `the tiles fill the width, three to a row and five on an unfolded phone`() {
        for ((width, columns) in listOf(320f to 3, 360f to 3, 390f to 3, 700f to 5)) {
            val plan = LibraryPlan(width)
            assertEquals(columns, plan.columns)
            assertEquals(width, 2 * plan.side + columns * plan.tile + (columns - 1) * LibraryPlan.GAP, .01f)
            // Large enough for a finger, and for the check mark on it.
            assertTrue(plan.tile >= 90)
        }
    }

    @Test
    fun `a tile's place is known before it is drawn`() {
        val plan = LibraryPlan(390f)
        val top = plan.head + LibraryPlan.ABOVE
        assertEquals(20f to top, plan.place(0))
        assertEquals(20f + 2 * (plan.tile + 8) to top, plan.place(2))
        assertEquals(20f to top + plan.tile + 8, plan.place(3))
    }

    @Test
    fun `on a narrow phone the third pocket looks in, on a wide one they do not grow`() {
        for (width in listOf(320f, 360f, 390f)) {
            val plan = LibraryPlan(width)
            val third = plan.side + 2 * (plan.pouch + LibraryPlan.GAP)
            assertTrue("$width", width - third in 16f..plan.pouch)
        }
        assertEquals(144f, LibraryPlan(700f).pouch, 0f)
    }

    @Test
    fun `a page is made a row at a time, and in the end all of it is there`() {
        val plan = LibraryPlan(360f)
        // The three pockets in sight come before the first tiles.
        assertEquals(listOf(1 to 0, 2 to 0, 30 to 0, 30 to 3), (0..3).map { plan.made(it, 30, 3000, inside = false) })
        assertEquals(listOf(0 to 3, 0 to 6), (0..1).map { plan.made(it, 0, 3000, inside = false) })
        // In a folder they lie in rows, and what is loose begins under them.
        assertEquals(listOf(3 to 0, 4 to 0, 4 to 3), (0..2).map { plan.made(it, 4, 50, inside = true) })
        for (pockets in listOf(0, 1, 2, 3, 40)) for (tiles in listOf(0, 1, 5000)) for (inside in listOf(true, false)) {
            assertEquals(pockets to tiles, plan.made(LibraryPlan.STEPS, pockets, tiles, inside))
            // Nothing that was there goes away again.
            val steps = (0..LibraryPlan.STEPS).map { plan.made(it, pockets, tiles, inside) }
            assertTrue(steps.zipWithNext().all { (a, b) -> a.first <= b.first && a.second <= b.second })
            // The one row above the tiles is there before them.
            assertTrue(steps.all { it.second == 0 || it.first == pockets })
        }
    }

    private fun tiles(vararg keys: String): List<Recent> = keys.map { Recent.Saved(Item(it, Tab.Photos, it, "image/jpeg", 1, 1)) }
    private fun List<Recent>?.keys() = this?.map { it.key }

    @Test
    fun `a finger goes over tiles by their keys, there and back`() {
        val stroke = Stroke(tiles("a", "b", "c", "d"), "b")
        assertEquals(listOf("b"), stroke.upTo("b").keys())
        assertEquals(listOf("b", "c", "d"), stroke.upTo("d").keys())
        assertEquals(listOf("b", "a"), stroke.upTo("a").keys())
        assertNull(stroke.upTo("new"))
        assertNull(Stroke(tiles("a"), "gone").upTo("a"))
    }

    @Test
    fun `it is over when something came or went under it`() {
        val before = tiles("a", "b", "c", "d")
        val stroke = Stroke(before, "d")
        assertFalse(stroke.isOver(before))
        // Read again and found the same: nobody would understand why it should stop.
        assertFalse(stroke.isOver(tiles("a", "b", "c", "d")))
        assertTrue(stroke.isOver(tiles("a", "b", "c")))
        assertTrue(stroke.isOver(tiles("new", "a", "b", "c", "d")))
        assertTrue(stroke.isOver(tiles("a", "c", "b", "d")))
        assertTrue(stroke.isOver(emptyList()))
        // Until it is noticed it picks what was there, and never another one.
        assertEquals(listOf("d", "c"), stroke.upTo("c").keys())
    }

    @Test
    fun `the words say how much is taken`() {
        assertEquals("Done", doneWords(0))
        assertEquals("Done (1,204)", doneWords(1204))
        assertEquals("Take all 214", allWords(0, 214))
        assertEquals("6 of 214 selected", allWords(6, 214))
        assertEquals("All 1,204 selected", allWords(1204, 1204))
    }
}
