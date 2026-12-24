package dev.fling.app.net

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import dev.fling.app.Held
import dev.fling.app.library.FileSheet
import dev.fling.app.library.Item
import dev.fling.app.share.Keeper
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * The small picture that goes ahead of a picture or a video (`thumb` in
 * PROTOCOL.md), so the computer has something to show while the real bytes
 * are still on their way.
 *
 * It is made in the background as soon as the thing is in hand. A throw
 * never waits for it: if it is not ready, the throw goes without.
 */
class Thumbs(private val context: Context) : Smalls {
    /** By content address, and for what peeks out of a folder by "peek" and its key. */
    private val shelf = ThumbShelf<Any>(Executors.newSingleThreadExecutor())

    fun prepare(items: List<Held>) {
        for (item in items) {
            if (item is Held.File && (item.isImage || item.isVideo)) shelf.prepare(item.uri) { make(item) }
            if (item is Held.Folder) for (inside in item.peek) shelf.prepare(nameOf(inside)) { makePeek(inside) }
        }
    }

    override fun thumb(item: Held.File): String? = shelf.of(item.uri)

    /**
     * What peeks out of a folder, the front one last, which is how the
     * computer lays them. One that is not ready yet is left out.
     */
    override fun peeks(item: Held.Folder): List<String> = item.peek.mapNotNull { shelf.of(nameOf(it)) }.reversed()

    /** Lets go of every one that is not for one of [items]. */
    fun keep(items: Collection<Held>) = shelf.keep(
        items.flatMapTo(HashSet()) {
            when (it) {
                is Held.File -> listOf(it.uri)
                is Held.Folder -> it.peek.map(::nameOf)
                else -> emptyList()
            }
        },
    )

    private fun nameOf(inside: Item) = "peek ${inside.key}"

    private fun make(item: Held.File): String? = Keeper.picture(context, item, THUMB_SIDE)?.let { encoded(it, THUMB_MAX_CHARS) }

    /** A photo as it is, and anything else as the sheet it is on the phone. */
    private fun makePeek(inside: Item): String? {
        for (side in intArrayOf(PEEK_SIDE, PEEK_SIDE / 2)) {
            val picture = Keeper.picture(context, Uri.parse(inside.key), inside.mime, side) ?: FileSheet.draw(context, inside.name, inside.size, side)
            encoded(picture, PEEK_MAX_CHARS)?.let { return it }
        }
        return null
    }

    private fun encoded(picture: Bitmap, most: Int): String? {
        val flat = flattened(picture)
        return smallEnough(most) { quality ->
            ByteArrayOutputStream().also { flat.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
        }
    }

    /** JPEG has no see-through, and would show it as black. */
    private fun flattened(picture: Bitmap): Bitmap {
        if (!picture.hasAlpha()) return picture
        return Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply {
                drawColor(Color.WHITE)
                drawBitmap(picture, 0f, 0f, null)
            }
        }
    }
}

/** Holds what [worker] makes, for as long as it is wanted. */
internal class ThumbShelf<K : Any>(private val worker: Executor) {
    /** Empty while one is being made, or when it cannot be. */
    private val made = ConcurrentHashMap<K, String>()

    val size: Int get() = made.size

    fun prepare(key: K, make: () -> String?) {
        if (made.putIfAbsent(key, "") != null) return
        worker.execute {
            // Not wanted any more by the time it is its turn, or by the time it is done.
            if (made.containsKey(key)) runCatching(make).getOrNull()?.let { made.replace(key, it) }
        }
    }

    fun of(key: K): String? = made[key]?.takeIf { it.isNotEmpty() }

    fun keep(keys: Set<K>) {
        made.keys.retainAll(keys)
    }
}

/** The limits PROTOCOL.md sets on `thumb`. */
const val THUMB_SIDE = 320
const val THUMB_MAX_CHARS = 64 * 1024

/** What peeks out of a folder is shown smaller, and there are three of them. */
const val PEEK_SIDE = 240
const val PEEK_MAX_CHARS = 24 * 1024

/**
 * The best JPEG that fits, as a data address, trying lower and lower
 * quality. Null when even the worst is too long.
 */
fun smallEnough(most: Int = THUMB_MAX_CHARS, encode: (quality: Int) -> ByteArray): String? {
    for (quality in intArrayOf(82, 68, 52, 36, 22)) {
        val address = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(encode(quality))
        if (address.length <= most) return address
    }
    return null
}
