package dev.fling.app.share

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import dev.fling.app.Held

/**
 * What can be done with a card pulled from the PC: keep it on the phone, or
 * hand it to another app.
 */
object Keeper {

    /**
     * Saves a card. Text and links go to the phone's clipboard; pictures and
     * files go to Downloads/Fling. Returns a short line to show, or null if
     * it failed.
     */
    fun save(context: Context, item: Held): String? = when (item) {
        is Held.Text -> copy(context, item.text)
        is Held.Link -> copy(context, item.url)
        is Held.File -> saveToDownloads(context, item)
    }

    private fun copy(context: Context, text: String): String {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("Fling", text))
        return "Copied to this phone's clipboard"
    }

    /** Writes a file into the shared Downloads folder through MediaStore. */
    private fun saveToDownloads(context: Context, item: Held.File): String? {
        val resolver = context.contentResolver
        val entry = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, item.name)
            put(MediaStore.Downloads.MIME_TYPE, item.mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Fling")
            // Hidden from other apps until every byte is written.
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, entry) ?: return null
        return try {
            resolver.openInputStream(item.uri).use { input ->
                resolver.openOutputStream(target).use { output ->
                    if (input == null || output == null) error("could not open the file")
                    input.copyTo(output)
                }
            }
            entry.clear()
            entry.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(target, entry, null, null)
            "Saved to Downloads/Fling"
        } catch (e: Exception) {
            resolver.delete(target, null, null)
            null
        }
    }

    /** Opens a link in this phone's browser. False when nothing can open it. */
    fun open(context: Context, url: String): Boolean = runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    /** Opens Android's share sheet for a card. */
    fun share(context: Context, item: Held) {
        val send = Intent(Intent.ACTION_SEND)
        when (item) {
            is Held.Text -> send.setType("text/plain").putExtra(Intent.EXTRA_TEXT, item.text)
            is Held.Link -> send.setType("text/plain").putExtra(Intent.EXTRA_TEXT, item.url)
            is Held.File -> {
                send.setType(item.mime).putExtra(Intent.EXTRA_STREAM, item.uri)
                // Let the chosen app read this one file.
                send.clipData = ClipData.newRawUri(item.name, item.uri)
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * Decodes a picture small enough to show on a card. A photo straight
     * from the camera is far larger than the screen, so it is shrunk while
     * it is read instead of afterwards.
     */
    fun thumbnail(context: Context, uri: Uri, maxSide: Int): Bitmap? = runCatching {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > maxSide) {
                val scale = maxSide.toFloat() / longest
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
            }
            // Software bitmaps can be drawn by Compose with any effect.
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }.getOrNull()
}
