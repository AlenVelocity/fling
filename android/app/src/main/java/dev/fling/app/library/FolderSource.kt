package dev.fling.app.library

import java.io.File
import java.util.Locale

/** Where the files of a folder are found when it is thrown. */
sealed interface FolderSource {
    /** An album: exactly these, as MediaStore lists them. */
    data class Album(val items: List<Item>) : FolderSource

    /**
     * A folder on one of the phone's storages. All of it is walked when it is
     * thrown. Once somebody has taken something out of it, it is [only] what
     * was left then: a file they did not want may have another name by now,
     * and one that came later was never seen.
     */
    data class Storage(val volume: String, val path: String, val only: List<Named>? = null) : FolderSource

    /** A folder chosen in Android's own chooser, by its tree address. */
    data class Chosen(val tree: String) : FolderSource
}

/** [item], and what it is called inside the folder, "Day 2/IMG_2041.jpg". */
data class Named(val path: String, val item: Item)

/** What a pocket that was taken becomes once it is in the hand. */
fun Picks.Whole.source(): FolderSource {
    if (place.kind == Place.Kind.Album) return FolderSource.Album(place.items.filter { it.key !in without })
    if (without.isEmpty()) return FolderSource.Storage(place.volume, place.path)
    return FolderSource.Storage(
        place.volume, place.path,
        place.everything().filter { it.key !in without }.map { item ->
            val inside = item.folder.removePrefix(place.path).removePrefix("/")
            Named(if (inside.isEmpty()) item.name else "$inside/${item.name}", item)
        }.toList(),
    )
}

/** A file met on the walk, by its path from the folder. */
class Walked(val path: String, val file: File)

/** What a walk found. [shut] is how many folders could not be opened. */
class Walk(val files: List<Walked>, val shut: Int)

/**
 * Every file in [root], at any depth, in an order that keeps each folder
 * together. What is hidden stays out, as it does on the screen. Null when
 * [root] itself cannot be read.
 */
fun walk(root: File, source: FolderSource.Storage, stopped: () -> Boolean = { false }): Walk? {
    val files = ArrayList<Walked>()
    var shut = 0

    // Deeper than PROTOCOL.md allows there is nothing to look for.
    fun into(folder: File, path: String, depth: Int): Boolean {
        val inside = folder.listFiles() ?: return false
        val (folders, plain) = inside.filter { !it.name.startsWith(".") }.sortedBy { it.name.lowercase(Locale.ROOT) }.partition { it.isDirectory }
        for (file in plain) files += Walked(path + file.name, file)
        for (next in folders) {
            if (stopped()) return true
            val at = path + next.name
            if (!isShown(if (source.path.isEmpty()) at else "${source.path}/$at")) continue
            if (depth >= MAX_PARTS || !into(next, "$at/", depth + 1)) shut++
        }
        return true
    }
    return if (into(root, "", 1)) Walk(files, shut) else null
}

/** The limits PROTOCOL.md sets on the path of a file in a folder. */
const val MAX_PARTS = 32
const val MAX_PATH = 1024

/**
 * Makes paths PROTOCOL.md takes out of [found], one for one, and all of them
 * different: two photos of an album can have the same name, and Windows calls
 * "A.jpg" and "a.jpg" the same. Null for one that is too long or too deep.
 */
fun sendablePaths(found: List<String>): List<String?> {
    val taken = HashSet<String>()
    return found.map { raw ->
        val parts = raw.split('/').map(::sendableName)
        if (parts.size > MAX_PARTS) return@map null
        val folder = parts.dropLast(1).joinToString("") { "$it/" }
        val name = parts.last()
        var path = folder + name
        var n = 2
        while (!taken.add(asComputersSee(path))) path = folder + numbered(name, n++)
        path.takeIf { it.length <= MAX_PATH }
    }
}

/** One part of a path. Android's own files never need this, another app's chooser might. */
fun sendableName(name: String): String {
    val clean = name.map { if (it == '/' || it.isISOControl()) '_' else it }.joinToString("")
    return if (clean.isBlank() || clean == "." || clean == "..") "_" else clean
}

/** "IMG.jpg" becomes "IMG (2).jpg". */
private fun numbered(name: String, n: Int): String {
    val dot = name.lastIndexOf('.')
    return if (dot > 0) "${name.substring(0, dot)} ($n)${name.substring(dot)}" else "$name ($n)"
}

/** Windows and the Mac tell fewer names apart than Android does. */
private fun asComputersSee(path: String): String =
    java.text.Normalizer.normalize(path, java.text.Normalizer.Form.NFC)
        .map { if (it in "<>:\"\\|?*") '_' else it }.joinToString("")
        .split('/').joinToString("/") { it.trimEnd('.', ' ') }
        .lowercase(Locale.ROOT)
