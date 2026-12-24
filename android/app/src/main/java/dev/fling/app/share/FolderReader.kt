package dev.fling.app.share

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import dev.fling.app.Held
import dev.fling.app.library.FolderSource
import dev.fling.app.library.Item
import dev.fling.app.library.MAX_PARTS
import dev.fling.app.library.Picks
import dev.fling.app.library.Tab
import dev.fling.app.library.Place
import dev.fling.app.library.sendablePaths
import dev.fling.app.library.source
import dev.fling.app.library.walk
import dev.fling.app.net.FolderFile
import dev.fling.app.net.Opened
import dev.fling.app.net.Stop
import dev.fling.app.net.asking
import dev.fling.app.net.measured
import java.io.File
import java.io.IOException

/** What a folder comes to when it is thrown. [left] is how much of it cannot go. */
class FolderList(val files: List<FolderFile>, val left: Int)

/** Reads the things that are thrown. Never on the main thread. */
class FolderReader(private val context: Context) {

    /** Every file of [item], ready to be opened one after the other. Null when it cannot be read at all. */
    fun list(item: Held.Folder, stop: Stop): FolderList? = when (val from = item.source) {
        is FolderSource.Album -> listed(from.items, 0, { it.name }, { it.size }) { open(Uri.parse(it.key), stop) }
        is FolderSource.Storage -> if (from.only != null) {
            // MediaStore finds each of them again, whatever it is called now.
            listed(from.only, 0, { it.path }, { it.item.size }) { open(Uri.parse(it.item.key), stop) }
        } else rootOf(from.volume)?.let { root ->
            walk(if (from.path.isEmpty()) root else File(root, from.path), from) { stop.asked }
        }?.let { found ->
            listed(found.files, found.shut, { it.path }, { it.file.length() }) { open(it.file) }
        }
        is FolderSource.Chosen -> chosen(Uri.parse(from.tree), stop)?.let { found ->
            listed(found.files, found.shut, { it.path }, { it.size }) { open(it.uri, stop) }
        }
    }

    private fun <T> listed(found: List<T>, shut: Int, path: (T) -> String, size: (T) -> Long, open: (T) -> Opened): FolderList {
        val paths = sendablePaths(found.map(path))
        val files = found.zip(paths).mapNotNull { (one, at) -> at?.let { FolderFile(it, size(one)) { open(one) } } }
        return FolderList(files, shut + found.size - files.size)
    }

    private fun rootOf(volume: String): File? {
        val volumes = context.getSystemService(StorageManager::class.java).storageVolumes
        return (volumes.firstOrNull { it.mediaStoreVolumeName == volume }?.directory)
            ?: Environment.getExternalStorageDirectory().takeIf { volumes.none { it.mediaStoreVolumeName == volume } && volume == "external_primary" }
    }

    private fun open(file: File): Opened {
        val input = file.inputStream()
        // Of the open file, so that it is true even if another takes its place.
        return try { Opened(input.channel.size(), input) } catch (e: Exception) { input.close(); throw e }
    }

    /**
     * Opens a content address, once. What the app behind it says about the
     * size is not to be relied on, and the computer must be told exactly: only
     * a file has one. Anything else, a pipe from the cloud for example, is
     * copied first.
     */
    fun open(uri: Uri, stop: Stop): Opened {
        val signal = CancellationSignal()
        val from = asking(stop, AssetFileDescriptor::close, signal::cancel) { context.contentResolver.openAssetFileDescriptor(uri, "r", signal) }
            ?: throw IOException("cannot open $uri")
        // Negative for all that is no file. One that says 0 is easily measured.
        val size = from.parcelFileDescriptor.statSize
        if (size > 0 && from.startOffset == 0L && (from.declaredLength < 0 || from.declaredLength == size)) {
            // Not limited to what it was, so that it shows when there is more of it by the end.
            return Opened(size, ParcelFileDescriptor.AutoCloseInputStream(from.parcelFileDescriptor))
        }
        val input = try { from.createInputStream() } catch (e: Exception) { from.close(); throw e }
        return measured(input, File.createTempFile("outgoing", null, context.cacheDir), stop)
    }

