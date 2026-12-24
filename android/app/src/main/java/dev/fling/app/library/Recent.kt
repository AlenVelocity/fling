package dev.fling.app.library

import dev.fling.app.Caught
import dev.fling.app.Held
import dev.fling.app.Past

/**
 * One of the last things on this phone: a photo, a video or a file, or words
 * that were flung or caught. They stand in the pocket at home, and are the
 * first page of the library.
 */
sealed interface Recent {
    /** The same key is the same thing, at home and in the library. */
    val key: String
    val time: Long

    data class Saved(val item: Item) : Recent {
        override val key get() = item.key
        override val time get() = item.time
    }

    data class Said(val past: Past) : Recent {
        override val key = "past ${past.item.words}"
        override val time get() = past.at
    }
}

/**
 * Everything in [found] and the words in [past], newest first, and no more
 * than [most]. What was caught and is still to be saved is in [found] as well.
 */
fun recent(found: List<List<Item>>, past: List<Past>, most: Int = RECENT): List<Recent> =
    (found.flatMap { items -> items.map(Recent::Saved) } + past.filter { it.item.words != null }.map(Recent::Said))
        .sortedByDescending { it.time }
        .take(most)

/** What was caught, as something that lies in the library. Null for words, which are there anyway. */
fun Caught.asItem(): Item? = (item as? Held.File)?.let {
    Item(it.uri.toString(), if (it.isImage) Tab.Photos else if (it.isVideo) Tab.Videos else Tab.Files, it.name, it.mime, it.size, at)
}

const val RECENT = 2000
