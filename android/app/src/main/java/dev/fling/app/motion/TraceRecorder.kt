package dev.fling.app.motion

import android.content.Context
import android.util.Log
import java.io.BufferedWriter
import java.io.File

/**
 * Writes every raw sensor reading to a file, so real flicks and yanks can be
 * studied on the PC and replayed through the detector in a test.
 *
 * Only used while [dev.fling.app.FlingConfig.RECORD_TRACE] is on. The file
 * is `files/trace.csv` inside the app's private folder. With the phone on
 * USB, copy it out with:
 *
 *     adb exec-out run-as dev.fling.app cat files/trace.csv > trace.csv
 *
 * One line per reading:
 *
 *     A,<time in microseconds>,x,y,z      linear acceleration, m/s²
 *     G,<time>,x,y,z                      gyroscope, rad/s
 *     R,<time>,x,y,z,w                    rotation vector (a quaternion)
 *     S,<time>,<screen rotation 0..3>     start of a session
 *
 * x is toward the phone's right edge, y toward its top edge, z out of the
 * screen. Time counts from when the phone was switched on.
 */
class TraceRecorder(context: Context) {
    private val file = File(context.filesDir, "trace.csv")
    private var out: BufferedWriter? = null
    private var lines = 0
    private val line = StringBuilder(96)

    /** Begins a session. The first one after the app starts empties the file. */
    fun start(screenRotation: Int, timeNanos: Long) {
        if (out != null) return
        val append = startedBefore
        startedBefore = true
        out = runCatching { java.io.FileWriter(file, append).buffered(64 * 1024) }
            .onFailure { Log.w("Fling", "cannot record a trace", it) }
            .getOrNull()
        line.setLength(0)
        line.append("S,").append(timeNanos / 1000).append(',').append(screenRotation).append('\n')
        put()
    }

    fun stop() {
        runCatching { out?.close() }
        out = null
    }

    /** Records one reading of [kind] ('A', 'G' or 'R') with its first [count] values. */
    fun record(kind: Char, timeNanos: Long, values: FloatArray, count: Int) {
        if (out == null) return
        line.setLength(0)
        line.append(kind).append(',').append(timeNanos / 1000)
        for (i in 0 until count) line.append(',').append(values[i])
        line.append('\n')
        put()
    }

    private fun put() {
        val writer = out ?: return
        // About ten minutes of readings. Past that the file would only grow.
        if (lines >= MAX_LINES) return
        runCatching {
            writer.append(line)
            lines++
            // Hand the data to the system twice a second, so a recording is
            // complete even if the app is closed abruptly.
            if (lines % 300 == 0) writer.flush()
        }
    }

    private companion object {
        const val MAX_LINES = 360_000

        /** True once this app process has opened the file, so later sessions add to it. */
        var startedBefore = false
    }
}
