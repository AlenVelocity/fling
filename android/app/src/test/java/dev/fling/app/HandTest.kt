package dev.fling.app

import dev.fling.app.library.FolderSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What was caught is not lost by anything but putting it down, saving it, or flinging it on. */
class HandTest {
    private val gone = ArrayList<String>()
    private var changes = 0
    private val hand = Hand(changed = { changes++ }, gone = { gone += it.item.words!! })
    private val key = generateSequence(1L) { it + 1 }.iterator()
    private fun text(says: String, fromPc: Boolean = true) = Held.Text(key.next(), says, fromPc)
    private val held get() = hand.held.map { it.words }
    private val caught get() = hand.caught.map { it.item.words }

    @Test
    fun `a new catch comes to the front, and the one before it stays`() {
        hand.catch(listOf(text("a")), "Desk", 1)
        val first = hand.lot
        hand.catch(listOf(text("b1"), text("b2")), "Mac", 2)
        assertTrue(hand.lot != first)
        assertEquals(listOf("b1", "b2"), held)
        assertEquals(listOf("b1", "b2", "a"), caught)
        assertEquals("Desk", hand.of(hand.caught[2].item)!!.from)
        assertEquals("Mac", hand.of(hand.held[0])!!.from)
        assertEquals(emptyList<String>(), gone)

        hand.putDown(hand.held.toList())
        assertEquals(listOf("a"), caught)
        assertEquals(listOf("b1", "b2"), gone)
    }

    @Test
    fun `a share takes the place of a catch, and does not mix with it`() {
        hand.catch(listOf(text("a")), "Desk", 1)
        hand.add(listOf(text("mine", fromPc = false)))
        assertEquals(listOf("mine"), held)
        assertEquals(listOf("a"), caught)
        // Putting that down has nothing to do with what was caught.
        hand.putDown(hand.held.toList())
        assertEquals(listOf("a"), caught)
        assertEquals(emptyList<String>(), gone)
    }

    @Test
    fun `what was to be flung is back once the catch is dealt with`() {
        hand.add(listOf(text("one", false), text("two", false)))
        hand.catch(listOf(text("a")), "Desk", 1)
        assertEquals(listOf("a"), held)
        val lot = hand.lot
        hand.putDown(hand.held.toList())
        assertEquals(listOf("one", "two"), held)
        assertTrue(hand.lot != lot)
        // Something shared meanwhile goes together with it.
        hand.catch(listOf(text("b")), "Desk", 2)
        hand.add(listOf(text("three", false)))
        assertEquals(listOf("three", "one", "two"), held)
    }

    @Test
    fun `an older one can be put down while something else is in the hand`() {
        hand.catch(listOf(text("a")), "Desk", 1)
        hand.catch(listOf(text("b")), "Desk", 2)
        hand.putDown(listOf(hand.caught[1].item))
        assertEquals(listOf("b"), held)
        assertEquals(listOf("b"), caught)
        assertEquals(listOf("a"), gone)
    }

    @Test
    fun `going back does not put it down`() {
        hand.catch(listOf(text("a")), "Desk", 1)
        hand.leave()
        assertEquals(emptyList<String>(), held)
        assertEquals(listOf("a"), caught)
        assertEquals(emptyList<String>(), gone)
    }

    @Test
    fun `flung on it is kept until it has landed`() {
        hand.catch(listOf(text("a")), "Desk", 1)
        val a = hand.held[0]
        assertEquals(listOf(a), hand.fling(listOf(a)))
        assertEquals(emptyList<String>(), caught)
        assertEquals("if the app ends now", listOf("a"), hand.kept.map { it.item.words })
        val again = text("a")
        hand.returned(a, again)
        assertEquals(listOf("a"), held)
        assertEquals("Desk", hand.of(again)!!.from)
        hand.fling(listOf(again))
        hand.landed(again)
        assertEquals(emptyList<Caught>(), hand.kept)
        assertEquals(listOf("a"), gone)
    }

