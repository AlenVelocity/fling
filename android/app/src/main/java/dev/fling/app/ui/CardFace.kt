package dev.fling.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.fling.app.Held
import dev.fling.app.humanSize
import dev.fling.app.share.Keeper
import dev.fling.app.splitUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The card's corner radius, from DESIGN.md. */
val CardShape = RoundedCornerShape(28.dp)

// The same three drawings as the PC's cards (pc/src/overlay/overlay.ts),
// each on a 20 x 20 grid.
private const val ICON_LINK =
    "M8.6 11.4a3 3 0 0 0 4.24 0l2.4-2.4a3 3 0 0 0-4.24-4.24l-.9.9 M11.4 8.6a3 3 0 0 0-4.24 0l-2.4 2.4a3 3 0 0 0 4.24 4.24l.9-.9"
private const val ICON_FILE =
    "M6 2.5h5l4.5 4.5v9A1.5 1.5 0 0 1 14 17.5H6A1.5 1.5 0 0 1 4.5 16V4A1.5 1.5 0 0 1 6 2.5z M11 2.5V7h4.5"
private const val ICON_IMAGE =
    "M5 3.5h10a2.5 2.5 0 0 1 2.5 2.5v8a2.5 2.5 0 0 1-2.5 2.5h-10a2.5 2.5 0 0 1-2.5-2.5v-8a2.5 2.5 0 0 1 2.5-2.5z " +
        "M5.6 8a1.4 1.4 0 1 0 2.8 0a1.4 1.4 0 1 0-2.8 0 M3 14.5l4.2-3.7 3 2.6 2.6-2.1 4.2 3.7"

/** A line drawing from SVG path data, stroked in one colour. */
@Composable
private fun Pictogram(pathData: String, color: Color, modifier: Modifier = Modifier) {
    val path = remember(pathData) { PathParser().parsePathString(pathData).toPath() }
    Canvas(modifier) {
        val factor = size.minDimension / 20f
        scale(factor, factor, pivot = Offset.Zero) {
            drawPath(path, color, style = Stroke(width = 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/**
 * The yellow tag in the corner of a card: what kind of thing it is. A file
 * shows its extension (PDF, ZIP) when it has a short one.
 */
@Composable
private fun Tag(item: Held) {
    Box(
        modifier = Modifier
            .size(52.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.sun),
        contentAlignment = Alignment.Center,
    ) {
        when (item) {
            is Held.Text -> Label("Aa", Type.heading, InkOnSun)
            is Held.Link -> Pictogram(ICON_LINK, InkOnSun, Modifier.size(26.dp))
            is Held.File -> {
                val extension = item.name.substringAfterLast('.', "").takeIf { it.length in 1..4 && it.all(Char::isLetterOrDigit) }
                when {
                    item.isImage -> Pictogram(ICON_IMAGE, InkOnSun, Modifier.size(26.dp))
                    extension != null -> Label(extension.uppercase(), Type.tiny.copy(fontWeight = Type.wordmark.fontWeight), InkOnSun)
                    else -> Pictogram(ICON_FILE, InkOnSun, Modifier.size(26.dp))
                }
            }
        }
    }
}

/**
 * What a card looks like. It fills whatever size it is given; [Hand] decides
 * the size and adds the shadow and the motion.
 */
@Composable
fun CardFace(item: Held, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(CardShape)
            .background(colors.card),
    ) {
        // A picture fills its card edge to edge once it has been decoded.
        val picture = if (item is Held.File && item.isImage) rememberThumbnail(item) else null
        if (picture != null) {
            Image(
                bitmap = picture.asImageBitmap(),
                contentDescription = (item as Held.File).name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
            return@Box
        }

        Column(Modifier.fillMaxSize().padding(22.dp)) {
            Tag(item)
            Spacer(Modifier.height(20.dp))
            when (item) {
                is Held.Text -> {
                    Label(item.text, Type.heading, colors.onCard, modifier = Modifier.weight(1f), maxLines = 7)
                    Label("Text", Type.small, colors.cardSoft)
                }
                is Held.Link -> {
                    val (host, rest) = remember(item.url) { splitUrl(item.url) }
                    Label(host, Type.title, colors.onCard, maxLines = 3)
                    Spacer(Modifier.height(6.dp))
                    Label(rest, Type.small, colors.cardSoft, modifier = Modifier.weight(1f), maxLines = 3)
                    Label("Link", Type.small, colors.cardSoft)
                }
                is Held.File -> {
                    Label(item.name, Type.heading, colors.onCard, modifier = Modifier.weight(1f), maxLines = 4)
                    Label(humanSize(item.size).ifEmpty { if (item.isImage) "Picture" else "File" }, Type.small, colors.cardSoft)
                }
            }
        }
    }
}

/** Decodes a picture off the main thread. Null until it is ready. */
@Composable
private fun rememberThumbnail(item: Held.File): Bitmap? {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(initialValue = null, item.uri) {
        value = withContext(Dispatchers.IO) { Keeper.thumbnail(context, item.uri, maxSide = 1200) }
    }
    return bitmap
}

/** Width divided by height of a picture, or null while it is unknown. */
@Composable
fun rememberAspect(item: Held): Float? {
    if (item !is Held.File || !item.isImage) return null
    val context = LocalContext.current
    val aspect by produceState<Float?>(initialValue = null, item.uri) {
        value = withContext(Dispatchers.IO) {
            Keeper.thumbnail(context, item.uri, maxSide = 64)?.let { it.width.toFloat() / it.height }
        }
    }
    return aspect
}
