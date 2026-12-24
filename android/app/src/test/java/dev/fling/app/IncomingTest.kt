package dev.fling.app

import dev.fling.app.net.Answer
import dev.fling.app.net.Got
import dev.fling.app.net.Incoming
import dev.fling.app.net.isWeb
import dev.fling.app.net.safeName
import dev.fling.app.net.toHex
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/** What becomes of the answer to a pull or a grab, however it comes. */
class IncomingTest {
    @get:Rule val temp = TemporaryFolder()
    private var folders = 0
    private val incoming = Incoming { File(temp.root, "${folders++}") }

    private val a = ByteArray(5000) { it.toByte() }
    private val b = ByteArray(300) { 7 }
    private fun sum(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()
    private fun file(name: String, bytes: ByteArray) = JSONObject().put("kind", "file").put("name", name).put("mime", "a/b").put("size", bytes.size)
    private fun url(address: String) = JSONObject().put("kind", "url").put("url", address)
    private fun Incoming.begin(id: String, vararg items: JSONObject) = begin(id, JSONArray(items.toList()))
    private fun Incoming.blob(id: String, index: Int, bytes: ByteArray) {
        bytes(bytes.copyOf(bytes.size / 2))
        bytes(bytes.copyOfRange(bytes.size / 2, bytes.size))
        itemEnd(id, index, sum(bytes))
    }
    private fun left() = temp.root.walk().filter { it.isFile }.map { it.name }.sorted().toList()
    private fun Answer?.files() = this!!.items!!.map { (it as Got.Blob).file }

    @Test
    fun `an answer comes whole, once`() {
        incoming.ask("p1")
        incoming.begin("p1", file("a.pdf", a), JSONObject().put("kind", "text").put("text", "hello"), file("a.pdf", b))
        incoming.blob("p1", 0, a)
        incoming.blob("p1", 2, b)
        assertTrue(incoming.end("p1"))
        val items = incoming.take()!!.items!!
        assertArrayEquals(a, (items[0] as Got.Blob).file.readBytes())
        assertEquals(Got.Words("hello"), items[1])
        assertEquals("a (2).pdf", (items[2] as Got.Blob).file.name)
        assertNull(incoming.take())
        // The same again was not asked for.
        incoming.begin("p1", file("again", b))
        assertFalse(incoming.end("p1"))
        assertEquals(listOf("a (2).pdf", "a.pdf"), left())
    }

    @Test
    fun `what is whole can still be taken after the connection has gone, and half of it cannot`() {
        incoming.ask("p1")
        incoming.begin("p1", file("a", a))
        incoming.blob("p1", 0, a)
        assertTrue(incoming.end("p1"))
        incoming.cut()
        assertArrayEquals(a, incoming.take().files().single().readBytes())

        incoming.ask("p2")
        incoming.begin("p2", file("b", b))
        incoming.bytes(b)
        incoming.cut()
        assertFalse(incoming.end("p2"))
        assertNull(incoming.take())
        assertEquals(listOf("a"), left())
    }

    @Test
    fun `files that are not wanted go elsewhere than where that is said`() {
        val later = ArrayList<() -> Unit>()
        val slow = Incoming({ later += it }) { File(temp.root, "${folders++}") }
        slow.ask("p1")
        slow.begin("p1", file("a", a))
        slow.bytes(a)
        slow.forget()
        assertEquals(1, later.size)
        // The next one has a place of its own.
        slow.ask("p2")
        slow.begin("p2", file("a", b))
        later.single()()
        slow.blob("p2", 0, b)
        assertTrue(slow.end("p2"))
        assertArrayEquals(b, slow.take().files().single().readBytes())
    }

    @Test
    fun `turned away is only what has no answer yet`() {
        assertFalse(incoming.refused())
        incoming.ask("p1")
        assertTrue(incoming.refused())
        assertFalse("once", incoming.refused())
        incoming.ask("p2")
        incoming.begin("p2", file("a", a))
        assertFalse(incoming.refused())
        incoming.blob("p2", 0, a)
        assertTrue(incoming.end("p2"))
    }

    @Test
    fun `an answer that nobody asked for leaves nothing`() {
        incoming.begin("g9", url("https://example.com"))
        assertFalse(incoming.end("g9"))
        incoming.begin("p1", file("a", a))
        incoming.blob("p1", 0, a)
        assertFalse(incoming.end("p1"))
        assertNull(incoming.take())
        assertTrue(left().isEmpty())
    }

    @Test
    fun `a late answer does not take the place of the newer one`() {
        incoming.ask("p1")
        incoming.begin("p1", file("old", a))
        incoming.bytes(a.copyOf(100))
        incoming.ask("p2")
        assertTrue(left().isEmpty())
        // The rest of the old one still comes.
        incoming.bytes(a.copyOfRange(100, a.size))
        incoming.itemEnd("p1", 0, sum(a))
        assertFalse(incoming.end("p1"))
        incoming.begin("p2", file("new", b))
        incoming.blob("p2", 0, b)
        assertTrue(incoming.end("p2"))
        assertEquals(listOf("new"), incoming.take().files().map { it.name })
        assertEquals(listOf("new"), left())
    }

    @Test
    fun `one that is whole and not wanted any more by the time it is taken is thrown away`() {
        incoming.ask("p1")
        incoming.begin("p1", file("old", b))
        incoming.blob("p1", 0, b)
        assertTrue(incoming.end("p1"))
        incoming.forget()
        assertNull(incoming.take())
        assertTrue(left().isEmpty())
    }

    /** What is left of two files after [come], which is never one of them. */
    private fun broken(come: () -> Unit) {
        incoming.ask("p1")
        incoming.begin("p1", file("a", a), file("b", b))
        come()
        assertTrue(incoming.end("p1"))
        assertNull(incoming.take()!!.items)
        assertTrue(left().isEmpty())
    }

    @Test
    fun `without the end of every file it is not a clip`() {
        broken { incoming.blob("p1", 0, a) }
        broken { }
        broken { incoming.blob("p1", 0, a); incoming.bytes(b) }
        // The ends of the wrong ones.
        broken { incoming.blob("p1", 1, a); incoming.blob("p1", 0, b) }
        broken { incoming.blob("p1", 0, a); incoming.blob("p2", 1, b) }
        // One end too many.
        broken { incoming.blob("p1", 0, a); incoming.blob("p1", 1, b); incoming.itemEnd("p1", 2, sum(b)) }
        // Damaged, too short and too long.
        broken { incoming.blob("p1", 0, a); incoming.bytes(b); incoming.itemEnd("p1", 1, sum(a)) }
        broken { incoming.bytes(b); incoming.itemEnd("p1", 0, sum(b)); incoming.blob("p1", 1, b) }
        broken { incoming.bytes(a); incoming.bytes(b); incoming.itemEnd("p1", 0, sum(a + b)); incoming.blob("p1", 1, b) }
        // And with both it is one.
        incoming.ask("p1")
        incoming.begin("p1", file("a", a), file("b", b))
        incoming.blob("p1", 0, a)
        incoming.blob("p1", 1, b)
        assertTrue(incoming.end("p1"))
        assertEquals(2, incoming.take().files().size)
    }

    @Test
    fun `leaving in the middle leaves nothing`() {
        incoming.ask("p1")
        incoming.begin("p1", file("a", a), file("b", b))
        incoming.blob("p1", 0, a)
        incoming.bytes(b)
        assertEquals(listOf("a", "b"), left())
        incoming.forget()
        assertTrue(left().isEmpty())
        // What was on its way when it was shut makes no new file.
        incoming.bytes(b)
        incoming.begin("p1", file("a", a))
        assertTrue(left().isEmpty())
    }

    @Test
    fun `only a web address is a link`() {
        incoming.ask("g1")
        incoming.begin("g1", url("https://example.com/a?b"), url("intent://x#Intent;end"), url("tel:123"), url("HTTP://EXAMPLE.COM"))
        assertTrue(incoming.end("g1"))
        assertEquals(
            listOf(Got.Link("https://example.com/a?b"), Got.Words("intent://x#Intent;end"), Got.Words("tel:123"), Got.Link("HTTP://EXAMPLE.COM")),
            incoming.take()!!.items,
        )
        assertFalse(isWeb("https:evil"))
        assertFalse(isWeb("file:///sdcard/https://x"))
        assertFalse(isWeb("https://a b"))
    }

    @Test
    fun `a name never leaves its folder`() {
        assertEquals("passwd", safeName("../../etc/passwd"))
        assertEquals("file", safeName(".."))
        assertEquals("file", safeName("a/"))
        assertEquals("a_b", safeName("C:\\x\\a:b"))
    }
}
