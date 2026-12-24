package dev.fling.app

import android.net.Uri
import android.os.Handler
import android.os.Looper
import dev.fling.app.library.Picks
import dev.fling.app.net.Protocol
import dev.fling.app.share.FolderReader
import dev.fling.app.share.held
import kotlin.concurrent.thread

// What the screen can ask of the view model about sending, folders and the
// landing. The view model itself only passes news on to this.

/** Something large is on its way: what to show instead of "Fling five". Null most of the time. */
val FlingViewModel.sending: Sending? get() = sends.large

/** How the last large throw ended, until the next one does. */
val FlingViewModel.sendEnd: SendEnd? get() = sends.last

/**
 * Gives up on [what] is being sent. It comes back into the hand, and the
 * computer keeps nothing of it. What has left the phone to its last byte is
 * the computer's by now, and lands like any other.
 */
fun FlingViewModel.stopSending(what: Sending? = sending) {
    val computer = what?.on as? Computer ?: return
    val ids = computer.link.stopSending(sends.idsOn(computer))
    for (id in ids.asReversed()) notThrown(computer, id, "Transfer stopped", stopped = true)
}

/** The way to [computer] is gone. What had not arrived comes back into the hand, in its old order. */
internal fun FlingViewModel.lost(computer: Computer) {
    val ids = sends.idsOn(computer)
    computer.link.stopSending(ids)
    for (id in ids.asReversed()) notThrown(computer, id, "The connection to ${computer.name} was lost.")
}

/** What a throw weighs. Words weigh nothing, and have to arrive like the rest. */
internal fun loadsOf(items: List<Held>, ids: List<String>): List<Load> = items.zip(ids).map { (item, id) ->
    when (item) {
        is Held.File -> Load(id, item.size, 1)
        is Held.Folder -> Load(id, item.size, item.count)
        is Held.Text, is Held.Link -> Load(id, 0, 1)
    }
}

/** Why [items] cannot be thrown at [computer], or null when they can. */
internal fun whyNot(items: List<Held>, computer: Computer): String? {
    val folders = items.filterIsInstance<Held.Folder>()
    return when {
        items.any { item -> item.words?.let(Protocol::isTooLong) == true } -> "That text is too long to fling."
        folders.isEmpty() -> null
        !computer.takesFolders -> "${computer.name} needs the new Fling for whole folders."
        else -> folders.firstOrNull { it.count == 0 }?.let { "There is nothing in ${it.name}." }
    }
}

// ---- the landing ---------------------------------------------------------------

/** How throws arrive on the computer they go to now. Null when it has only the one way. */
val FlingViewModel.landing: String? get() = target?.landing

/** One of "silk", "flock", "glass", "slam" and "surface". */
fun FlingViewModel.setLanding(id: String) {
    target?.chooseLanding(id)
}

/**
 * Chooses it and shows it once on the computer, with a sample of its own.
 * It lands where a throw would, unless [aim] says otherwise.
 */
fun FlingViewModel.tryLanding(id: String, aim: Pair<Float, Float>? = target?.let { landingPoint(it) }, speed: Float = 0.5f) {
    target?.tryLanding(id, aim, speed)
}

// ---- whole folders -------------------------------------------------------------

/** What was picked in the browser comes into the hand. */
fun FlingViewModel.take(picks: Picks) = onShared(picks.held())

/**
 * A folder was chosen in Android's own chooser. It is in the hand at once, and
 * its count, its size and what peeks out of it follow when they are known.
 */
fun FlingViewModel.onFolderChosen(tree: Uri) {
    val main = Handler(Looper.getMainLooper())
    val reader = FolderReader(getApplication())
    thread(name = "folder") {
        val name = reader.nameOf(tree)
        main.post {
            val folder = reader.fromTree(tree, name)
            onShared(listOf(folder))
            thread(name = "folder") {
                val looked = reader.looked(folder)
                main.post { onLooked(folder, looked) }
            }
        }
    }
}
