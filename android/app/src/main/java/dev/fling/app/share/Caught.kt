package dev.fling.app.share

import android.content.Context
import androidx.core.content.FileProvider
import dev.fling.app.Caught
import dev.fling.app.Held
import java.io.File

// Between what is in the hand and what is written down about it.

internal fun Caught.noted(): Noted = when (item) {
    is Held.Text -> Noted(from, at, words = item.text, lent = lent)
    is Held.Link -> Noted(from, at, words = item.url, link = true, lent = lent)
    // Its address ends with where it is, below the folder that other apps can be let into.
    is Held.File -> Noted(from, at, path = item.uri.path.orEmpty().substringAfter("/pulled/"), name = item.name, mime = item.mime, size = item.size, lent = lent)
    // They only ever go the other way.
    is Held.Folder -> error("a folder cannot be caught")
}

/** Null if it cannot be read any more. */
internal fun Noted.caught(context: Context, files: File): Caught? {
    val item = when {
        path != null -> {
            val uri = runCatching { FileProvider.getUriForFile(context, "${context.packageName}.files", File(files, path)) }.getOrNull() ?: return null
            Held.File(Held.newKey(), uri, name, mime, size, fromPc = true)
        }
        link -> Held.Link(Held.newKey(), words.orEmpty(), fromPc = true)
        else -> Held.Text(Held.newKey(), words.orEmpty(), fromPc = true)
    }
    return Caught(item, from, at, lent)
}
