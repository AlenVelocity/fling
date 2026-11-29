package dev.fling.app.share

import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import dev.fling.app.Held

/**
 * Turns "Share to Fling" from another app into cards.
 *
 * Android delivers a share as an Intent. Text and links arrive in EXTRA_TEXT;
 * pictures and files arrive as content addresses in EXTRA_STREAM, which this
 * app is allowed to read for as long as it stays open.
 */
object ShareIntake {

    fun itemsFrom(context: Context, intent: Intent?): List<Held> {
        if (intent == null) return emptyList()
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val stream = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                if (stream != null) {
                    listOf(fileFrom(context, stream, intent.type))
                } else {
                    listOfNotNull(textOrLink(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()))
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val streams = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                streams.map { fileFrom(context, it, null) }
            }
            else -> emptyList()
        }
    }

    /** Files chosen in Android's file picker. */
    fun fromUris(context: Context, uris: List<Uri>): List<Held> = uris.map { fileFrom(context, it, null) }

    /**
     * What is on this phone's clipboard: text, a link, or copied pictures
     * and files. Android shows its own "pasted from clipboard" note when
     * this runs, so it is only ever called from a tap on Paste.
     */
    fun fromClipboard(context: Context): List<Held> {
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip ?: return emptyList()
        val items = mutableListOf<Held>()
        for (i in 0 until clip.itemCount) {
            val entry = clip.getItemAt(i)
            val uri = entry.uri
            if (uri != null) {
                items += fileFrom(context, uri, null)
            } else {
                textOrLink(entry.coerceToText(context)?.toString())?.let { items += it }
            }
        }
        return items
    }

    /**
     * Shared text is a link when it is, or ends with, exactly one web
     * address. Browsers share the bare address; many apps share
     * "Some title https://example.com/page", which is still meant as a link.
     */
    fun textOrLink(text: String?): Held? {
        val trimmed = text?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val addresses = URL.findAll(trimmed).map { it.value }.toList()
        val only = addresses.singleOrNull()
        val isLink = only != null && (trimmed == only || (trimmed.endsWith(only) && trimmed.length - only.length <= 200))
        return if (isLink) Held.Link(Held.newKey(), only!!) else Held.Text(Held.newKey(), trimmed)
    }

    private val URL = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    /** Looks up a shared file's name, type and size. */
    private fun fileFrom(context: Context, uri: Uri, typeFromIntent: String?): Held.File {
        val resolver = context.contentResolver
        var name: String? = null
        var size = -1L

        // Content providers describe a file through a one-row table.
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
            runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { row ->
                    if (row.moveToFirst()) {
                        val nameColumn = row.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeColumn = row.getColumnIndex(OpenableColumns.SIZE)
                        if (nameColumn >= 0) name = row.getString(nameColumn)
                        if (sizeColumn >= 0 && !row.isNull(sizeColumn)) size = row.getLong(sizeColumn)
                    }
                }
            }
        }

        val mime = resolver.getType(uri)
            ?: typeFromIntent?.takeIf { !it.contains('*') }
            ?: "application/octet-stream"

        // No name from the provider: use the last part of the address, and
        // give it an extension so the PC knows what to open it with.
        var finalName = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "shared"
        if (!finalName.contains('.')) {
            MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.let { finalName = "$finalName.$it" }
        }

        return Held.File(Held.newKey(), uri, finalName, mime, size)
    }
}
