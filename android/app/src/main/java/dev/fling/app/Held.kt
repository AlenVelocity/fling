package dev.fling.app

import android.net.Uri

/**
 * One thing "in hand": shown as a card, ready to be thrown at the PC.
 *
 * It got there either by being shared into Fling from another app, or by
 * being pulled from the PC's clipboard ([fromPc] is then true, and the card
 * offers Save and Share).
 */
sealed interface Held {
    /** A number unique to this card, so the screen can tell cards apart. */
    val key: Long
    val fromPc: Boolean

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
