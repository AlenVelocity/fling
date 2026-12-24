package dev.fling.app.page

import dev.fling.app.GrabTarget
import dev.fling.app.net.PcDisplay
import dev.fling.app.ui.page.Fit
import dev.fling.app.ui.page.Page
import dev.fling.app.ui.page.foundWords
import dev.fling.app.ui.page.frameAt
import dev.fling.app.ui.page.hasFoot
import dev.fling.app.ui.page.shapeOf
import dev.fling.app.ui.page.shorten
import dev.fling.app.ui.page.sizeFor
import dev.fling.app.ui.page.step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTest {
    private fun cut(text: String, room: Int) = shorten(text) { it.length <= room }

    @Test
    fun `a name that fits is left alone`() {
        assertEquals("ALEN-PC", cut("ALEN-PC", 7))
        assertEquals("", cut("", 0))
    }

    @Test
    fun `a long name loses its middle and keeps its end`() {
        assertEquals("DESKT…2M9A", cut("DESKTOP-7QK2M9A", 10))
        assertTrue(cut("Alen's extremely long computer name", 20).endsWith("ter name"))
        assertTrue(cut("Boarding pass for the night train.pdf", 18).endsWith(".pdf"))
        assertEquals("…", cut("DESKTOP", 1))
    }

    @Test
    fun `it is as long as there is room for`() {
        val name = "DESKTOP-7QK2M9A-UPSTAIRS"
        for (room in 3 until name.length) assertTrue("$room", cut(name, room).length in room - 2..room)
    }

    @Test
    fun `nothing is cut in half`() {
        val name = "🐈🐈🐈🐈🐈🐈🐈🐈"
        for (room in 1..16) assertFalse(cut(name, room).any { it.isSurrogate() } && cut(name, room).let { s -> s.codePoints().anyMatch { it in 0xD800..0xDFFF } })
    }

    @Test
    fun `one page is opened on top of another and gone back to`() {
        val one = step(listOf(Page.Computers), Page.Meet)
        assertEquals(listOf(Page.Computers, Page.Meet), one)
        assertEquals(listOf(Page.Computers, Page.Meet, Page.Address), step(one, Page.Address))
        assertEquals(listOf(Page.Computers), step(one, Page.Computers))
        assertEquals(one, step(one, Page.Meet))
    }

    @Test
    fun `nobody goes back to a code that was typed`() {
        val path = listOf(Page.Computers, Page.Meet, Page.Pair)
        assertEquals(listOf(Page.Computers, Page.Aim), step(path, Page.Aim))
        assertEquals(listOf(Page.Aim), step(listOf(Page.Meet, Page.Address, Page.Pair), Page.Aim))
        assertEquals(listOf(Page.Computers, Page.Meet), step(path, Page.Meet))
        assertEquals(listOf(Page.Computers, Page.Address), step(listOf(Page.Computers, Page.Pair), Page.Address))
    }

    @Test
    fun `everything has room on every phone`() {
        for ((w, h) in listOf(360 to 780, 390 to 844, 320 to 680, 700 to 800, 411 to 914)) for (letters in listOf(1f, 1.3f)) {
            val fit = Fit(w.toFloat(), h - (if (letters > 1.15f) 139f else 119f), letters)
            assertTrue(fit.wide <= 470 && fit.wide + 2 * fit.side <= w)
            assertTrue("$w $letters ${fit.key}", fit.key >= 48)
            assertTrue("$w $letters ${fit.monitor}", fit.monitor in 150f..fit.wide)
        }
    }

    @Test
    fun `monitors stand as they do on the desk`() {
        val wide = PcDisplay(1, 0, 0, 2560, 1440, 1.0, true)
        val tall = PcDisplay(2, 2560, -300, 1440, 2560, 1.0, false)
        val over = PcDisplay(3, 0, -1440, 2560, 1440, 1.0, false)
        assertEquals(1.6f, shapeOf(emptyList()), .001f)
        assertEquals(4000f / 2560, shapeOf(listOf(wide, tall)), .001f)
        assertTrue(hasFoot(listOf(wide, tall), 0))
        assertTrue(hasFoot(listOf(wide, tall), 1))
        // One that hangs over another has nothing to stand on.
        assertFalse(hasFoot(listOf(over, wide), 0))
        assertTrue(hasFoot(listOf(over, wide), 1))
    }

    @Test
    fun `a landing is played, rests on its last picture and begins anew`() {
        assertEquals(0, frameAt(0))
        assertEquals(13, frameAt(1000))
        assertEquals(23, frameAt(1800))
        assertEquals(23, frameAt(3000))
        assertEquals(0, frameAt(40 * 1000L / 13 + 1))
    }

    @Test
    fun `what the computer found is said in its own words`() {
        assertEquals("Notes" to "Window", foundWords(GrabTarget("window", "Notes")))
        assertEquals("A link" to "", foundWords(GrabTarget("link", " ")))
        assertEquals("The whole screen" to "", foundWords(GrabTarget("screen", "")))
        assertEquals("Something" to "", foundWords(GrabTarget("hologram", "")))
    }

    @Test
    fun `the longest name of a landing fits in its fifth of the page`() {
        for ((width, letters) in listOf(320f to 1f, 320f to 1.3f, 360f to 1f, 390f to 1.3f, 700f to 1f)) {
            val fit = Fit(width, 660f, letters)
            assertTrue("$width $letters", fit.choice * letters * 3.45f <= fit.wide / 5)
            // And is still read without effort.
            assertTrue("$width $letters", fit.choice * letters >= 12f)
        }
    }

    @Test
    fun `a name is as large as it fits, and not smaller than it can be read`() {
        assertEquals(34f, sizeFor(wide = 200, room = 200, most = 34f, least = 12f), 0f)
        for (room in 90..199) {
            val size = sizeFor(wide = 200, room = room, most = 34f, least = 12f)
            // It fits, and nothing much is given away.
            assertTrue("$room", 200 * size / 34 <= room && size > 34f * room / 200 - 1)
        }
        assertEquals(12f, sizeFor(wide = 2000, room = 200, most = 34f, least = 12f), 0f)
    }
}
