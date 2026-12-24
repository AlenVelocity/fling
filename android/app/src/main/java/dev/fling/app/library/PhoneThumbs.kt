package dev.fling.app.library

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.LruCache
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.fling.app.share.Keeper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Small pictures from Android, which makes and keeps them for every gallery.
 * The ones shown last stay in memory, up to an eighth of what the app may use.
 */
class PhoneThumbs(private val context: Context) : Thumbs {
    // Four at a time: more only makes each one slower. What has scrolled away
    // before its turn is never started.
    private val workers = Dispatchers.IO.limitedParallelism(4).asExecutor()

    private val kept = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 8 / 1024).toInt()) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4 / 1024
    }

    // An edited photo keeps its address but not its size, and is loaded again.
    private fun name(print: Item) = "${print.key} ${print.size}"

    override fun ready(print: Item): ImageBitmap? = kept[name(print)]

    override suspend fun load(print: Item, px: Int): ImageBitmap? {
        if (print.tab == Tab.Files) return null
        ready(print)?.let { return it }
        // It comes back in its own proportions and a tile shows its middle, so
        // it is the short side that has to be as large as the tile.
        val short = min(print.wide, print.high)
        val shape = if (short > 0) max(print.wide, print.high) / short.toFloat() else 4 / 3f
        return read(print, (px * shape.coerceAtMost(2.5f)).roundToInt())?.also { kept.put(name(print), it) }
    }

    override suspend fun fine(print: Item, px: Int): ImageBitmap? {
        if (print.tab == Tab.Files) return null
        val now = ready(print)
        return if (now != null && max(now.width, now.height) >= px) now else read(print, px)
    }

    /** Android has no small pictures of what was caught, and is not known to it yet. */
    private fun caught(print: Item, size: Int) =
        if (print.key.startsWith("content://${context.packageName}.")) Keeper.picture(context, Uri.parse(print.key), print.mime, size) else null

    private suspend fun read(print: Item, side: Int): ImageBitmap? = suspendCancellableCoroutine { waiting ->
        val size = side.coerceIn(96, 1024)
        val stop = CancellationSignal()
        waiting.invokeOnCancellation { stop.cancel() }
        workers.execute {
            if (!waiting.isActive) return@execute
            // Broken files and files deleted a moment ago have no picture.
            val picture = (runCatching {
                context.contentResolver.loadThumbnail(Uri.parse(print.key), Size(size, size), stop)
            }.getOrNull() ?: caught(print, size))?.asImageBitmap()
            picture?.prepareToDraw()
            waiting.resume(picture)
        }
    }
}
