package dev.fling.app.library

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The average colour of every picture that has been seen, so that cloth can
 * hang in it before the picture is there. Kept in a file, 12 bytes for each.
 */
class Tones(private val file: File) {
    private val known = ConcurrentHashMap<Long, Int>()
    private var out: DataOutputStream? = null

    /** Reads what is known from before. Not on the main thread. */
    @Synchronized
    fun load() {
        if (out != null) return
        try {
            if (file.exists()) DataInputStream(file.inputStream().buffered()).use {
                try {
                    while (known.size < MOST) known.putIfAbsent(it.readLong(), it.readInt())
                } catch (_: EOFException) {
                }
            }
            // One written in the middle of the app's end would put all after it out of step.
            out = DataOutputStream(file.outputStream().buffered()).also { to ->
                for ((key, tone) in known) {
                    to.writeLong(key)
                    to.writeInt(tone)
                }
                to.flush()
            }
        } catch (e: Exception) {
            Log.w("Fling", "Could not read the colours", e)
        }
    }

    /** 0xRRGGBB, or null when it has never been seen. */
    fun of(item: Item): Int? = known[idOf(item)]

    fun has(item: Item) = known.containsKey(idOf(item))

    @Synchronized
    fun put(item: Item, tone: Int) {
        val id = idOf(item)
        if (known.put(id, tone) != null) return
        try {
            out?.run {
                writeLong(id)
                writeInt(tone)
                if (known.size % 32 == 0) flush()
            }
        } catch (_: Exception) {
            // It is known until the app ends, which is good enough.
        }
    }

    private fun idOf(item: Item): Long {
        var h = 1125899906842597L
        for (c in item.key) h = 31 * h + c.code
        return 31 * h + item.time
    }

    companion object {
        private const val MOST = 100_000

        fun average(of: Bitmap): Int {
            val small = Bitmap.createScaledBitmap(of, 8, 8, true)
            var r = 0
            var g = 0
            var b = 0
            for (y in 0 until 8) for (x in 0 until 8) small.getPixel(x, y).let {
                r += Color.red(it)
                g += Color.green(it)
                b += Color.blue(it)
            }
            return (r / 64 shl 16) or (g / 64 shl 8) or (b / 64)
        }
    }
}
