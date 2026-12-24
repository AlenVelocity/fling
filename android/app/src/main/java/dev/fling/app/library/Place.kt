package dev.fling.app.library

// Albums and folders, made by adding up one long list from MediaStore. No
// folder is opened for this, and nothing in this file touches Android.

/**
 * Something with things in it: an album, a folder, or one of the two pages
 * they are found on. [items] are its own, newest first. [kids] are the places
 * inside it.
 */
class Place(
    /** The same key is the same place, also after the phone was read again. */
    val key: String,
    val name: String,
    val kind: Kind,
    val items: List<Item>,
    val kids: List<Place> = emptyList(),
    val volume: String = "",
    /** For a folder: "Documents/Lisbon". Empty for a whole storage. */
    val path: String = "",
) {
    enum class Kind {
        /** Every photo and video, with the albums above them. */
        Photos,

        /** The newest files, with the folders above them. */
        Files,
        Album,
        Folder;

        /** The two pages themselves are never taken whole. */
        val isPage: Boolean get() = this == Photos || this == Files
    }

    // An album shows some of the same photos again, and so does the list of
    // newest files. Only folders add up.
    private val adds: List<Place> = if (kind == Kind.Folder) kids else emptyList()

    /** How many things are in it, at any depth. */
    val count: Int = items.size + adds.sumOf { it.count }

    /** Their bytes together. What MediaStore does not know counts as nothing. */
    val size: Long = items.sumOf { it.size.coerceAtLeast(0) } + adds.sumOf { it.size }

    /** When something in it last changed. */
    val time: Long = maxOf(items.firstOrNull()?.time ?: 0, adds.maxOfOrNull { it.time } ?: 0)

    /** The up to three things that peek out of its pocket, the front one first. */
    val peek: List<Item> = buildList {
        addAll(items.take(PEEKS))
        for (kid in adds) if (size < PEEKS) addAll(kid.peek.take(PEEKS - size))
    }

    fun holds(item: Item): Boolean = when (kind) {
        Kind.Photos -> item.tab != Tab.Files
        Kind.Files -> false
        Kind.Album -> item.album.isNotEmpty() && key == albumKey(item.album) && item.tab != Tab.Files
        Kind.Folder -> item.volume == volume && isWithin(item.folder, path)
    }

    /** Whether [other] is this place or somewhere inside it. */
    fun holds(other: Place): Boolean =
        key == other.key ||
            (kind == Kind.Folder && other.kind == Kind.Folder && other.volume == volume && isWithin(other.path, path))

    /** Everything in it, at any depth. */
    fun everything(): Sequence<Item> = items.asSequence() + adds.asSequence().flatMap { it.everything() }

    /** This place and every one inside it, from the outside in. */
    fun places(): Sequence<Place> = sequenceOf(this) + kids.asSequence().flatMap { it.places() }

    companion object {
        const val PEEKS = 3
    }
}

internal fun albumKey(album: String) = "album:$album"
internal fun folderKey(volume: String, path: String) = "folder:$volume:$path"

/** Android's own storages differ in case only by mistake, so paths are compared as they are. */
private fun isWithin(path: String, outer: String) = outer.isEmpty() || path == outer || path.startsWith("$outer/")

/** A name that starts with a dot is hidden, and Android/ belongs to the apps. */
fun isShown(path: String): Boolean {
    if (path.isEmpty()) return true
    val parts = path.split('/')
    return !parts.first().equals("Android", ignoreCase = true) && parts.none { it.startsWith(".") }
}

/** All photos and videos, newest first, and their albums, the one with the newest first. */
fun photosPlace(found: List<Item>): Place {
    val all = newestFirst(found)
    val albums = all.filter { it.album.isNotEmpty() }.groupBy { it.album }.map { (id, items) ->
        // Photos in no folder at all have an album without a name.
        val name = items.firstNotNullOfOrNull { it.albumName.ifBlank { null } } ?: "Photos"
        Place(albumKey(id), name, Place.Kind.Album, items)
    }
    return Place("photos", "All photos", Place.Kind.Photos, all, albums.sortedWith(compareByDescending<Place> { it.time }.thenBy { it.name }))
}

/** A folder as MediaStore lists it, which is how one with nothing in it is known. */
data class FolderRow(val volume: String, val path: String)

/**
 * The folders at the top of the phone's storage, with everything under them,
 * and the newest files. [volumes] gives each storage its name, the phone's own
 * first. A memory card is one folder among the others.
 */
fun filesPlace(found: List<Item>, folders: List<FolderRow>, volumes: Map<String, String>): Place {
    class Making(val volume: String, val path: String, val name: String) {
        val items = ArrayList<Item>()
        val kids = LinkedHashMap<String, Making>()

        fun done(): Place = Place(
            folderKey(volume, path), name, Place.Kind.Folder, newestFirst(items),
            // Where a person looks inside, an empty one is there too, but last.
            kids.values.map { it.done() }.sortedWith(byName).sortedBy { it.count == 0 }, volume, path,
        )
    }

    val tops = LinkedHashMap<String, Making>()
    for ((volume, name) in volumes) tops[volume] = Making(volume, "", name)

    fun at(volume: String, path: String): Making? {
        var here = tops[volume] ?: return null
        if (path.isEmpty()) return here
        for (part in path.split('/')) {
            val from = here
            here = from.kids.getOrPut(part) { Making(volume, if (from.path.isEmpty()) part else "${from.path}/$part", part) }
        }
        return here
    }

    for (row in folders) if (isShown(row.path)) at(row.volume, row.path)
    val shown = found.filter { isShown(it.folder) && !it.name.startsWith(".") }
    for (item in shown) at(item.volume, item.folder)?.items?.add(item)

    val own = tops.entries.firstOrNull()?.value?.done()
    val cards = tops.values.drop(1).map { it.done() }
    return Place(
        "files", "Your files", Place.Kind.Files,
        // The photos have a page of their own.
        newestFirst(shown.filter { it.tab == Tab.Files }),
        // Android makes a dozen folders nobody uses, and nobody throws an empty one.
        (own?.kids.orEmpty() + cards).filter { it.count > 0 },
    )
}

private val byName = Comparator<Place> { a, b -> String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name) }.thenBy { it.name }

/** Finds a place again by its key after the phone was read again. Null when it is gone. */
fun Place.find(key: String): Place? = places().firstOrNull { it.key == key }
