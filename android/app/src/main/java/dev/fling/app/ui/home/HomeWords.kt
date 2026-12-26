package dev.fling.app.ui.home

import dev.fling.app.Held
import dev.fling.app.Standing
import dev.fling.app.humanSize
import dev.fling.app.library.Item
import dev.fling.app.library.Tab
import dev.fling.app.splitUrl
import dev.fling.app.ui.browse.counted
import dev.fling.app.ui.browse.digits
import dev.fling.app.ui.note

// Everything the front of the pocket says at home. Nothing here touches
// Android, so all of it is tested on a computer.

/** One thing that can stand in the pocket. The same [key] is the same thing, at home and in the library. */
sealed interface Thing {
    val key: String

    /** Found on this phone. */
    data class Found(val item: Item) : Thing {
        override val key get() = item.key
    }

    /** Words from before, or something in the hand. */
    data class Given(override val key: String, val held: Held) : Thing
}

/** Why it stands there. */
enum class Why {
    /** It is one of the last things on this phone. */
    Recent,

    /** It was picked, shared into Fling, or came back. */
    Hand,

    /** It came from a computer. */
    Caught,

    /** It is large, and on its way. */
    Sending,
}

/** What a word or a button at home does. */
enum class Act(val label: String) {
    Library("Library"), Receive("Receive"), Fling("Fling"), PutDown("Put down"),
    Open("Open"), Copy("Copy"), Save("Save"), Share("Share"), Stop("Stop"), Clear("Clear"), Allow("Allow photos"),
    Again("Try again"), Add("Add computer"), Update("Update"),
}

/** All that what is said at home depends on. */
data class Facts(
    val why: Why = Why.Recent,
    val thing: Thing? = null,
    /** Which one of how many it is. */
    val place: Int = 0,
    val count: Int = 0,
    /** How many were chosen by tapping them. */
    val chosen: Int = 0,
    val caughtFrom: String = "",
    val percent: Int = 0,
    /** Where what is large goes, when that is not the computer at the top. */
    val elsewhere: String? = null,
    /** Something has just happened. */
    val notice: String? = null,
    /** How something large has ended, that nobody has read yet. */
    val ended: String? = null,
    /** It is being written to this phone. */
    val keeping: Boolean = false,
    /** The lip is being pulled down, far enough or not yet. */
    val pulling: Boolean? = null,
    /** The computer was asked for something, and has not answered yet. */
    val reaching: Boolean = false,
    /** For the very first time: how Receive works. */
    val hint: Boolean = false,
    /** The phone has not been read yet. */
    val loading: Boolean = false,
    /** Android does not let Fling see the photos. */
    val shut: Boolean = false,
    /** The computer does not answer. */
    val asleep: Boolean = false,
    /** There is no computer yet. */
    val alone: Boolean = false,
    /** The version of a newer Fling that nobody has put off. */
    val update: String? = null,
)

/** What is in the third line. */
sealed interface Third {
    data object Nothing : Third
    data class Says(val text: String, /** It is which one of how many this is. */ val counts: Boolean = false) : Third
    data class Does(val act: Act, val label: String = act.label) : Third
    data class Bar(val percent: Int) : Third
}

data class Front(
    val title: String,
    /** Kept whole when the name before it has to be cut. */
    val percent: String = "",
    val note: String = "",
    val third: Third = Third.Nothing,
    val left: Act? = null,
    val main: Act? = null,
    val mainLabel: String = main?.label.orEmpty(),
    val right: Act? = null,
    /** What the button does is being done, and only then it can be pressed again. */
    val busy: Boolean = false,
)

