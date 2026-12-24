package dev.fling.app.net

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

// How the bytes of a throw go out, in the order PROTOCOL.md wants them. It
// knows neither Android nor the socket, so every way it can go wrong is tried
// out in the tests.

/** The way to the computer. */
interface Wire {
    /** False once the connection is gone. */
    val open: Boolean

    /** Bytes handed over that have not left the phone yet. */
    val waiting: Long

    /** Both return false when the connection is gone. */
    fun say(message: String): Boolean
    fun send(bytes: ByteArray, count: Int): Boolean
}

/** Something that can be read once, and whose exact size is known by then. */
class Opened(val size: Long, val input: InputStream, private val after: () -> Unit = {}) : Closeable {
    override fun close() {
        shut()
        after()
    }

    /** Whoever is reading it gets no more. */
    fun shut() {
        runCatching { input.close() }
    }
}

/** One file of a folder. [size] is what it was thought to be, [open] tells for sure. */
class FolderFile(val path: String, val size: Long, val open: () -> Opened)

/** How far a throw is. [of] and [total] shrink when something has to be left out. */
data class Progress(
    val gone: Long,
    val total: Long,
    val files: Int = 0,
    val of: Int = 1,
    /** Files that were gone or could not be read. */
    val left: Int = 0,
)

sealed interface Ended {
    /** Everything is on its way. What the computer makes of it comes as `throw_result`. */
    data object Sent : Ended
    data object Stopped : Ended

    /** The connection is gone. */
    data object Lost : Ended

    /** Something on the phone could not be read. [name] is which file, if it was one. */
    data class Unreadable(val name: String? = null) : Ended

    /** Somebody was still writing [name]. What was sent of it is not what it is now. */
    data class Changed(val name: String) : Ended
}

class Sender(
    private val wire: Wire,
    private val stop: Stop,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val rest: () -> Unit = { Thread.sleep(8) },
    private val report: (Progress) -> Unit,
) {
    private class Halt(val how: Ended) : Exception()

    private val buffer = ByteArray(Protocol.CHUNK_SIZE)
    private var given = 0L
    private var state = Progress(0, 0)
    private var lastReport = Long.MIN_VALUE / 2

    /** One picture or file. [header] makes its first message once the size is certain. */
    fun file(id: String, name: String, open: () -> Opened, header: (size: Long) -> String): Ended = ending(id) {
        // Before the header there is nothing to take back.
        val file = try { open() } catch (e: Exception) { throw broken(name) }
        val hash = reading(file) {
            state = Progress(0, file.size)
            say(header(file.size))
            begun = true
            pour(file, name, 0)
        }
        state = state.copy(files = 1)
        tell(always = true)
        finish(Protocol.throwEnd(id, hash))
    }

    /**
     * A folder. A file that cannot be opened, or whose beginning cannot be
     * read, is left out before the computer has heard of it. One that breaks
     * off later cannot be, and ends the whole throw.
     */
    fun folder(id: String, files: List<FolderFile>, left: Int, header: (count: Int, size: Long) -> String): Ended = ending(id) {
        if (files.isEmpty()) throw Halt(Ended.Unreadable())
        state = Progress(0, files.sumOf { it.size.coerceAtLeast(0) }, 0, files.size, left)
        say(header(files.size, state.total))
        begun = true
        for (next in files) {
            if (stop.asked) throw Halt(Ended.Stopped)
            val expected = next.size.coerceAtLeast(0)
            val file = try { next.open() } catch (e: Exception) { null }
            val sent = file != null && reading(file) {
                val ready = try { file.input.fill(minOf(file.size, buffer.size.toLong()).toInt()) } catch (e: Exception) { -1 }
                if (ready >= 0) {
                    state = state.copy(total = state.total - expected + file.size)
                    say(Protocol.folderFile(id, next.path, file.size))
                    say(Protocol.folderFileEnd(id, pour(file, next.path.substringAfterLast('/'), ready)))
                }
                ready >= 0
            }
            // One that was shut because of a stop is not one that is gone.
            if (!sent && stop.asked) throw Halt(Ended.Stopped)
            state = if (sent) state.copy(files = state.files + 1) else state.copy(total = state.total - expected, left = state.left + 1)
            tell()
        }
        if (state.files == 0) throw Halt(Ended.Unreadable())
        tell(always = true)
        finish(Protocol.folderEnd(id, state.files))
    }

    /** The computer has been told of this throw, so it has to hear when it is off. */
    private var begun = false

    private fun ending(id: String, work: () -> Unit): Ended = try {
        begun = false
        if (stop.asked) throw Halt(Ended.Stopped)
        if (!wire.open) throw Halt(Ended.Lost)
        work()
        Ended.Sent
    } catch (halt: Halt) {
        if (begun && halt.how != Ended.Lost) wire.say(Protocol.throwCancel(id))
        halt.how
    }

    /** The last word. With it the throw is the computer's, and can no longer be stopped. */
    private fun finish(message: String) {
        if (!stop.finish()) throw Halt(Ended.Stopped)
        say(message)
    }

    private fun <T> reading(file: Opened, work: () -> T): T = file.use { stop.during(it::shut, work) }

    private fun broken(name: String) = Halt(if (stop.asked) Ended.Stopped else Ended.Unreadable(name))

    /** Sends the bytes of [file], of which [ready] are in the buffer already, and returns their hash. */
    private fun pour(file: Opened, name: String, ready: Int): String {
        val hash = MessageDigest.getInstance("SHA-256")
        var sent = 0L
        var count = ready
        while (sent < file.size) {
            if (count == 0) {
                val want = minOf(buffer.size.toLong(), file.size - sent).toInt()
                count = try { file.input.fill(want) } catch (e: Exception) { throw broken(name) }
            }
            hash.update(buffer, 0, count)
            if (stop.asked) throw Halt(Ended.Stopped)
            if (!wire.send(buffer, count)) throw Halt(Ended.Lost)
            sent += count
            given += count
            count = 0
            // OkHttp keeps unsent frames in memory and closes the socket if
            // that passes 16 MiB. Wait for it to drain, but not for a
            // connection that is gone: it never does.
            while (wire.waiting > MOST_WAITING) {
                if (stop.asked) throw Halt(Ended.Stopped)
                if (!wire.open) throw Halt(Ended.Lost)
                tell()
                rest()
            }
            tell()
        }
        // One more, and it is not the file any more whose size the computer was told.
        val more = try { file.input.read() } catch (e: Exception) { throw broken(name) }
        if (more >= 0) throw Halt(Ended.Changed(name))
        return hash.digest().toHex()
    }

    /** Reads exactly [want] bytes into the buffer. A file that is shorter than it said is broken. */
    private fun InputStream.fill(want: Int): Int {
        var got = 0
        while (got < want) {
            val read = read(buffer, got, want - got)
            if (read < 0) throw IOException("the file ended early")
            got += read
        }
        return got
    }

    private fun say(message: String) {
        if (!wire.say(message)) throw Halt(Ended.Lost)
    }

    /** Ten times a second is as often as anyone can see. */
    private fun tell(always: Boolean = false) {
        val time = now()
        if (!always && time - lastReport < 100) return
        lastReport = time
        state = state.copy(gone = maxOf(state.gone, (given - wire.waiting).coerceIn(0, given)))
        report(state)
    }

    private companion object {
        const val MOST_WAITING = 2L * 1024 * 1024
    }
}
