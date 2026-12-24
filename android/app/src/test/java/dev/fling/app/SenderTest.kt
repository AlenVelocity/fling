package dev.fling.app

import dev.fling.app.net.Ended
import dev.fling.app.net.FolderFile
import dev.fling.app.net.Opened
import dev.fling.app.net.Progress
import dev.fling.app.net.Protocol
import dev.fling.app.net.Sender
import dev.fling.app.net.Stop
import dev.fling.app.net.Wire
import dev.fling.app.net.asking
import dev.fling.app.net.measured
import dev.fling.app.net.stopEach
import dev.fling.app.net.toHex
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.random.Random

/** The bytes of a throw, as a computer that is strict about PROTOCOL.md receives them. */
class SenderTest {
    /** The other end. It keeps nothing of a folder unless all of it is right. */
    private class Desk : Wire {
        override var open = true
        override var waiting = 0L
        val said = ArrayList<String>()
        val kept = LinkedHashMap<String, ByteArray>()
        var most = 0
        var onBytes: (soFar: Int) -> Unit = {}
        private val arriving = LinkedHashMap<String, ByteArray>()
        private var path: String? = null
        private var size = 0L
        private val blob = ByteArrayOutputStream()
        private var bytes = 0
        private var folder = false

        override fun say(message: String): Boolean {
            if (!open) return false
            val msg = JSONObject(message)
            said += msg.getString("type")
            when (msg.getString("type")) {
                "throw" -> {
                    val item = msg.getJSONObject("item")
                    folder = item.getString("kind") == "folder"
                    size = item.getLong("size")
                    if (!folder) path = item.getString("name")
                }
                "folder_file" -> {
                    check(folder && path == null) { "a second blob" }
                    path = msg.getString("path")
                    size = msg.getLong("size")
                }
                "folder_file_end" -> close(msg.getString("sha256"))
                "throw_end" -> {
                    if (folder) assertEquals(arriving.size, msg.getInt("files")) else close(msg.getString("sha256"))
                    kept += arriving
                }
                "throw_cancel" -> {
                    arriving.clear()
                    blob.reset()
                    path = null
                }
            }
            return true
        }

        private fun close(sha256: String) {
            val got = blob.toByteArray()
            assertEquals(size, got.size.toLong())
            assertEquals(MessageDigest.getInstance("SHA-256").digest(got).toHex(), sha256)
            check(arriving.put(path!!, got) == null) { "twice $path" }
            blob.reset()
            path = null
        }

        override fun send(bytes: ByteArray, count: Int): Boolean {
            if (!open) return false
            check(path != null) { "bytes that belong to nothing" }
            most = maxOf(most, count)
            blob.write(bytes, 0, count)
            this.bytes += count
            onBytes(this.bytes)
            return true
        }
    }

    @get:Rule val temp = TemporaryFolder()
    private val desk = Desk()
    private val stop = Stop()
    private val reports = ArrayList<Progress>()
    private var clock = 0L
    private var rested: () -> Unit = {}
    private var closed = 0
    private val sender = Sender(desk, stop, now = { clock += 200; clock }, rest = { rested() }) { reports += it }

    private fun bytes(size: Int) = Random(size).nextBytes(size)
    private fun opened(bytes: ByteArray, size: Long = bytes.size.toLong()) = Opened(size, bytes.inputStream()) { closed++ }
    private fun file(path: String, bytes: ByteArray, said: Long = bytes.size.toLong()) = FolderFile(path, said) { opened(bytes) }
    private fun gone(path: String, said: Long) = FolderFile(path, said) { throw IOException("gone") }
    private fun throwFolder(vararg files: FolderFile, left: Int = 0) = sender.folder("t8", files.toList(), left) { count, size ->
        Protocol.throwFolder("t8", null, .5f, "Lisbon", count, size, emptyList())
    }
    private fun throwFile(open: () -> Opened) = sender.file("t7", "a.jpg", open) { size ->
        Protocol.throwBlob("t7", null, .5f, true, "a.jpg", "image/jpeg", size)
    }