fun front(f: Facts): Front {
    val title = f.thing?.let(::titleOf).orEmpty()
    if (f.why == Why.Sending) {
        // The one before it is not forgotten over this.
        return Front(title, "${f.percent}%", f.ended ?: f.elsewhere?.let { "Sending to $it" } ?: "Sending", Third.Bar(f.percent), main = Act.Stop)
    }
    val waits = when {
        f.pulling == true -> "Release for clipboard"
        f.pulling == false -> "Pull for clipboard"
        f.reaching -> "Receiving"
        else -> null
    }?.let { Third.Says(it) }
    // It is said where it is in nobody's way: not of what is in the hand, or came from a computer.
    val newer = f.update?.let { Third.Does(Act.Update, "Fling $it is out") }
    val third = when {
        waits != null -> waits
        f.chosen > 0 -> Third.Does(Act.Clear)
        f.why == Why.Caught -> Third.Does(Act.Fling)
        f.hint && f.notice == null && f.ended == null -> Third.Says("Tap Receive for clipboard, hold to grab")
        newer != null && f.why == Why.Recent -> newer
        f.count > 1 -> Third.Says("${digits(f.place + 1)} of ${digits(f.count)}", counts = true)
        else -> Third.Nothing
    }
    // What has just happened is read once, in the place of what can be read any time.
    val news = f.notice ?: f.ended
    val note = news ?: when {
        f.chosen > 0 -> ""
        f.why == Why.Caught && f.caughtFrom.isNotEmpty() ->
            "From ${f.caughtFrom}" + if (f.count > 1) ", ${digits(f.place + 1)} of ${digits(f.count)}" else ""
        else -> f.thing?.let(::noteOf).orEmpty()
    }
    // The button says what it does. Without somebody to throw at, that is something about that.
    val throws = if (f.alone) Act.Add else if (f.asleep) Act.Again else Act.Fling
    fun fling(n: Int) = if (throws == Act.Fling && n > 1) "Fling ${digits(n)}" else throws.label
    return when (f.why) {
        Why.Caught -> Front(title, note = note, third = third, left = Act.PutDown, main = keepOf(f.thing), right = Act.Share, busy = f.keeping)
        Why.Hand -> Front(title, note = note, third = third, left = Act.PutDown, main = throws, mainLabel = fling(f.count), right = Act.Library)
        else -> when {
            f.thing != null -> Front(
                if (f.chosen > 0) "${digits(f.chosen)} selected" else title, note = note, third = third,
                left = Act.Library, main = throws, mainLabel = fling(f.chosen), right = Act.Receive,
            )
            // Before anything was read there is nothing to say about it.
            f.loading -> Front("", note = news.orEmpty(), third = waits ?: Third.Nothing, left = Act.Library, right = Act.Receive)
            else -> Front(
                "Nothing here yet", note = news.orEmpty(), third = waits ?: newer ?: Third.Nothing,
                left = if (f.shut) Act.Library else null, main = if (f.shut) Act.Allow else Act.Library, right = Act.Receive,
            )
        }
    }
}

/** What somebody wanted when there was no computer for it. */
sealed interface Wanted {
    /** These were to go, by their keys. */
    data class Throw(val keys: List<String>) : Wanted
    data object Clipboard : Wanted

    /** Receive was held, to point at something. */
    data object Grab : Wanted

    /** Only that the computer answers. */
    data object Answer : Wanted
}

/** What trying again does, once there is a computer. Whatever it is, the page is through with it then. */
enum class Again { Throw, Pull, Pick, Home }

/**
 * The same thing is done again, and never another one: whoever wanted to
 * receive does not send, and whoever wanted to send does not send what has come
 * to stand in front meanwhile. [front] is what a throw would throw now, and
 * [points] whether the phone is moved for all this.
 */
fun Wanted.again(front: List<String>, points: Boolean): Again = when (this) {
    is Wanted.Throw -> if (keys.isNotEmpty() && keys == front) Again.Throw else Again.Home
    Wanted.Clipboard -> if (points) Again.Pull else Again.Pick
    // Nobody can hold a finger on it from a page. At home it can be held again.
    Wanted.Grab, Wanted.Answer -> Again.Home
}

fun failedWords(wanted: Wanted): String = when (wanted) {
    is Wanted.Throw -> "Couldn’t send"
    Wanted.Clipboard, Wanted.Grab -> "Couldn’t receive"
    Wanted.Answer -> "Couldn’t connect"
}

