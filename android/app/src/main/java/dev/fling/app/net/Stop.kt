package dev.fling.app.net

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * One throw is stopped or it is finished, and never both: whichever comes
 * first. Asked from any thread.
 */
class Stop {
    private enum class At { Going, Stopped, Finished }

    private val at = AtomicReference(At.Going)
    @Volatile private var shut: (() -> Unit)? = null

    /** The person said stop, or the computer has given up on it. */
    val asked: Boolean get() = at.get() == At.Stopped

    /** False when it is too late: all of it is the computer's by now. */
    fun ask(): Boolean {
        if (!at.compareAndSet(At.Going, At.Stopped)) return false
        shut?.invoke()
        return true
    }

    /** Right before the last word of a throw. False when it must not be said any more. */
    fun finish(): Boolean = at.compareAndSet(At.Going, At.Finished)

    /** [work] may wait for a long time for something that [shut] puts an end to. */
    fun <T> during(shut: () -> Unit, work: () -> T): T {
        this.shut = shut
        // It may have been asked a moment before there was something to shut.
        if (asked) shut()
        return try { work() } finally { this.shut = null }
    }
}

/** Stops [all] that go one after another, and says which of them it was not too late for. */
fun stopEach(all: List<Pair<String, Stop>>): List<String> =
    // The last one first: as soon as the one on its way stops, it is the next one's turn.
    all.asReversed().filter { (_, stop) -> stop.ask() }.map { it.first }.asReversed()

/**
 * Asks another app for something. It may take its time, or never answer, and a
 * stop does not wait for it. What it brings too late is let go of with [late],
 * and [cancel] tells it that nobody waits any more.
 */
fun <T : Any> asking(stop: Stop, late: (T) -> Unit, cancel: () -> Unit = {}, work: () -> T?): T? {
    val answer = CompletableFuture<T?>()
    others.execute {
        val got = try { work() } catch (e: Throwable) {
            answer.completeExceptionally(e)
            return@execute
        }
        if (!answer.complete(got) && got != null) late(got)
    }
    val end = {
        answer.completeExceptionally(IOException("stopped"))
        cancel()
    }
    return stop.during(end) {
        try { answer.get() } catch (e: ExecutionException) { throw e.cause ?: e }
    }
}

/** They go away when nothing is asked for a while. */
private val others = Executors.newCachedThreadPool { Thread(it, "asking").apply { isDaemon = true } }

/**
 * Copies [input], whose size nobody can be sure of, into [file], which then
 * says how large it is. It is gone again once it has been read.
 */
fun measured(input: InputStream, file: File, stop: Stop): Opened = try {
    stop.during({ runCatching { input.close() } }) {
        input.use { from ->
            file.outputStream().use { into ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = from.read(buffer)
                    if (stop.asked) throw IOException("stopped")
                    if (read < 0) break
                    into.write(buffer, 0, read)
                }
            }
        }
    }
    Opened(file.length(), file.inputStream()) { file.delete() }
} catch (e: Exception) {
    file.delete()
    throw e
}
