package dev.fling.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.fling.app.net.Progress

/**
 * Everything on its way to one computer, taken together: five photos and two
 * folders thrown at once are one thing with one percentage. What is thrown
 * while it is still going joins it.
 *
 * Changing any of these redraws the screen.
 */
class Sending internal constructor(
    internal val on: Any,
    /** The computer's name. */
    val to: String,
    /** No other one ever has it. */
    val number: Int,
) {
    /** Bytes that have left the phone, and all there are. [total] is 0 until a folder has been looked through. */
    var gone: Long by mutableLongStateOf(0)
        internal set
    var total: Long by mutableLongStateOf(0)
        internal set

    /** Files that have been sent, and all there are. */
    var files: Int by mutableIntStateOf(0)
        internal set
    var of: Int by mutableIntStateOf(0)
        internal set

    /** Whether it takes long enough to be worth a word on the screen. */
    var large: Boolean by mutableStateOf(false)
        internal set

    /** "41". 100 only once the computer has said that it has everything. */
    val percent: Int get() = if (total <= 0) 0 else (gone * 100 / total).toInt().coerceIn(0, 99)

    internal class Part(var progress: Progress, val unknown: Boolean) {
        var known = !unknown
        var done = false

        /** Files in it that got there, and all there were. Only known once it is [done]. */
        var there = 0
        var all = 0
    }

    internal val parts = LinkedHashMap<String, Part>()

    /** Whether [id] did not get there. */
    internal fun cameBack(id: String): Boolean = parts[id]?.let { it.done && it.there == 0 } ?: true

    // What there will be to say in the end.
    internal var failed: String? = null
    internal var short: String? = null
    internal var stopped = false
    internal var wasLarge = false

    /** How it went with everything in it, in one sentence. */
    internal fun words(): String {
        val there = parts.values.sumOf { it.there }
        val all = parts.values.sumOf { it.all }
        return when {
            stopped || there == 0 -> failed ?: "Landed on $to"
            there < all -> "Flung $there of $all"
            else -> "Landed on $to"
        }
    }

    internal fun add() {
        gone = parts.values.sumOf { it.progress.gone }
        total = parts.values.sumOf { it.progress.total }
        files = parts.values.sumOf { it.progress.files }
        of = parts.values.sumOf { it.progress.of }
        large = total >= LARGE || parts.values.any { !it.known }
    }

    internal companion object {
        /** On a slow network this is a second or two. */
        const val LARGE = 8L * 1024 * 1024
    }
}

/** How something large ended. [words] can be shown as they are. */
data class SendEnd(val number: Int, val to: String, val how: How, val words: String) {
    enum class How {
        Arrived,

        /** Stopped here, by the person. */
        Stopped,

        /** The connection went, or one of the two sides could not go on. */
        Failed,
    }
}

/** What a throw weighs, as far as the hand knows. Negative is not known yet. */
class Load(val id: String, val bytes: Long, val files: Int)

/** What keeps a large throw going while the app is not on the screen. */
interface Keeping {
    fun keep(sending: Sending)
    fun letGo()
}

/**
 * Everything that is on its way, from the flick until the computer says what
 * became of it. Only used on the main thread.
 */
class Sends(private val keeping: Keeping) {
    private val all = mutableStateListOf<Sending>()
    private var numbers = 0

    /**
     * What is being sent now and takes long enough to be worth a word. With
     * several computers, to the one thrown at last. Something small to another
     * one does not hide it.
     */
    val large: Sending? get() = all.lastOrNull { it.large }

    /** How the last large one ended. [SendEnd.number] tells two alike apart. */
    var last: SendEnd? by mutableStateOf(null)
        private set

    /** Whether everything got there in the last throw that ended, however large it was. */
    var whole = false
        private set

    fun isSendingTo(on: Any) = all.any { it.on === on }

    /** The one with that number, unless it is over, or all there are. */
    fun find(number: Int?): List<Sending> = all.filter { number == null || it.number == number }

    /** Something was thrown. */
    fun began(on: Any, to: String, loads: List<Load>) {
        if (loads.isEmpty()) return
        val sending = all.firstOrNull { it.on === on } ?: Sending(on, to, ++numbers).also { all += it }
        for (load in loads) {
            sending.parts[load.id] = Sending.Part(Progress(0, load.bytes.coerceAtLeast(0), 0, load.files.coerceAtLeast(1)), load.bytes < 0)
        }
        sending.add()
        settle()
    }

    fun moved(on: Any, id: String, progress: Progress) {
        val sending = all.firstOrNull { it.on === on } ?: return
        val part = sending.parts[id]?.takeIf { !it.done } ?: return
        part.progress = progress
        part.known = true
        sending.add()
        settle()
    }

    /**
     * The final word on one throw. Returns what to say about it, or null when
     * there is nothing to add: everything in it arrived.
     */
    fun ended(on: Any, id: String, error: String?, stopped: Boolean = false): String? {
        val sending = all.firstOrNull { it.on === on } ?: return error
        val part = sending.parts[id]?.takeIf { !it.done } ?: return error
        part.done = true
        part.known = true
        val was = part.progress
        val short = if (error == null && was.left > 0) "Flung ${was.files} of ${was.files + was.left}" else null
        val large = sending.large || part.unknown
        part.there = if (error != null) 0 else if (was.files > 0) was.files else was.of
        part.all = maxOf(was.of, part.there + was.left)
        // What did not get there no longer counts.
        part.progress = if (error == null) was.copy(gone = was.total) else Progress(0, 0, 0, 0)
        if (error != null) sending.failed = error
        if (short != null) sending.short = short
        sending.stopped = sending.stopped || stopped
        sending.wasLarge = sending.wasLarge || large
        sending.add()
        if (sending.parts.values.all { it.done }) {
            all.remove(sending)
            whole = sending.failed == null && sending.short == null
            if (sending.wasLarge) {
                val how = when {
                    sending.stopped -> SendEnd.How.Stopped
                    sending.failed != null -> SendEnd.How.Failed
                    else -> SendEnd.How.Arrived
                }
                last = SendEnd((last?.number ?: 0) + 1, sending.to, how, sending.words())
            }
        }
        settle()
        return error ?: short
    }

    /** The throws to [on] that have not ended, in the order they were thrown. */
    fun idsOn(on: Any): List<String> = all.firstOrNull { it.on === on }?.parts?.filterValues { !it.done }?.keys?.toList().orEmpty()

    private fun settle() {
        val shown = large
        if (shown != null) keeping.keep(shown) else keeping.letGo()
    }
}
