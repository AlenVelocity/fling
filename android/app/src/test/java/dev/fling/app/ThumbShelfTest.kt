package dev.fling.app

import dev.fling.app.net.ThumbShelf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Small pictures are kept for what is still of use, and for nothing else. */
class ThumbShelfTest {
    private val waiting = ArrayDeque<Runnable>()
    private val shelf = ThumbShelf<String> { waiting += it }
    private fun work() {
        while (waiting.isNotEmpty()) waiting.removeFirst().run()
    }

    @Test
    fun `only what is still wanted stays`() {
        for (key in listOf("a", "b", "c")) shelf.prepare(key) { "picture of $key" }
        work()
        shelf.keep(setOf("b"))
        assertEquals("picture of b", shelf.of("b"))
        assertNull(shelf.of("a"))
        assertEquals(1, shelf.size)
    }

    @Test
    fun `what is let go before its turn is never made`() {
        var made = false
        shelf.prepare("a") { "x".also { made = true } }
        shelf.keep(emptySet())
        work()
        assertFalse(made)
        assertEquals(0, shelf.size)
    }

    @Test
    fun `what is let go while it is made is not kept after all`() {
        shelf.prepare("a") { "x".also { shelf.keep(emptySet()) } }
        work()
        assertEquals(0, shelf.size)
    }

    @Test
    fun `one that cannot be made is not tried again`() {
        var tries = 0
        repeat(2) {
            shelf.prepare("a") { null.also { tries++ } }
            work()
        }
        assertEquals(1, tries)
        assertNull(shelf.of("a"))
    }
}