    @Test
    fun `a folder arrives as it was`() {
        val big = bytes(Protocol.CHUNK_SIZE * 3 + 17)
        val exact = bytes(Protocol.CHUNK_SIZE)
        assertEquals(Ended.Sent, throwFolder(file("a.jpg", big), file("empty.txt", ByteArray(0)), file("Day 2/b.jpg", exact), file("Day 2/c", bytes(1))))
        assertEquals(listOf("a.jpg", "empty.txt", "Day 2/b.jpg", "Day 2/c"), desk.kept.keys.toList())
        assertArrayEquals(big, desk.kept["a.jpg"])
        assertArrayEquals(exact, desk.kept["Day 2/b.jpg"])
        assertEquals(Protocol.CHUNK_SIZE, desk.most)
        assertEquals(4, closed)
        val total = big.size + exact.size + 1L
        assertEquals(Progress(total, total, 4, 4), reports.last())
    }

    @Test
    fun `files that are gone are left out and counted`() {
        val broken = FolderFile("broken.jpg", 500) {
            Opened(500, object : InputStream() { override fun read() = throw IOException("bad sector") }) { closed++ }
        }
        // Says 500 but has 20, which shows before the computer hears of it.
        val short = FolderFile("short.jpg", 500) { opened(bytes(20), size = 500) }
        assertEquals(Ended.Sent, throwFolder(file("a", bytes(30)), gone("b", 4000), broken, short, file("c", bytes(40)), left = 1))
        assertEquals(listOf("a", "c"), desk.kept.keys.toList())
        assertEquals(listOf("throw", "folder_file", "folder_file_end", "folder_file", "folder_file_end", "throw_end"), desk.said)
        assertEquals(Progress(70, 70, 2, 5, left = 4), reports.last())
        // Every file that was opened was closed again.
        assertEquals(4, closed)
    }

    @Test
    fun `a file that has grown since it was counted is sent as it is now`() {
        val now = bytes(900)
        assertEquals(Ended.Sent, throwFolder(file("a", now, said = 100), file("b", bytes(5), said = -1)))
        assertArrayEquals(now, desk.kept["a"])
        assertEquals(905, reports.last().total)
    }

    @Test
    fun `a file that breaks off after its beginning ends the whole folder`() {
        val long = FolderFile("Day 1/film.mp4", Protocol.CHUNK_SIZE * 4L) { opened(bytes(Protocol.CHUNK_SIZE * 2), Protocol.CHUNK_SIZE * 4L) }
        assertEquals(Ended.Unreadable("film.mp4"), throwFolder(file("a", bytes(10)), long, file("b", bytes(10))))
        assertEquals("throw_cancel", desk.said.last())
        assertTrue(desk.kept.isEmpty())
        assertEquals(2, closed)
    }

    @Test
    fun `a folder with nothing to read in it is no throw`() {
        assertEquals(Ended.Unreadable(), throwFolder())
        assertTrue(desk.said.isEmpty())
        assertEquals(Ended.Unreadable(), throwFolder(gone("a", 1), gone("b", 1)))
        assertEquals(listOf("throw", "throw_cancel"), desk.said)
    }

    @Test
    fun `stop in the middle of a file leaves nothing behind`() {
        desk.onBytes = { if (it > Protocol.CHUNK_SIZE * 2) stop.ask() }
        assertEquals(Ended.Stopped, throwFolder(file("a", bytes(10)), file("b", bytes(Protocol.CHUNK_SIZE * 9)), file("c", bytes(10))))
        assertEquals("throw_cancel", desk.said.last())
        assertTrue(desk.kept.isEmpty())
        assertEquals(2, closed)
    }

    @Test
    fun `stop before its turn sends nothing at all`() {
        stop.ask()
        assertEquals(Ended.Stopped, throwFolder(file("a", bytes(10))))
        assertEquals(Ended.Stopped, throwFile { opened(bytes(10)) })
        assertTrue(desk.said.isEmpty())
    }

