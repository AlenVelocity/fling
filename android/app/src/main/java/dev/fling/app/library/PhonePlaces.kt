package dev.fling.app.library

import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The two pages of the browser. */
enum class Side { Photos, Files }

/** What a page of the browser has to show. */
sealed interface Room {
    data object Loading : Room

    /** Nothing may be read until the person says so. */
    data class Shut(val access: Access) : Room

    /** [access] is [Access.Some] when Android only shows the photos that were chosen for Fling. */
    data class Open(val place: Place, val access: Access) : Room
}

/**
 * The albums and the folders of this phone. Each page is one question to
 * MediaStore, added up in memory, so nothing is walked to draw it.
 *
 * One for the whole app: opening the browser again shows what it showed
 * before at once, and catches up behind it. Main thread only.
 */
class PhonePlaces private constructor(private val app: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val rooms = mutableStateMapOf<Side, Room>()
    private val reading = HashMap<Side, Job>()
    private val begun = HashMap<Side, Access>()
    private val wanted = HashSet<Side>()
    private val stale = Side.entries.toHashSet()
    private val library = PhoneLibrary.of(app)

    init {
        // One new photo is announced several times over. The wait takes them together.
        val watcher = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                stale += Side.entries
                for (side in wanted) (rooms[side] as? Room.Open)?.let { read(side, it.access, wait = 400) }
            }
        }
        app.contentResolver.registerContentObserver(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), true, watcher)
    }

    fun room(side: Side): Room = rooms[side] ?: Room.Loading

    /** Every page that has been read, for [Picks.refreshed]. */
    fun open(): List<Place> = rooms.values.mapNotNull { (it as? Room.Open)?.place }

    /** The page is on the screen, or the app has come back to it. */
    fun want(context: Context, side: Side) {
        wanted += side
        val access = library.access(context, if (side == Side.Photos) Tab.Photos else Tab.Files)
        // Without all files there are no folders to show: Android would leave
        // most of what is in them out without a word.
        if (access == Access.Ask || access == Access.Refused || (side == Side.Files && access != Access.All)) {
            reading.remove(side)?.cancel()
            rooms[side] = Room.Shut(access)
            stale += side
            return
        }
        // Allowed since. Until it is read there is nothing to say no to.
        if (rooms[side] is Room.Shut) rooms[side] = Room.Loading
        val under = begun[side]?.takeIf { reading[side]?.isActive == true }
        if (readAgain(access, (rooms[side] as? Room.Open)?.access, under, side in stale)) read(side, access)
    }

    private fun read(side: Side, access: Access, wait: Long = 0) {
        reading.remove(side)?.cancel()
        begun[side] = access
        stale -= side
        reading[side] = scope.launch {
            delay(wait)
            stale -= side
            val place = withContext(Dispatchers.IO) {
                // The permission can be taken away while this runs.
                runCatching { if (side == Side.Photos) photosPlace(rows(PICTURES).items) else files() }
                    .onFailure { Log.w("Fling", "Could not read the phone", it) }.getOrNull()
            } ?: if (side == Side.Photos) photosPlace(emptyList()) else filesPlace(emptyList(), emptyList(), emptyMap())
            rooms[side] = Room.Open(place, access)
            // Something came while it was read, and nobody will say so again.
            if (side in stale) read(side, access, wait = 400)
        }
    }

    private fun files(): Place {
        val storages = app.getSystemService(StorageManager::class.java).storageVolumes.sortedByDescending { it.isPrimary }
        val all = rows(null, storages.mapNotNullTo(HashSet()) { it.directory?.path })
        val volumes = LinkedHashMap<String, String>()
        for (storage in storages) storage.mediaStoreVolumeName?.let { volumes[it] = storage.getDescription(app) }
        return filesPlace(all.items, all.folders, volumes)
    }

    private class Rows(val items: List<Item>, val folders: List<FolderRow>)

    private fun rows(where: String?, roots: Set<String> = emptySet()): Rows {
        val items = ArrayList<Item>()
        val folders = ArrayList<FolderRow>()
        app.contentResolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), COLUMNS, where, null, null)?.use { row ->
            // The same folder and album names come thousands of times over.
            val same = HashMap<String, String>()
            fun text(column: Int) = row.getString(column)?.let { same.getOrPut(it) { it } } ?: ""
            while (row.moveToNext()) {
                val name = row.getString(1) ?: continue
                val volume = text(9)
                val folder = text(8).trim('/')
                val mime = row.getString(2)
                if (row.getInt(12) == FOLDER) {
                    // The storage itself is listed too, and is in no folder.
                    if (row.isNull(8) || row.getString(15) in roots) continue
                    folders += FolderRow(volume, if (folder.isEmpty()) name else "$folder/$name")
                    continue
                }
                val id = row.getLong(0)
                // Its size is that of the file, and the phone may have been held upright.
                val onItsSide = row.getInt(16) % 180 != 0
                val (tab, from) = when (row.getInt(3)) {
                    FileColumns.MEDIA_TYPE_IMAGE -> Tab.Photos to MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    FileColumns.MEDIA_TYPE_VIDEO -> Tab.Videos to MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    else -> Tab.Files to MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
                }
                items += Item(
                    // The same address on both pages, so that a photo is the same photo on both.
                    key = ContentUris.withAppendedId(from, id).toString(),
                    tab = tab,
                    name = name,
                    mime = mime?.let { same.getOrPut(it) { it } } ?: "application/octet-stream",
                    size = if (row.isNull(4)) -1 else row.getLong(4),
                    // Taken is in milliseconds, changed in seconds.
                    time = if (tab != Tab.Files && !row.isNull(6)) row.getLong(6) else row.getLong(5) * 1000,
                    length = if (tab == Tab.Videos) row.getLong(7) else 0,
                    wide = row.getInt(if (onItsSide) 14 else 13),
                    high = row.getInt(if (onItsSide) 13 else 14),
                    volume = volume,
                    folder = folder,
                    album = if (tab == Tab.Files) "" else text(10),
                    albumName = if (tab == Tab.Files) "" else text(11),
                )
            }
        }
        return Rows(items, folders)
    }

    companion object {
        /** MediaStore's number for a folder in the FORMAT column. */
        private const val FOLDER = 0x3001

        private const val PICTURES =
            "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})"

        private val COLUMNS = arrayOf(
            FileColumns._ID, FileColumns.DISPLAY_NAME, FileColumns.MIME_TYPE, FileColumns.MEDIA_TYPE, FileColumns.SIZE,
            FileColumns.DATE_MODIFIED, FileColumns.DATE_TAKEN, FileColumns.DURATION, FileColumns.RELATIVE_PATH,
            FileColumns.VOLUME_NAME, FileColumns.BUCKET_ID, FileColumns.BUCKET_DISPLAY_NAME, "format",
            FileColumns.WIDTH, FileColumns.HEIGHT, FileColumns.DATA, FileColumns.ORIENTATION,
        )

        private var only: PhonePlaces? = null

        fun of(context: Context): PhonePlaces = only ?: PhonePlaces(context.applicationContext).also { only = it }
    }
}
