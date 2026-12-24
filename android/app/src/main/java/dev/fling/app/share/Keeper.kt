package dev.fling.app.share

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import dev.fling.app.Held
import java.util.concurrent.CancellationException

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
        // Folders only ever go from the phone to a computer.
        is Held.Folder -> null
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
        // A full phone, or one that has taken its storage away, says so here already.
        val target = runCatching { resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, entry) }.getOrNull() ?: return null
        return try {
            resolver.openInputStream(item.uri).use { input ->
                resolver.openOutputStream(target).use { output ->
                    if (input == null || output == null) error("could not open the file")
                    input.copyTo(output)
                }
            }
            entry.clear()
            entry.put(MediaStore.Downloads.IS_PENDING, 0)
            // Until then nobody else sees it, and it goes again after some days.
            if (resolver.update(target, entry, null, null) != 1) error("could not let others see it")
            "Saved to Downloads/Fling"
        } catch (e: Exception) {
            runCatching { resolver.delete(target, null, null) }
            null
        }
    }

    /** Opens a link in this phone's browser. False when nothing can open it. */
    fun open(context: Context, url: String): Boolean = runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    /** Opens a picture or a file in whatever app shows such things. */
    fun view(context: Context, item: Held.File): Boolean = runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(item.uri, item.mime)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
    }.isSuccess

    /** Opens Android's share sheet for a card. */
    fun share(context: Context, items: List<Held>) {
        val item = items.firstOrNull() ?: return
        val files = items.filterIsInstance<Held.File>()
        if (files.size > 1) return shareFiles(context, files)
        val send = Intent(Intent.ACTION_SEND)
        when (item) {
            is Held.Folder -> return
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

    private fun shareFiles(context: Context, files: List<Held.File>) {
        val kind = files.map { it.mime.substringBefore('/') }.distinct().singleOrNull() ?: "*"
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).setType("$kind/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(files.map { it.uri }))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(files[0].name, files[0].uri).apply {
            files.drop(1).forEach { addItem(ClipData.Item(it.uri)) }
        }
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** What a picture or a video looks like, no larger than [maxSide]. Null when it cannot be read. */
    fun picture(context: Context, item: Held.File, maxSide: Int): Bitmap? = picture(context, item.uri, item.mime, maxSide)

    fun picture(context: Context, uri: Uri, mime: String, maxSide: Int): Bitmap? = when {
        mime.startsWith("video/") -> frame(context, uri, maxSide)
        mime.startsWith("image/") -> thumbnail(context, uri, maxSide)
        else -> null
    }

    /** Its width over its height. 1 when it cannot be read. */
    fun shape(context: Context, item: Held.File): Float {
        if (item.isVideo) return frame(context, item.uri, 256)?.let { it.width / it.height.toFloat() } ?: 1f
        var shape = 1f
        runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, item.uri)) { _, info, _ ->
                shape = info.size.width / info.size.height.toFloat()
                // The first bytes say it. The rest is not wanted.
                throw CancellationException()
            }
        }
        return shape
    }

    /**
     * A frame of a video. Android's own small picture of it comes first: that
     * is what the picker shows. Not every app that shares a video has one.
     */
    private fun frame(context: Context, uri: Uri, maxSide: Int): Bitmap? =
        runCatching { context.contentResolver.loadThumbnail(uri, Size(maxSide, maxSide), null) }.getOrNull() ?: runCatching {
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(context, uri)
                // From the middle, as Android does. It keeps the frame's
                // proportions inside this square.
                val half = (reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000 / 2
                reader.getScaledFrameAtTime(half, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxSide, maxSide)
            } finally {
                reader.release()
            }
        }.getOrNull()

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