    @Test
    fun `a connection that drops in the middle ends it at once`() {
        desk.onBytes = { if (it > Protocol.CHUNK_SIZE) desk.open = false }
        assertEquals(Ended.Lost, throwFolder(file("a", bytes(Protocol.CHUNK_SIZE * 5)), file("b", bytes(10))))
        assertTrue(desk.kept.isEmpty())
        assertEquals(1, closed)
        assertEquals(Ended.Lost, throwFile { opened(bytes(10)) })
    }

    @Test
    fun `a connection that drops while bytes wait does not wait for ever`() {
        desk.onBytes = { desk.waiting = 3L * 1024 * 1024 }
        var rests = 0
        rested = { if (++rests == 5) desk.open = false; check(rests < 50) { "it hangs" } }
        assertEquals(Ended.Lost, throwFolder(file("a", bytes(Protocol.CHUNK_SIZE * 5))))
        assertEquals(1, closed)
    }

    @Test
    fun `stop is heard while bytes wait`() {
        desk.onBytes = { desk.waiting = 3L * 1024 * 1024 }
        var rests = 0
        rested = { if (++rests == 5) stop.ask(); check(rests < 50) { "it hangs" } }
        assertEquals(Ended.Stopped, throwFile { opened(bytes(Protocol.CHUNK_SIZE * 5)) })
        assertEquals("throw_cancel", desk.said.last())
    }

    @Test
    fun `progress counts what has left the phone and never goes back`() {
        val size = Protocol.CHUNK_SIZE
        // One piece is always still waiting.
        desk.onBytes = { desk.waiting = size.toLong() }
        throwFolder(file("a", bytes(size * 3)), gone("b", 100L), file("c", bytes(size)))
        assertEquals(3L * size, reports.last().gone)
        assertTrue(reports.zipWithNext().all { (a, b) -> a.gone <= b.gone })
        assertTrue(reports.all { it.gone <= it.total })
    }

    @Test
    fun `a single picture goes the way it always did`() {
        val picture = bytes(Protocol.CHUNK_SIZE + 5)
        assertEquals(Ended.Sent, throwFile { opened(picture) })
        assertEquals(listOf("throw", "throw_end"), desk.said)
        assertArrayEquals(picture, desk.kept["a.jpg"])
    }

    @Test
    fun `a picture that cannot be opened is not announced, one that breaks off is taken back`() {
        assertEquals(Ended.Unreadable("a.jpg"), throwFile { throw SecurityException("no longer allowed") })
        assertTrue(desk.said.isEmpty())
        assertEquals(Ended.Unreadable("a.jpg"), throwFile { opened(bytes(5), size = 10) })
        assertEquals(listOf("throw", "throw_cancel"), desk.said)
    }

    @Test
    fun `nothing is ever sent short`() {
        // Four bytes, of which somebody says that they are two.
        assertEquals(Ended.Changed("a.jpg"), throwFile { opened(bytes(4), size = 2) })
        assertEquals(listOf("throw", "throw_cancel"), desk.said)
        assertEquals(Ended.Changed("log"), throwFolder(file("a", bytes(10)), FolderFile("Day 1/log", 2) { opened(bytes(4), size = 2) }))
        assertEquals("throw_cancel", desk.said.last())
        assertTrue(desk.kept.isEmpty())
        assertEquals(3, closed)
    }

    @Test
    fun `what does not say how large it is is measured first`() {
        val all = bytes(200_000)
        val copy = File(temp.root, "copy")
        assertEquals(Ended.Sent, throwFile { measured(all.inputStream(), copy, stop) })
        assertArrayEquals(all, desk.kept["a.jpg"])
        assertFalse(copy.exists())
    }

