package dev.fling.app.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import dev.fling.app.R
import dev.fling.app.humanSize
import java.util.Locale

/** The colours a file's cloth is dyed in: the cloth, and what is printed on it. */
enum class Dye(val cloth: Int, val print: Int) {
    Tomato(0xFFCC3516.toInt(), 0xFFFFF3DC.toInt()),
    Cobalt(0xFF2C46C8.toInt(), 0xFFFFF3DC.toInt()),
    Ink(0xFF1A1209.toInt(), 0xFFFFD21F.toInt()),
    Cream(0xFFFFF6E2.toInt(), 0xFF1A1209.toInt()),
    Moss(0xFF12684A.toInt(), 0xFFFFE9A8.toInt()),
    Pink(0xFFFF5C93.toInt(), 0xFF1A1209.toInt()),
}

/** The same kind of file always has the same colour. */
fun dyeOf(name: String): Dye = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
    "pdf", "ppt", "pptx", "odp", "key", "epub" -> Dye.Tomato
    "xls", "xlsx", "ods", "csv", "numbers" -> Dye.Moss
    "doc", "docx", "odt", "rtf", "txt", "md", "pages" -> Dye.Cobalt
    "mp3", "m4a", "ogg", "opus", "wav", "flac", "aac", "mid" -> Dye.Pink
    "zip", "rar", "7z", "gz", "tar", "apk", "jar", "iso" -> Dye.Ink
    else -> Dye.Cream
}

/**
 * A file as it hangs small on a line: its ending as large as it fits, its name
 * and its size. The same drawing goes to the computer when it peeks out of a
 * folder.
 */
object FileSheet {
    const val WIDE = 268
    const val HIGH = 356
    private var face: Typeface? = null

    /** On the dark page plain ink could not be told from the wall. */
    fun cloth(dye: Dye, dark: Boolean): Int = if (dye == Dye.Ink && dark) 0xFF3D2D18.toInt() else dye.cloth

    /** Drawn so that its long side is [side] pixels. */
    fun draw(context: Context, name: String, size: Long, side: Int, dark: Boolean = false): Bitmap {
        val scale = side / HIGH.toFloat()
        val sheet = Bitmap.createBitmap((WIDE * scale).toInt(), side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.scale(scale, scale)
        val dye = dyeOf(name)
        canvas.drawColor(cloth(dye, dark))
        val font = synchronized(this) { face ?: context.resources.getFont(R.font.gabarito).also { face = it } }
        val ink = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = dye.print }

        fun set(weight: Int, height: Float, tight: Float) {
            ink.typeface = Typeface.create(font, weight, false)
            // The font has its weights in one file, and only draws them when told so.
            ink.fontVariationSettings = "'wght' $weight"
            ink.textSize = height
            ink.letterSpacing = tight
        }

        val room = WIDE - 34f
        val ending = extensionOf(name).uppercase(Locale.ROOT)
        set(800, 104f, -.03f)
        ink.measureText(ending).let { if (it > room) ink.textSize *= room / it }
        canvas.drawText(ending, 16f, 20 + ink.textSize * .74f, ink)

        set(700, 41f, -.02f)
        val title = if (extensionOf(name) == "File") name else name.substringBeforeLast('.')
        val lines = wrapped(title, 4) { ink.measureText(it) <= room }
        lines.forEachIndexed { i, line -> canvas.drawText(line, 17f, HIGH - 58f - (lines.size - 1 - i) * 41f, ink) }

        set(500, 31f, 0f)
        ink.alpha = 191
        canvas.drawText(humanSize(size), 18f, HIGH - 18f, ink)
        return sheet
    }
}

/**
 * Breaks [text] into at most [most] lines that fit, after a space, a dash or
 * an underscore where it can. Too much ends in an ellipsis.
 */
internal fun wrapped(text: String, most: Int, fits: (String) -> Boolean): List<String> {
    val lines = ArrayList<String>()
    for (word in text.split(Regex("(?<=[ _-])"))) {
        val joined = (lines.lastOrNull() ?: "") + word
        if (lines.isNotEmpty() && fits(joined.trimEnd())) {
            lines[lines.lastIndex] = joined
            continue
        }
        var rest = word
        while (rest.isNotEmpty() && !fits(rest.trimEnd())) {
            var cut = rest.length
            while (cut > 1 && !fits(rest.substring(0, cut))) cut = rest.offsetByCodePoints(cut, -1)
            // Not even one letter fits, or it would be cut in half.
            if (cut < 1) cut = rest.offsetByCodePoints(0, 1)
            if (cut == rest.length) break
            lines += rest.substring(0, cut)
            rest = rest.substring(cut)
        }
        if (rest.isNotEmpty()) lines += rest
    }
    if (lines.size <= most) return lines.map { it.trimEnd() }
    var end = lines[most - 1].trimEnd()
    while (end.isNotEmpty() && !fits("$end…")) end = end.substring(0, end.offsetByCodePoints(end.length, -1))
    return lines.take(most - 1).map { it.trimEnd() } + "$end…"
}
