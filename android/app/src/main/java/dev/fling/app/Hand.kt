package dev.fling.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue

/** Something that came [from] a computer [at] some time, and that nobody has saved or put down yet. */
class Caught(
    val item: Held,
    /** The computer's name. */
    val from: String,
    val at: Long,
    /** Another app was given it, and may still want to read it. */
    val lent: Boolean = false,
)

/**
 * What is held, and what was caught before that. Nothing that was caught goes
 * by itself: it is there until it is saved, put down or flung on. When
 * something new comes, the older one only makes room for it.
 *
 * [changed] is told whenever there is something else to look after, and [gone]
 * when something is not wanted any more. Only used on the main thread.
 */
class Hand(private val changed: () -> Unit = {}, private val gone: (Caught) -> Unit = {}) {
    /** These go together. Either all of them were caught, or none was. */
    val held = mutableStateListOf<Held>()

    /** Counts what comes into the hand, so that one lot can be told from the next. */
    var lot by mutableLongStateOf(0L)
        private set

    /** Everything that was caught and is still here, in the hand or not, the latest first. */
    val caught = mutableStateListOf<Caught>()

    /** Flung on, and not there yet. */
    private val away = HashMap<Long, Caught>()

    /** What was ready to be flung when something was caught. It is back in the hand once that is dealt with. */
    private val aside = ArrayList<Held>()

    /** The [lot] that is in the hand because it did not get there. The rest of the same throw may still join it. */
    private var cameBack = -1L

    /** All that has to outlive the app. */
    val kept: List<Caught> get() = (caught + away.values).sortedByDescending { it.at }

    fun of(item: Held): Caught? = caught.firstOrNull { it.item.key == item.key }

    /** From the last time the app was running. */
    fun restore(before: List<Caught>) {
        caught.addAll(before)
    }

    fun catch(items: List<Held>, from: String, at: Long) {
        if (items.isEmpty()) return
        makeRoom()
        caught.addAll(0, items.map { Caught(it, from, at) })
        put(items)
        changed()
    }

    /** Something to be flung was picked, or shared into Fling. */
    fun add(items: List<Held>) {
        if (items.isEmpty()) return
        if (held.any { it.fromPc }) {
            held.clear()
            back()
        }
        put(items)
    }

    /** Leaves the hand for a computer. Returns those that were in the hand and not only in the pocket. */
    fun fling(items: List<Held>): List<Held> {
        // By its key: a folder may have been counted since.
        val were = items.filter { one -> held.removeAll { it.key == one.key } }
        val on = items.mapNotNull(::of)
        caught.removeAll(on)
        for (one in on) away[one.item.key] = one
        if (were.isNotEmpty()) back()
        return were
    }

    /**
     * It did not get there. As [again] it is in the hand once more, or without
     * that where it was before. With something newer in the hand it waits until
     * that is gone: a flick may be on its way already, and was not meant for it.
     */
    fun returned(item: Held, again: Held?) {
        away.remove(item.key)?.let { was ->
            val now = Caught(again ?: item, was.from, was.at, was.lent)
            caught.add(caught.indexOfFirst { it.at <= now.at }.takeIf { it >= 0 } ?: caught.size, now)
        }
        if (again == null) return
        if (held.isEmpty() || lot == cameBack && held.any { it.fromPc } == again.fromPc) {
            put(listOf(again))
            cameBack = lot
        } else if (!again.fromPc) aside.add(0, again)
    }

    /** It got there, so nobody has to look after it here. */
    fun landed(item: Held) {
        gone(away.remove(item.key) ?: return)
        changed()
    }

    /** These are not wanted any more, or are saved. */
    fun putDown(items: List<Held>) {
        held.removeAll { one -> items.any { it.key == one.key } }
        val on = items.mapNotNull(::of)
        caught.removeAll(on)
        on.forEach(gone)
        if (on.isNotEmpty()) changed()
        back()
    }

    /** Lets go of what was caught without losing it: it stays in the pocket. */
    fun leave() {
        held.clear()
        back()
    }

    fun lend(items: List<Held>) {
        for (item in items) {
            val at = caught.indexOfFirst { it.item.key == item.key }
            if (at >= 0) caught[at] = caught[at].run { Caught(this.item, from, this.at, lent = true) }
        }
        changed()
    }

    fun change(at: Int, now: Held?) {
        if (now == null) held.removeAt(at) else held[at] = now
    }

    private fun put(items: List<Held>) {
        if (held.isEmpty()) lot++
        held.addAll(0, items)
    }

    private fun makeRoom() {
        aside.addAll(0, held.filterNot { it.fromPc })
        held.clear()
    }

    /** What had to make room comes back, once the hand is empty. */
    private fun back() {
        if (aside.isEmpty() || held.isNotEmpty()) return
        lot++
        held.addAll(aside)
        aside.clear()
    }
}
