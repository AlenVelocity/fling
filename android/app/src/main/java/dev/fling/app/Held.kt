package dev.fling.app

import android.net.Uri
import dev.fling.app.library.FolderSource
import dev.fling.app.library.Item

/**
 * One thing that can be thrown at a computer: a picture or a file from this
 * phone, something written, something shared into Fling from another app, or
 * something caught from a computer ([fromPc] is then true, and the screen
 * offers to keep it or pass it on).
 */
sealed interface Held {
    /** A number unique to this card, so the screen can tell cards apart. */
    val key: Long
    val fromPc: Boolean

    /** What it says, for text and links. Null for a file. */
    val words: String?
        get() = when (this) {
            is Text -> text
            is Link -> url
            is File, is Folder -> null
        }

    data class Text(
        override val key: Long,
        val text: String,
        override val fromPc: Boolean = false,
    ) : Held

    data class Link(
        override val key: Long,
        val url: String,
        override val fromPc: Boolean = false,
    ) : Held

    /** A picture or any other file, read through its content [uri]. */
    data class File(
        override val key: Long,
        val uri: Uri,
        val name: String,
        val mime: String,
        /** Size in bytes, or -1 when the app that shared it did not say. */
        val size: Long,
        override val fromPc: Boolean = false,
    ) : Held {
        val isImage: Boolean get() = mime.startsWith("image/")
        val isVideo: Boolean get() = mime.startsWith("video/")
    }

    /**
     * A whole folder or a whole album: one thing in the hand, however much is
     * in it. What exactly is in it is only looked up when it is thrown.
     */
    data class Folder(
        override val key: Long,
        val name: String,
        /** How many files are in it, or -1 when that is not known yet. */
        val count: Int,
        /** Their bytes together, or -1. */
        val size: Long,
        val source: FolderSource,
        /** Up to three things that peek out of it, the front one first. */
        val peek: List<Item> = emptyList(),
        /** Photos in an album, files in a folder. */
        val isAlbum: Boolean = false,
    ) : Held {
        override val fromPc: Boolean get() = false
    }

    companion object {
        private var lastKey = 0L

        /** The next unused card key. Only called on the main thread. */
        fun newKey(): Long = ++lastKey
    }
}

/** "1.2 MB", "840 KB", "12 bytes". Matches what the PC prints on its cards. */
fun humanSize(bytes: Long): String = when {
    bytes < 0 -> ""
    bytes < 1024 -> "$bytes bytes"
    bytes < 1024 * 1024 -> "%.0f KB".format(bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    else -> "%.2f GB".format(bytes / (1024.0 * 1024 * 1024))
}

/** "https://www.example.com/a/b" -> "example.com" and "/a/b". */
fun splitUrl(url: String): Pair<String, String> {
    val withoutScheme = url.substringAfter("://", url)
    val cut = withoutScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }
    val authority = if (cut < 0) withoutScheme else withoutScheme.substring(0, cut)
    val rest = if (cut < 0) "" else withoutScheme.substring(cut)
    val host = authority.substringAfterLast('@').removePrefix("www.")
    return host to (if (rest == "/") "" else rest)
}
