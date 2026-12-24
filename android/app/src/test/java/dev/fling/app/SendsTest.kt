package dev.fling.app

import dev.fling.app.net.Progress
import dev.fling.app.net.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the screen and the notification are told while something is on its way. */
class SendsTest {
    private var kept: Sending? = null
    private val sends = Sends(object : Keeping {
        override fun keep(sending: Sending) { kept = sending }
        override fun letGo() { kept = null }
    })
    private val desk = Any()
    private val mac = Any()
    private val mb = 1024L * 1024

    @Test
    fun `everything thrown at once has one percentage`() {
        sends.began(desk, "Desk PC", listOf(Load("t1", 10 * mb, 1), Load("t2", 30 * mb, 5)))
        val now = sends.large!!
        assertTrue(now.large)
        assertEquals(40 * mb, now.total)
        sends.moved(desk, "t1", Progress(10 * mb, 10 * mb, 1, 1))
        assertNull(sends.ended(desk, "t1", null))
        sends.moved(desk, "t2", Progress(10 * mb, 30 * mb, 2, 5))
        assertEquals(50, now.percent)
        assertEquals(3 to 6, now.files to now.of)
        // All of it has left, but the computer has not said so yet.
        sends.moved(desk, "t2", Progress(30 * mb, 30 * mb, 5, 5))
        assertEquals(99, now.percent)
        assertNull(sends.last)
        sends.ended(desk, "t2", null)
        assertNull(sends.large)
        assertNull(kept)
        assertEquals(SendEnd(1, "Desk PC", SendEnd.How.Arrived, "Landed on Desk PC"), sends.last)
    }

    @Test
    fun `what was left out is said`() {
        sends.began(desk, "Desk PC", listOf(Load("t1", 90 * mb, 214)))
        sends.moved(desk, "t1", Progress(80 * mb, 80 * mb, 212, 214, left = 2))
        assertEquals("Flung 212 of 214", sends.ended(desk, "t1", null))
        assertEquals("Flung 212 of 214", sends.last!!.words)
        assertEquals(SendEnd.How.Arrived, sends.last!!.how)
    }

    @Test
    fun `one sentence counts everything that was flung together`() {
        sends.began(desk, "Desk PC", listOf(Load("t1", 40 * mb, 100), Load("t2", 50 * mb, 114)))
        sends.moved(desk, "t1", Progress(39 * mb, 39 * mb, 98, 100, left = 2))
        sends.ended(desk, "t1", null)
        assertNull("the other one is still going", sends.last)
        sends.moved(desk, "t2", Progress(50 * mb, 50 * mb, 114, 114))
        sends.ended(desk, "t2", null)
        assertEquals("Flung 212 of 214", sends.last!!.words)
        assertFalse(sends.whole)
    }

    @Test
    fun `one that failed among several counts as well`() {
        sends.began(desk, "Desk PC", listOf(Load("t1", 40 * mb, 100), Load("t2", 50 * mb, 114), Load("t3", mb, 1)))
        sends.moved(desk, "t1", Progress(3 * mb, 40 * mb, 7, 100))
        sends.ended(desk, "t1", "Desk PC could not save it.")
        sends.moved(desk, "t2", Progress(50 * mb, 50 * mb, 114, 114))
        sends.ended(desk, "t2", null)
        sends.ended(desk, "t3", null)
        assertEquals("Flung 115 of 215", sends.last!!.words)
        // With nothing there it is better to know why.
        sends.began(desk, "Desk PC", listOf(Load("t4", 40 * mb, 100)))
        sends.ended(desk, "t4", "Desk PC could not save it.")
        assertEquals("Desk PC could not save it.", sends.last!!.words)
    }

    @Test
    fun `what came back is no longer on its way, and what landed still belongs to it`() {
        sends.began(desk, "Desk PC", listOf(Load("t1", 40 * mb, 100), Load("t2", 50 * mb, 1), Load("t3", 50 * mb, 1)))
        val sending = sends.large!!
        sends.ended(desk, "t1", "Desk PC could not save it.")
        sends.ended(desk, "t2", null)
        assertTrue(sending.cameBack("t1"))
        assertFalse(sending.cameBack("t2"))
        assertFalse(sending.cameBack("t3"))
    }

    @Test
    fun `landed is only said when all of it got there`() {
        sends.began(desk, "Desk PC", listOf(Load("t1", mb, 1), Load("t2", mb, 1)))
        sends.ended(desk, "t1", "Desk PC could not save it.")
        sends.ended(desk, "t2", null)
        assertFalse(sends.whole)
        sends.began(desk, "Desk PC", listOf(Load("t3", mb, 1)))
        sends.ended(desk, "t3", null)
        assertTrue(sends.whole)
    }

