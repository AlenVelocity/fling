package dev.fling.app.library

import androidx.compose.ui.graphics.ImageBitmap

// What the picker knows about the things on the phone. Nothing in this file
// touches Android, so all of it can be tested on a computer.

/** The picker's three pages. Browse is not one: it opens Android's own picker. */
enum class Tab(val title: String) { Photos("Photos"), Videos("Videos"), Files("Files") }

/** One photo, video or file that can be picked. */
data class Item(
    /** Its content address, as text. The same address is the same thing. */
    val key: String,
    val tab: Tab,
    val name: String,
    val mime: String,
    /** Size in bytes, or -1 when unknown. */
    val size: Long,
    /** When it was taken or last changed, in milliseconds since 1970. */
    val time: Long,
    /** How long a video runs, in milliseconds. 0 for everything else. */
    val length: Long = 0,
    /** The picture's size in pixels the way it is seen, or 0 when unknown. */
    val wide: Int = 0,
    val high: Int = 0,
    /** The storage it is on, as MediaStore names it. Empty when unknown. */
    val volume: String = "",
    /** The folder it is in, as "DCIM/Camera". Empty at the top of the storage. */
    val folder: String = "",
    /** The album it belongs to. Android calls this a bucket. */
    val album: String = "",
    val albumName: String = "",
)

/** Small pictures of photos and videos. Asked for as a print scrolls into view. */
interface Thumbs {
    /** The picture if it is already in memory. */
    fun ready(print: Item): ImageBitmap?

    /**
     * Loads it, away from the main thread, sharp enough to fill a square of
     * [px] pixels. Null when there is none. Cancelling stops the work.
     */
    suspend fun load(print: Item, px: Int): ImageBitmap?

    /** A finer one for a print in the hand, whose long side is [px] pixels. */
    suspend fun fine(print: Item, px: Int): ImageBitmap?
}

/** How much Android lets Fling see. */
enum class Access {
    /** Never asked, or refused once. Asking again shows Android's question. */
    Ask,

    /** Refused for good. Android no longer shows the question, only its settings can change it. */
    Refused,

    /** "Only these photos", or for files: what Android shows every app. */
    Some,
    All,
}

/** What one page has to show. */
sealed interface Shelf {
    /** Not read yet. Shows nothing: it takes less time than an indicator would. */
    data object Loading : Shelf

    /** Nothing may be read until the person says so. */
    data class Shut(val access: Access) : Shelf

    data class Open(val rows: List<Row>, val access: Access) : Shelf {
        val empty: Boolean get() = rows.isEmpty()
    }

    sealed interface Row {
        val key: String
    }

    /** The day, above the prints from that day. */
    data class Day(val title: String, override val key: String) : Row

    data class Cell(val print: Item) : Row {
        override val key: String get() = print.key
    }
}

/**
 * Works out where photos or videos stand.
 *
 * Android does not say outright that it will not ask again. It only says
 * whether it wants an explanation shown first ([explain]), which is true after
 * one refusal and false both before the first question and after the last. So
 * [refusedBefore] remembers that it has been true once. Leaving the question
 * without answering sets neither, and it can be asked again.
 */
fun mediaAccess(all: Boolean, some: Boolean, explain: Boolean, refusedBefore: Boolean): Access = when {
    all -> Access.All
    some -> Access.Some
    refusedBefore && !explain -> Access.Refused
    else -> Access.Ask
}

/**
 * Whether what is there has to be read, or read again. [had] is what was
 * allowed when it was last read and [reading] what the reading under way was
 * begun with, each null if there is none.
 */
internal fun readAgain(now: Access, had: Access?, reading: Access?, stale: Boolean): Boolean = when {
    stale -> true
    // With "only these photos" the choice itself may have changed, which nothing announces.
    now != Access.All -> true
    // It is on its way. Beginning anew each time somebody asks would keep them waiting twice as long.
    reading == now -> false
    else -> had != now
}