    @Test
    fun `it is either stopped or finished`() {
        // The last piece is on its way, and the last word has not been said.
        desk.onBytes = { if (it == 10) assertTrue(stop.ask()) }
        assertEquals(Ended.Stopped, throwFile { opened(bytes(10)) })
        assertEquals(listOf("throw", "throw_cancel"), desk.said)

        val late = Stop()
        val out = Sender(desk, late) {}
        desk.onBytes = {}
        desk.said.clear()
        assertEquals(Ended.Sent, out.file("t9", "a.jpg", { opened(bytes(10)) }) { Protocol.throwBlob("t9", null, .5f, true, "a.jpg", "image/jpeg", it) })
        assertFalse(late.ask())
        assertFalse(late.asked)
        assertEquals(listOf("throw", "throw_end"), desk.said)
    }

    @Test
    fun `of many who say stop while it is finished, everybody hears the same`() {
        repeat(300) {
            val one = Stop()
            val ready = CountDownLatch(1)
            val stopped = AtomicInteger()
            val threads = List(4) { thread { ready.await(); if (one.ask()) stopped.incrementAndGet() } }
            ready.countDown()
            val finished = one.finish()
            threads.forEach { it.join() }
            assertEquals(if (finished) 0 else 1, stopped.get())
            assertEquals(!finished, one.asked)
        }
    }

    /** An app that never gets to the end, until somebody shuts it. */
    private class Slow(private val first: Int) : InputStream() {
        val waits = CountDownLatch(1)
        private val shut = CountDownLatch(1)
        private var given = 0
        override fun read(): Int {
            if (given++ < first) return 1
            waits.countDown()
            check(shut.await(5, TimeUnit.SECONDS)) { "nobody shut it" }
            throw IOException("shut")
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int { b[off] = read().toByte(); return 1 }
        override fun close() = shut.countDown()
    }

    @Test
    fun `stop ends one that keeps us waiting, while it is copied and while it is sent`() {
        val copied = Slow(3)
        thread { copied.waits.await(); stop.ask() }
        val copy = File(temp.root, "copy")
        assertEquals(Ended.Stopped, throwFile { measured(copied, copy, stop) })
        assertTrue(desk.said.isEmpty())
        assertFalse(copy.exists())

        val sent = Slow(3)
        val again = Stop()
        thread { sent.waits.await(); again.ask() }
        val files = listOf(FolderFile("a", 10) { Opened(10, sent) }, file("b", bytes(10)))
        assertEquals(Ended.Stopped, Sender(desk, again) {}.folder("t8", files, 0) { count, size -> Protocol.throwFolder("t8", null, .5f, "Lisbon", count, size, emptyList()) })
        assertEquals(listOf("throw", "throw_cancel"), desk.said)
    }

    @Test
    fun `stop does not wait for an app that does not answer`() {
        val called = CountDownLatch(1)
        val answers = CountDownLatch(1)
        val late = CountDownLatch(1)
        thread { called.await(); stop.ask() }
        val told = CountDownLatch(1)
        assertEquals(Ended.Stopped, throwFile {
            asking(stop, { _: Opened -> late.countDown() }, { told.countDown() }) { called.countDown(); answers.await(); opened(bytes(3)) }!!
        })
        assertTrue(told.await(5, TimeUnit.SECONDS))
        // It comes in the end, and is let go of.
        answers.countDown()
        assertTrue(late.await(5, TimeUnit.SECONDS))
        assertTrue(desk.said.isEmpty())
        // What goes wrong there is told as it is.
        assertEquals("no", runCatching { asking(Stop(), {}) { throw SecurityException("no") } }.exceptionOrNull()!!.message)
    }

    @Test
    fun `when several are stopped, none gets its turn because the one before it stopped`() {
        val (first, late, last) = List(3) { Stop() }
        late.finish()
        var turn = true
        first.during({ turn = !last.asked }) {
            assertEquals(listOf("t1", "t3"), stopEach(listOf("t1" to first, "t2" to late, "t3" to last)))
        }
        assertFalse(turn)
    }

    @Test
    fun `one that is opened after the stop is shut at once`() {
        stop.ask()
        var shut = false
        stop.during({ shut = true }) { assertTrue(shut) }
    }
}
