package dev.fling.app.motion

import android.content.Context
import android.util.Log
import java.io.File
import java.util.concurrent.Executors

/**
 * A small diary of the aim, for working out why it misbehaves.
 *
 * Feel is a poor witness: "it went to the wrong computer" could be the
 * gyroscope having crept, a first look at the wrong computer after opening the
 * app, or a flick read a moment too late. Each leaves a different mark here, so
 * the file answers the question without anyone having to run an experiment.
 *
 * Only written while [dev.fling.app.FlingConfig.RECORD_AIM_LOG] is on. The
 * file is `files/aim-log.csv` in the app's private folder. Android only lets it
 * be copied out of a debug build, with the phone on USB:
 *
 *     adb exec-out run-as dev.fling.app cat files/aim-log.csv > aim-log.csv
 *
 * Every line starts with a letter and the time in milliseconds since 1970.
 * `<aim>` is yaw and pitch in degrees, as the gyroscope has them.
 *
 *     S,<time>,start|lost                 the sensors came on, or what was known
 *                                         of the room was lost with them
 *     T,<time>,<aim>,<sure>,<computer>    once a second: 1 when the phone knows
 *                                         the room, and where things go
 *     N,<time>,<computer>                 chosen by its name
 *     L,<time>,<aim>,<computer>           the first thing pointed at was taken
 *                                         for this one
 *     W,<time>,<aim>,<computer>           the phone was turned to this one
 *     F,<time>,<aim>,<computer>,<force>   a flick, and who it was for
 *     G,<time>,<what>,<aim>,<computer>    a grab: start, over (it went on to
 *                                         another computer), take or leave
 *     D,<time>,<degrees>,<computer>       made up for after a grab: the
 *                                         gyroscope's drift is in these
 *     P,<time>,<aim>,<computer>           a tap on the page for aiming
 */
class AimLog(context: Context) {
    private val file = File(context.filesDir, "aim-log.csv")
    private val older = File(context.filesDir, "aim-log.old.csv")

    /** Writing happens off the main thread; the order of lines is kept. */
    private val writer = Executors.newSingleThreadExecutor()

    fun write(kind: Char, vararg fields: Any?) {
        val line = buildString {
            append(kind).append(',').append(System.currentTimeMillis())
            for (field in fields) append(',').append(field ?: "")
            append('\n')
        }
        writer.execute {
            runCatching {
                // Keep the newest 1.5 MB and one older file of the same size.
                if (file.length() > MAX_BYTES) {
                    older.delete()
                    file.renameTo(older)
                }
                file.appendText(line)
            }.onFailure { Log.w("Fling", "cannot write the aim log", it) }
        }
    }

    private companion object {
        const val MAX_BYTES = 1_500_000L
    }
}
