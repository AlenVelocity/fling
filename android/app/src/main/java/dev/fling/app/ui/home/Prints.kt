package dev.fling.app.ui.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.Size
import androidx.core.graphics.createBitmap
import dev.fling.app.Held
import dev.fling.app.R
import dev.fling.app.library.FileSheet
import dev.fling.app.library.Item
import dev.fling.app.library.Tab
import dev.fling.app.library.clockLength
import dev.fling.app.library.dyeOf
import dev.fling.app.library.extensionOf
import dev.fling.app.share.Keeper
import dev.fling.app.splitUrl
import dev.fling.app.ui.line.LinePicture
import kotlin.math.max
import kotlin.math.roundToInt

/** What photos, words and links are printed on. */
private const val PAPER = 0xFFF7E6
private const val INK = 0x1A1209

/**
 * Draws everything that can stand in the pocket, each once, as large as every
 * other: [PRINT_W] by [PRINT_H]. Making one of these costs nothing. The drawing
 * is done when the pocket asks for it, on a thread of its own.
 */
class Prints(private val context: Context, density: Float) {
    private val face: Typeface = context.resources.getFont(R.font.gabarito)

    /** Pixels for every dp. More than this could not be seen on a print. */
    private val sharp = density.coerceIn(2f, 3f)

    private fun type(size: Float, weight: Int, tint: Int, track: Float = 0f) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = face
        fontVariationSettings = "'wght' $weight"
        textSize = size
        color = solid(tint)
        letterSpacing = track
    }

    private fun solid(rgb: Int) = rgb or (0xFF shl 24)

    /** A print made of [paper], with whatever [draw] puts on it. */
    private fun print(key: String, paper: Int, draw: (Canvas) -> Boolean) = LinePicture(key, PRINT_W, PRINT_H, paper) {
        val made = createBitmap((PRINT_W * sharp).roundToInt(), (PRINT_H * sharp).roundToInt())
        val canvas = Canvas(made)
        canvas.scale(made.width / PRINT_W, made.height / PRINT_H)
        canvas.drawColor(solid(paper))
        if (draw(canvas)) made else null
    }

    /** Makes the letters smaller until [text] is no wider than [wide]. */
    private fun TextPaint.fit(text: String, wide: Float, least: Float = 8f): TextPaint {
        val now = measureText(text)
        if (now > wide) textSize = max(least, textSize * wide / now)
        return this
    }

    /** [text] in lines [step] apart, in any script, and "…" when it is more than [most] lines. */
    private fun lines(text: String, paint: TextPaint, wide: Float, step: Float, most: Int): StaticLayout {
        val metrics = paint.fontMetrics
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, wide.toInt())
            .setIncludePad(false)
            .setLineSpacing(step - (metrics.descent - metrics.ascent), 1f)
            .setUseLineSpacingFromFallbacks(false)
            .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setMaxLines(most)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
    }

    /** Draws [layout] with its first line standing on [base]. */
    private fun Canvas.put(layout: StaticLayout, left: Float, base: Float) {
        save()
        translate(left, base - layout.getLineBaseline(0))
        layout.draw(this)
        restore()
    }

    // ---- pictures ----

    fun photo(item: Item): LinePicture = picture("photo ${item.key} ${item.size}", if (item.tab == Tab.Videos) clockLength(item.length) else null) { px ->
        context.contentResolver.loadThumbnail(Uri.parse(item.key), Size(px, px), null)
    }

    /** A picture that came from outside. */
    fun picture(item: Held.File): LinePicture = picture("held ${item.uri}", null) { px -> Keeper.picture(context, item, px) }

    private fun picture(key: String, length: String?, read: (Int) -> Bitmap?) = print(key, PAPER) { c ->
        // Larger than its place, because what does not fit in there is cut off.
        val from = read((PRINT_H * sharp * 1.3f).roundToInt()) ?: return@print false
        val soft = if (from.config == Bitmap.Config.HARDWARE) from.copy(Bitmap.Config.ARGB_8888, false) else from
        val place = RectF(BORDER, BORDER, PRINT_W - BORDER, BORDER + PICTURE_H)
        c.drawBitmap(soft, middle(soft, place.width() / place.height()), place, Paint(Paint.FILTER_BITMAP_FLAG))
        if (length != null) {
            val small = type(15f, 700, 0xFFFFFF)
            c.drawRect(18f, 19f, 34 + small.measureText(length), 47f, Paint().apply { color = solid(INK) })
            c.drawText(length, 26f, 38f, small)
        }
        true
    }

    /** The part of [from] that has the shape [shape], from its middle. */
    private fun middle(from: Bitmap, shape: Float): Rect {
        val w = minOf(from.width.toFloat(), from.height * shape)
        val h = w / shape
        val left = (from.width - w) / 2
        val top = (from.height - h) / 2
        return Rect(left.roundToInt(), top.roundToInt(), (left + w).roundToInt(), (top + h).roundToInt())
    }

    // ---- lettering ----

    fun file(name: String, size: Long, dark: Boolean): LinePicture {
        val dye = dyeOf(name)
        val paper = FileSheet.cloth(dye, dark) and 0xFFFFFF
        return print("file $name $size $dark", paper) { c ->
            val end = extensionOf(name).uppercase()
            val short = if (name.contains('.') && name.length - name.lastIndexOf('.') <= 6) name.substringBeforeLast('.') else name
            titled(c, end, short, dye.print)
            true
        }
    }

    fun link(url: String): LinePicture {
        val (host, rest) = splitUrl(url)
        return print("link $url", PAPER) { c ->
            titled(c, host, rest.ifEmpty { "Link" }, INK)
            true
        }
    }

    /** Something large over a line, and what it is called under that. */
    private fun titled(c: Canvas, large: String, small: String, tint: Int) {
        // It ends before the corner, where the number goes when it is chosen.
        val wide = 176f
        val head = type(112f, 800, tint, -.025f).fit(large, wide, 30f)
        c.put(lines(large, head, wide + 3, head.textSize, 3), 16f, 25 + head.textSize * .75f)
        c.drawRect(18f, 177f, PRINT_W - 18, 179f, Paint().apply { color = solid(tint) })
        c.put(lines(small, type(24f, 700, tint, -.016f), PRINT_W - 36, 27f, 3), 18f, 216f)
    }

    /** Few words are large, and many as small as one can still read them. */
    fun words(text: String): LinePicture {
        // More than this is never seen, and would only take long to lay out.
        val shown = text.trim().take(400)
        return print("words $shown", PAPER) { c ->
            var size = 40f
            var laid: StaticLayout
            while (true) {
                val paint = type(size, 700, INK, -.018f)
                laid = lines(shown, paint, PRINT_W - 42, size * 1.11f, 60)
                val fits = laid.lineCount * size * 1.11f < PRINT_H - 80 && shown.lines().all { unbroken(it, paint) <= PRINT_W - 42 }
                if (fits || size <= 24) break
                size -= 2
            }
            if (laid.lineCount * size * 1.11f > PRINT_H - 60) laid = lines(shown, type(size, 700, INK, -.018f), PRINT_W - 42, size * 1.11f, 9)
            c.put(laid, 21f, 22 + size)
            true
        }
    }

    /** The widest single word of [line]: a word is not to be cut in two while smaller letters would do. */
    private fun unbroken(line: String, paint: TextPaint) = line.split(' ').maxOf { paint.measureText(it) }

    // ---- folders and albums: a pocket of their own, with what is in it standing in it ----

    // Yellow on ink, and at night ink on yellow.
    private fun cloth(dark: Boolean) = if (dark) 0xFFD21F else INK
    private fun thread(dark: Boolean) = if (dark) INK else 0xFFD21F

    fun folder(item: Held.Folder, dark: Boolean): LinePicture {
        val w = PRINT_W
        val h = PRINT_H
        val key = "folder ${item.name} $dark ${item.peek.joinToString("|") { it.key }}"
        return print(key, cloth(dark)) { c ->
            val peeks = item.peek.take(3).mapNotNull(::peek)
            c.drawRect(0f, 0f, w, h, Paint().apply {
                shader = LinearGradient(
                    0f, 0f, 0f, MOUTH + DIP,
                    solid(if (dark) 0xE2B70E else 0x33271A), solid(if (dark) 0x8C6D00 else 0x0C0804), Shader.TileMode.CLAMP,
                )
            })
            val at = when (peeks.size) {
                3 -> listOf(Triple(62f, 46f, -8f), Triple(204f, 38f, 7f), Triple(134f, 20f, -1.5f))
                2 -> listOf(Triple(88f, 34f, -6f), Triple(182f, 24f, 5f))
                else -> listOf(Triple(134f, 22f, -2.5f))
            }
            // The first one is the front one, so it is drawn last.
            peeks.asReversed().forEachIndexed { i, picture -> standing(c, picture, at[i], if (peeks.size == 3) 116f else 128f) }
            pocket(c, w, h, dark)
            val named = type(50f, 800, thread(dark), -.03f).fit(item.name, w - 38, 25f)
            val laid = if (named.textSize < 36 && ' ' in item.name) lines(item.name, type(33f, 800, thread(dark), -.03f), w - 38, 32.5f, 2)
                else lines(item.name, named, w - 38, named.textSize, 1)
            c.put(laid, 17f, MOUTH + DIP + 26 + laid.paint.textSize * .74f)
            true
        }
    }

    private fun peek(item: Item): Bitmap? = runCatching {
        if (item.mime.startsWith("image/") || item.mime.startsWith("video/")) Keeper.picture(context, Uri.parse(item.key), item.mime, 420)
        else FileSheet.draw(context, item.name, item.size, 420)
    }.getOrNull()?.let { if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it }

    private fun standing(c: Canvas, picture: Bitmap, at: Triple<Float, Float, Float>, w: Float) {
        val h = (w * picture.height / picture.width).coerceIn(118f, 190f)
        c.save()
        c.translate(at.first, at.second)
        c.rotate(at.third)
        val place = RectF(-w / 2, 0f, w / 2, h)
        c.drawRect(place, Paint().apply {
            color = Color.BLACK
            setShadowLayer(8f, 5f, 7f, Color.argb(107, 0, 0, 0))
        })
        c.drawBitmap(picture, middle(picture, w / h), place, Paint(Paint.FILTER_BITMAP_FLAG))
        c.restore()
    }

    private fun mouth(w: Float) = Path().apply {
        moveTo(-2f, MOUTH)
        cubicTo(w * .22f, MOUTH + DIP * 1.25f, w * .78f, MOUTH + DIP * 1.25f, w + 2, MOUTH)
    }

    private fun pocket(c: Canvas, w: Float, h: Float, dark: Boolean) {
        // The pocket's own shade on what stands in it.
        c.save()
        c.clipPath(mouth(w).apply {
            lineTo(w, MOUTH - 40)
            lineTo(0f, MOUTH - 40)
            close()
        })
        c.drawRect(0f, MOUTH - 40, w, MOUTH + 30, Paint().apply {
            shader = LinearGradient(0f, MOUTH - 22, 0f, MOUTH + DIP, Color.TRANSPARENT, Color.argb(128, 0, 0, 0), Shader.TileMode.CLAMP)
        })
        c.restore()
        val front = mouth(w).apply {
            lineTo(w + 2, h + 2)
            lineTo(-2f, h + 2)
            close()
        }
        c.drawPath(front, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = solid(cloth(dark)) })
        c.save()
        c.clipPath(front)
        val seam = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = if (dark) Color.argb(140, 255, 255, 255) else Color.argb(97, 255, 226, 150)
        }
        c.drawPath(mouth(w), seam)
        c.translate(0f, 9f)
        c.drawPath(mouth(w), seam.apply {
            strokeWidth = 1.6f
            color = solid(thread(dark))
            alpha = 120
            pathEffect = DashPathEffect(floatArrayOf(7f, 5f), 0f)
        })
        c.restore()
    }

    /** The number on a print that was chosen. Only its shape counts, not its colour. */
    fun numeral(n: Int): Bitmap = createBitmap(128, 128).also {
        val paint = type(70f, 800, 0xFFFFFF, -.03f).apply { textAlign = Paint.Align.CENTER }.fit(n.toString(), 106f)
        Canvas(it).drawText(n.toString(), 64f, 64 + paint.textSize * .35f, paint)
    }

    companion object {
        /** The paper around a picture, and how high the picture is. */
        const val BORDER = 9f
        const val PICTURE_H = 265f

        /** Where a folder opens, and how far its edge hangs through. */
        private const val MOUTH = 132f
        private const val DIP = 15f
    }
}