    @Test
    fun `flung on from the pocket, it comes back to where it was`() {
        hand.restore(listOf(Caught(text("new"), "Desk", 9), Caught(text("mid"), "Desk", 5), Caught(text("old"), "Desk", 1)))
        val mid = hand.caught[1].item
        assertEquals("it was not in the hand", emptyList<Held>(), hand.fling(listOf(mid)))
        assertEquals(listOf("new", "old"), caught)
        hand.returned(mid, null)
        assertEquals(listOf("new", "mid", "old"), caught)
        assertEquals(emptyList<String>(), held)
    }

    @Test
    fun `what comes back waits until what came since is gone`() {
        val mine = listOf(text("mine", false), text("too", false))
        hand.add(mine)
        hand.fling(mine)
        hand.catch(listOf(text("a")), "Desk", 1)
        for (one in mine.asReversed()) hand.returned(one, text(one.words!!, false))
        assertEquals(listOf("a"), held)
        hand.putDown(hand.held.toList())
        assertEquals(listOf("mine", "too"), held)

        // More that is shared joins what is there, and not what waits.
        val before = hand.held.toList()
        hand.fling(before)
        hand.add(listOf(text("a", false)))
        for (one in before.asReversed()) hand.returned(one, text(one.words!!, false))
        hand.add(listOf(text("b", false)))
        assertEquals(listOf("b", "a"), held)
        hand.fling(hand.held.toList())
        assertEquals(listOf("mine", "too"), held)

        // The same with something that was shared in the meantime.
        val again = hand.held.toList()
        hand.fling(again)
        hand.add(listOf(text("newer", false)))
        for (one in again.asReversed()) hand.returned(one, text(one.words!!, false))
        assertEquals("a flick throws what was in the hand", listOf("newer"), held)
        val lot = hand.lot
        hand.fling(hand.held.toList())
        assertEquals(listOf("mine", "too"), held)
        assertEquals(lot + 1, hand.lot)
    }

    @Test
    fun `a catch that was flung on and comes back does not push away what came since`() {
        hand.catch(listOf(text("a")), "Desk", 1)
        val a = hand.held[0]
        hand.fling(listOf(a))
        hand.add(listOf(text("newer", false)))
        hand.returned(a, text("a"))
        assertEquals(listOf("newer"), held)
        assertEquals("it stands one leaf further", listOf("a"), caught)
    }

    @Test
    fun `a folder that has been counted since is still the one that was thrown`() {
        val folder = Held.Folder(Held.newKey(), "Trip", -1, -1, FolderSource.Chosen("content://trip"))
        hand.add(listOf(folder))
        hand.change(0, folder.copy(count = 12, size = 900))
        assertEquals("it was in the hand", 1, hand.fling(listOf(folder)).size)
        assertEquals(0, hand.held.size)
        hand.add(listOf(folder))
        hand.change(0, folder.copy(count = 12, size = 900))
        hand.putDown(listOf(folder))
        assertEquals(0, hand.held.size)
    }

    @Test
    fun `several that come back are one lot again`() {
        val all = listOf(text("1", false), text("2", false))
        hand.add(all)
        hand.fling(all)
        val lot = hand.lot
        for (one in all.asReversed()) hand.returned(one, text(one.words!!, false))
        assertEquals(listOf("1", "2"), held)
        assertEquals(lot + 1, hand.lot)
    }

    @Test
    fun `what another app was given is known, also after the app was ended`() {
        hand.catch(listOf(text("a")), "Desk", 1)
        val before = changes
        hand.lend(hand.held.toList())
        assertTrue(hand.kept.single().lent)
        assertTrue(changes > before)
        assertNull(hand.of(text("a")))
    }

    @Test
    fun `it says how much was written to this phone`() {
        assertEquals("Saved to Downloads/Fling", keptWords(3, 3, "Saved to Downloads/Fling"))
        assertEquals("Saved 2 of 3", keptWords(3, 2, "Saved to Downloads/Fling"))
        assertEquals("Could not save it.", keptWords(1, 0, null))
    }
}
