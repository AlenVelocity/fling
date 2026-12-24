package dev.fling.app.ui.line

import android.graphics.Bitmap
import android.os.Handler
import android.util.LruCache
import java.util.concurrent.Executors

/** What a sheet looks like, as far as the cloth has to know. */
interface Look {
    val w: Float
    val h: Float

    /** What it is made of, without anything on it. */
    val tone: Int
}

/**
 * The picture on a sheet. [w] and [h] are dp. [key] says which picture it is:
 * two with the same key are the same picture and share one texture.
 *
 * [draw] makes it, off the main thread; null means it cannot be had, and the
 * sheet stays plain. Until it is there the sheet is plain in [tone].
 */
class LinePicture(
    val key: Any,
    override val w: Float,
    override val h: Float,
    @Volatile override var tone: Int,
    val draw: () -> Bitmap?,
) : Look

/** Makes the pictures on its own threads, and keeps the last ones for when they are wanted again. */
internal class PictureShelf(private val back: Handler) {
    private val hands = Executors.newFixedThreadPool(4) { run ->
        Thread(run, "line-pictures").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }
    private val kept = object : LruCache<Any, Bitmap>(96 * 1024 * 1024) {
        override fun sizeOf(key: Any, value: Bitmap) = value.allocationByteCount
    }

    /** [done] gets the bitmap on the line's thread. Not drawn if it is [dropped] before its turn. */
    fun fetch(key: Any, draw: () -> Bitmap?, dropped: () -> Boolean = { false }, done: (Bitmap?) -> Unit) {
        kept.get(key)?.let { return done(it) }
        hands.execute {
            if (dropped()) return@execute
            val made = try {
                draw()?.let {
                    // The GPU copy is made from memory.
                    if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it
                }
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
            if (made != null) kept.put(key, made)
            back.post { done(made) }
        }
    }

    /** Has [pictures] made before anything stands there that shows them. */
    fun prepare(pictures: List<LinePicture>) {
        for (p in pictures) if (kept.get(p.key) == null) fetch(p.key, p.draw) {}
    }

    fun close() {
        hands.shutdownNow()
    }
}