    // --- A folder from Android's own chooser ---

    private class Found(val path: String, val uri: Uri, val size: Long, val mime: String, val time: Long)
    private class Chosen(val files: List<Found>, val shut: Int)
    private class Row(val id: String, val name: String, val mime: String, val size: Long, val time: Long, val flags: Int)

    /** What is in one folder of [tree]. A provider in the cloud may take its time with every page of it. */
    private fun rows(tree: Uri, id: String, stop: Stop): List<Row>? {
        val signal = CancellationSignal()
        return runCatching {
            asking<List<Row>>(stop, {}, signal::cancel) {
                context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), COLUMNS, null, signal)?.use { row ->
                    buildList {
                        while (row.moveToNext()) add(
                            Row(
                                row.getString(0), (row.getString(1) ?: "file").replace('/', '_'), row.getString(2) ?: "application/octet-stream",
                                if (row.isNull(3)) -1 else row.getLong(3), row.getLong(4), row.getInt(5),
                            ),
                        )
                    }
                }
            }
        }.getOrNull()
    }

    private fun chosen(tree: Uri, stop: Stop): Chosen? {
        val files = ArrayList<Found>()
        var shut = 0
        val seen = HashSet<String>()

        fun into(id: String, path: String, depth: Int): Boolean {
            if (!seen.add(id)) return true
            val folders = ArrayList<Pair<String, String>>()
            for (row in rows(tree, id, stop) ?: return false) when {
                row.name.startsWith(".") -> {}
                row.mime == Document.MIME_TYPE_DIR -> folders += row.id to row.name
                // Not a file at all, but something an app makes on request.
                row.flags and Document.FLAG_VIRTUAL_DOCUMENT != 0 -> shut++
                else -> files += Found(path + row.name, DocumentsContract.buildDocumentUriUsingTree(tree, row.id), row.size, row.mime, row.time)
            }
            for ((next, name) in folders) {
                if (stop.asked) return true
                if (depth >= MAX_PARTS || !into(next, "$path$name/", depth + 1)) shut++
            }
            return true
        }
        return if (into(DocumentsContract.getTreeDocumentId(tree), "", 1)) Chosen(files, shut) else null
    }

    /** What a folder that was just chosen is called. */
    fun nameOf(tree: Uri): String = runCatching {
        val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        context.contentResolver.query(folder, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()?.ifBlank { null } ?: "Folder"

    /** A chosen folder before anything in it is known. On the main thread, for its key. */
    fun fromTree(tree: Uri, name: String) = Held.Folder(Held.newKey(), name, -1, -1, FolderSource.Chosen(tree.toString()))

    /** The same folder with its count, its size and what peeks out of it. Null when it cannot be read. */
    fun looked(folder: Held.Folder): Held.Folder? {
        val from = folder.source as? FolderSource.Chosen ?: return folder
        val files = chosen(Uri.parse(from.tree), Stop())?.files ?: return null
        val newest = files.sortedByDescending { it.time }.take(3).map {
            Item(it.uri.toString(), if (it.mime.startsWith("image/")) Tab.Photos else if (it.mime.startsWith("video/")) Tab.Videos else Tab.Files, it.path.substringAfterLast('/'), it.mime, it.size, it.time)
        }
        return folder.copy(count = files.size, size = files.sumOf { it.size.coerceAtLeast(0) }, peek = newest)
    }

    private companion object {
        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS,
        )
    }
}

/** What was picked, as things in the hand. */
fun Picks.held(): List<Held> = list.map { pick ->
    when (pick) {
        is Picks.One -> pick.item.run { Held.File(Held.newKey(), Uri.parse(key), name, mime, size) }
        is Picks.Whole -> Held.Folder(
            Held.newKey(), pick.place.name, pick.count, pick.size, pick.source(),
            // What was left out does not peek out.
            if (pick.without.isEmpty()) pick.place.peek else pick.place.everything().filter { it.key !in pick.without }.take(3).toList(),
            isAlbum = pick.place.kind == Place.Kind.Album,
        )
    }
}