    @Test
    fun `something small needs no service and leaves no word`() {
        sends.began(desk, "Desk PC", listOf(Load("t1", 2 * mb, 1)))
        assertNull(sends.large)
        assertNull(kept)
        assertTrue(sends.isSendingTo(desk))
        sends.ended(desk, "t1", null)
        assertNull(sends.last)
        assertFalse(sends.isSendingTo(desk))
    }

    @Test
    fun `a folder nobody has looked into counts as large until it is known`() {
        sends.began(desk, "Desk PC", listOf(Load("t1", -1, -1)))
        assertTrue(kept != null)
        val sending = sends.large!!
        assertEquals(0, sending.percent)
        sends.moved(desk, "t1", Progress(0, 3 * mb, 0, 4))
        assertNull(kept)
        assertNull(sends.large)
        assertEquals(4, sending.of)
    }

    @Test
    fun `stop and failure are told apart, and both come only once`() {
        sends.began(desk, "Desk PC", listOf(Load("t1", 20 * mb, 1), Load("t2", 20 * mb, 1)))
        assertEquals(listOf("t1", "t2"), sends.idsOn(desk))
        sends.ended(desk, "t2", "Stopped.", stopped = true)
        sends.ended(desk, "t1", "Stopped.", stopped = true)
        assertEquals(SendEnd(1, "Desk PC", SendEnd.How.Stopped, "Stopped."), sends.last)
        // The sending thread finds out a moment later.
        sends.ended(desk, "t1", "Stopped.")
        sends.moved(desk, "t1", Progress(1, 2))
        assertEquals(1, sends.last!!.number)

        sends.began(desk, "Desk PC", listOf(Load("t3", 20 * mb, 1)))
        sends.ended(desk, "t3", "The connection to Desk PC was lost.")
        assertEquals(SendEnd.How.Failed, sends.last!!.how)
        assertEquals(2, sends.last!!.number)
    }

    @Test
    fun `two computers are kept apart`() {
        sends.began(desk, "Desk PC", listOf(Load("t1", 20 * mb, 1)))
        sends.began(mac, "MacBook", listOf(Load("t1", mb, 1)))
        // What is large stays in the pocket, and so does the service for it.
        assertEquals("Desk PC", sends.large!!.to)
        assertEquals("Desk PC", kept!!.to)
        // Stop in the notification means the one it shows, and not the one thrown last.
        val shown = kept!!.number
        assertEquals(listOf("Desk PC"), sends.find(shown).map { it.to })
        assertEquals(2, sends.find(null).size)
        sends.ended(mac, "t1", null)
        assertEquals("Desk PC", sends.large!!.to)
        assertTrue(sends.isSendingTo(desk))
        // Pressed too late, it means nothing, whatever has begun since.
        sends.ended(desk, "t1", null)
        sends.began(desk, "Desk PC", listOf(Load("t2", 20 * mb, 1)))
        assertTrue(sends.find(shown).isEmpty())
    }

    @Test
    fun `words are followed to their end like anything else`() {
        val ids = listOf("t1", "t2")
        val loads = loadsOf(listOf(Held.Text(1, "hello"), Held.Link(2, "https://example.com")), ids)
        sends.began(desk, "Desk PC", loads)
        assertEquals(ids, sends.idsOn(desk))
        assertTrue(sends.isSendingTo(desk))
        assertNull(sends.large)
        assertNull(kept)
        assertNull(sends.ended(desk, "t1", null))
        assertEquals("The connection was lost.", sends.ended(desk, "t2", "The connection was lost."))
        assertFalse(sends.isSendingTo(desk))
    }

    @Test
    fun `a text that does not fit into one message is known before`() {
        val most = Protocol.MAX_MESSAGE
        assertFalse(Protocol.isTooLong("a".repeat(most - 2048)))
        assertTrue(Protocol.isTooLong("a".repeat(most)))
        // What it is on the wire counts, and not how many letters it has.
        assertTrue(Protocol.isTooLong("\u0001".repeat(most / 5)))
        assertTrue(Protocol.isTooLong("夕".repeat(most / 2)))
        assertFalse(Protocol.isTooLong("夕".repeat(most / 4)))
        val fits = Protocol.throwText("t123456", 1234.5f to -1234.5f, .123f, "a".repeat(most - 2048))
        assertTrue(fits.toByteArray().size <= most)
    }
}
