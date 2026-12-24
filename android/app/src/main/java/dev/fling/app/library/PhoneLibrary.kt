package dev.fling.app.library

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * What is on this phone, as Android's own index of it (MediaStore) has it.
 *
 * One for the whole app, so opening the picker a second time shows what it
 * showed before at once, and catches up behind it. Only used on the main
 * thread; the reading itself happens on another.
 */
class PhoneLibrary private constructor(private val app: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val shelves = mutableStateMapOf<Tab, Shelf>()
    private val reading = HashMap<Tab, Job>()
    private val begun = HashMap<Tab, Access>()

    /** Pages somebody has looked at. The others are not read until then. */
    private val wanted = HashSet<Tab>()

    /** Pages whose content has changed since they were read. */
    private val stale = Tab.entries.toHashSet()
    private var day = LocalDate.now()
    private val memory = app.getSharedPreferences("library", Context.MODE_PRIVATE)

    val thumbs: Thumbs = PhoneThumbs(app)

    init {
        // One new photo is announced several times over. The wait takes them together.
        val watcher = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                stale += Tab.entries
                wanted.forEach { read(it, wait = 400) }
            }
        }
        app.contentResolver.registerContentObserver(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), true, watcher)
    }

    fun shelf(tab: Tab): Shelf = shelves[tab] ?: Shelf.Loading

    /** The page is on screen. */
    fun want(context: Context, tab: Tab) {
        wanted += tab
        look(context)
    }

    /** Checks what is allowed, and reads what is new since the last look. */
    fun look(context: Context) {
        if (day != LocalDate.now()) {
            // "Today" is another day now.
            day = LocalDate.now()
            stale += Tab.entries
        }
        for (tab in wanted) {
            val access = access(context, tab)
            if (access == Access.Ask || access == Access.Refused) {
                reading.remove(tab)?.cancel()
                shelves[tab] = Shelf.Shut(access)
                stale += tab
                continue
            }
            val under = begun[tab]?.takeIf { reading[tab]?.isActive == true }
            if (readAgain(access, (shelves[tab] as? Shelf.Open)?.access, under, tab in stale)) read(tab, access)
        }
    }

    private fun read(tab: Tab, access: Access? = null, wait: Long = 0) {
        val allowed = access ?: (shelves[tab] as? Shelf.Open)?.access ?: return
        reading.remove(tab)?.cancel()
        begun[tab] = allowed
        stale -= tab
        reading[tab] = scope.launch {
            delay(wait)
            stale -= tab
            val rows = withContext(Dispatchers.IO) {
                // The permission can be taken away while this runs.
                runCatching { if (tab == Tab.Files) inOneRun(files()) else byDay(media(tab)) }
                    .onFailure { Log.w("Fling", "Could not read the library", it) }
                    .getOrDefault(emptyList())
            }
            shelves[tab] = Shelf.Open(rows, allowed)
            // Something came while it was read, and nobody will say so again.
            if (tab in stale) read(tab, allowed, wait = 400)
        }
    }

    // --- What is allowed ---

    internal fun access(context: Context, tab: Tab): Access {
        // Being allowed all files includes the pictures and videos.
        if (Environment.isExternalStorageManager()) return Access.All
        if (tab == Tab.Files) return Access.Some
        val permission = if (tab == Tab.Photos) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_MEDIA_VIDEO
        val all = granted(permission)
        val some = Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        val explain = context.activity()?.shouldShowRequestPermissionRationale(permission) == true
        if (all || some) memory.edit { remove(REFUSED) } else if (explain) memory.edit { putBoolean(REFUSED, true) }
        return mediaAccess(all, some, explain, memory.getBoolean(REFUSED, false))
    }

    private fun granted(permission: String) = app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** Android's question was answered, [tookMs] after it was asked. */
    fun answered(context: Context, tookMs: Long) {
        // An answer faster than anyone can read means Android showed nothing:
        // it was refused for good before Fling could take note.
        if (tookMs < 350 && !granted(Manifest.permission.READ_MEDIA_IMAGES)) memory.edit { putBoolean(REFUSED, true) }
        look(context)
    }

    /** For what can only be switched in Android's settings. */
    fun openSettings(context: Context, tab: Tab) {
        val fling = Uri.fromParts("package", context.packageName, null)
        val pages = if (tab == Tab.Files) {
            listOf(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, fling),
                // Some phones only have the list of all apps.
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
            )
        } else {
            listOf(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, fling))
        }
        for (page in pages) {
            try {
                context.startActivity(page)
                return
            } catch (_: ActivityNotFoundException) {
                Log.w("Fling", "No settings page for ${page.action}")
            }
        }
    }

    // --- Reading ---

    // One light row for each picture and none of the pictures themselves, so
    // even tens of thousands take a moment. Sorted afterwards: some have no
    // date of their own, and MediaStore cannot sort by "this, or else that".

    private fun media(tab: Tab): List<Item> {
        val from = if (tab == Tab.Photos) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val more = arrayOf(FileColumns.DATE_TAKEN, FileColumns.WIDTH, FileColumns.HEIGHT, FileColumns.ORIENTATION) +
            if (tab == Tab.Videos) arrayOf(FileColumns.DURATION) else emptyArray()
        return query(tab, from, COLUMNS + more, null)
    }

    /** Everything that is not a picture, a video or a folder. */
    private fun files(): List<Item> = query(
        Tab.Files,
        MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
        COLUMNS,
        // Folders have no type. A picture in a folder hidden from galleries
        // is not listed as one, but its type still says so.
        "${FileColumns.MIME_TYPE} IS NOT NULL" +
            " AND ${FileColumns.MIME_TYPE} NOT LIKE 'image/%' AND ${FileColumns.MIME_TYPE} NOT LIKE 'video/%'" +
            " AND ${FileColumns.DISPLAY_NAME} NOT LIKE '.%' AND ${FileColumns.SIZE} > 0",
    )

    private fun query(tab: Tab, from: Uri, columns: Array<String>, where: String?): List<Item> {
        val found = ArrayList<Item>()
        app.contentResolver.query(from, columns, where, null, null)?.use { row ->
            val id = row.getColumnIndexOrThrow(FileColumns._ID)
            val name = row.getColumnIndexOrThrow(FileColumns.DISPLAY_NAME)
            val mime = row.getColumnIndexOrThrow(FileColumns.MIME_TYPE)
            val size = row.getColumnIndexOrThrow(FileColumns.SIZE)
            val changed = row.getColumnIndexOrThrow(FileColumns.DATE_MODIFIED)
            val taken = row.getColumnIndex(FileColumns.DATE_TAKEN)
            val length = row.getColumnIndex(FileColumns.DURATION)
            val wide = row.getColumnIndex(FileColumns.WIDTH)
            val high = row.getColumnIndex(FileColumns.HEIGHT)
            val turned = row.getColumnIndex(FileColumns.ORIENTATION)
            found.ensureCapacity(row.count)
            while (row.moveToNext()) {
                // A camera saves a tall picture lying down, with a note to turn it.
                val lying = turned >= 0 && row.getInt(turned) % 180 != 0
                val across = if (lying) high else wide
                val down = if (lying) wide else high
                found += Item(
                    key = ContentUris.withAppendedId(from, row.getLong(id)).toString(),
                    tab = tab,
                    name = row.getString(name) ?: "file",
                    mime = row.getString(mime) ?: "application/octet-stream",
                    size = if (row.isNull(size)) -1 else row.getLong(size),
                    // Taken is in milliseconds, changed in seconds.
                    time = if (taken >= 0 && !row.isNull(taken)) row.getLong(taken) else row.getLong(changed) * 1000,
                    length = if (length >= 0) row.getLong(length) else 0,
                    wide = if (across >= 0) row.getInt(across) else 0,
                    high = if (down >= 0) row.getInt(down) else 0,
                )
            }
        }
        return found
    }

    companion object {
        private const val REFUSED = "refusedBefore"

        private val COLUMNS = arrayOf(
            FileColumns._ID, FileColumns.DISPLAY_NAME, FileColumns.MIME_TYPE, FileColumns.SIZE, FileColumns.DATE_MODIFIED,
        )

        /**
         * Asked for together, because Android asks one question for both. The
         * last one is what makes "only these photos" an answer it remembers.
         */
        val MEDIA: Array<String> = buildList {
            add(Manifest.permission.READ_MEDIA_IMAGES)
            add(Manifest.permission.READ_MEDIA_VIDEO)
            if (Build.VERSION.SDK_INT >= 34) add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        }.toTypedArray()

        private var only: PhoneLibrary? = null

        fun of(context: Context): PhoneLibrary = only ?: PhoneLibrary(context.applicationContext).also { only = it }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