/** What one does with something that was caught. */
fun keepOf(thing: Thing?): Act = when ((thing as? Thing.Given)?.held) {
    is Held.Link -> Act.Open
    is Held.Text -> Act.Copy
    else -> Act.Save
}

fun titleOf(thing: Thing): String = when (thing) {
    is Thing.Found -> thing.item.name
    is Thing.Given -> when (val held = thing.held) {
        is Held.File -> held.name
        is Held.Folder -> held.name
        is Held.Link -> splitUrl(held.url).first
        is Held.Text -> "Text"
    }
}

fun noteOf(thing: Thing): String = when (thing) {
    is Thing.Found -> sizeOf(thing.item.size)
    is Thing.Given -> when (val held = thing.held) {
        is Held.File -> sizeOf(held.size)
        is Held.Folder -> folderNote(held)
        is Held.Link -> "Link"
        is Held.Text -> ""
    }
}

private fun sizeOf(bytes: Long) = if (bytes > 0) humanSize(bytes) else ""

/** All of it, for somebody who cannot see it. */
fun spokenOf(thing: Thing): String {
    val kind = when (thing) {
        is Thing.Found -> when (thing.item.tab) {
            Tab.Photos -> "Photo"
            Tab.Videos -> "Video"
            Tab.Files -> "File"
        }
        is Thing.Given -> when (val held = thing.held) {
            is Held.File -> if (held.isImage) "Photo" else if (held.isVideo) "Video" else "File"
            is Held.Folder -> if (held.isAlbum) "Album" else "Folder"
            is Held.Link -> "Link"
            is Held.Text -> return "Text, ${held.text.take(200)}"
        }
    }
    val note = if (kind == "Link") "" else noteOf(thing)
    return listOf(kind, titleOf(thing), note).filter { it.isNotEmpty() }.joinToString(", ")
}

/** "212 photos, 1.20 GB", as far as it is known. */
fun folderNote(item: Held.Folder): String = when {
    item.count < 0 -> "Looking inside"
    item.count == 0 -> "Nothing in it"
    else -> {
        val many = counted(item.count, if (item.isAlbum) "photo" else "file")
        if (item.size > 0) "$many, ${humanSize(item.size)}" else many
    }
}

/** What is under the computer's name. [going]: something large is on its way there, behind what stands in the pocket. */
fun statusOf(standing: Standing?, landed: Boolean, going: Boolean = false): String = when {
    landed -> "Landed"
    going -> "Sending"
    standing == null -> "Pair"
    else -> standing.note
}

/** What the computer says is under the marker, short enough for one line. */
fun grabWords(kind: String?, label: String?): String {
    val named = label?.trim()?.takeIf { it.isNotEmpty() }
    return when (kind) {
        "region" -> "What is in the box"
        "link" -> named ?: "A link"
        "file" -> named ?: "A file"
        "image" -> named ?: "A picture"
        "window" -> named ?: "Window"
        "screen" -> "This screen"
        else -> ""
    }
}

/** How large the two names in the header are, and how much room there is for the first. */
class Heading(val size: Float, val room: Float, /** "Landing" is under the second one. */ val explains: Boolean)

/**
 * Both names have the same size: 22 where that fits, and never less than 18.
 * After that the computer's name is cut. [name] and [landing] say how wide each
 * is at a size, and [room] is what there is for both and the air between.
 */
fun heading(room: Float, name: (Float) -> Float, landing: (Float) -> Float): Heading {
    val size = listOf(22f, 21f, 20f, 19f, 18f).firstOrNull { name(it) + landing(it) + AIR <= room } ?: 18f
    val left = room - landing(size) - AIR
    return Heading(size, left, explains = size == 22f && left - name(size) >= PLENTY - AIR)
}

/** There is at least this much between the two names, and "Landing" is only written with this much. */
private const val AIR = 24f
private const val PLENTY = 72f
