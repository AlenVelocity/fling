package dev.fling.app.motion

import android.content.Context
import android.util.Log
import java.io.File
import java.util.concurrent.Executors

/**
 * A small diary of the aim, for working out why it misbehaves.
 *
 * Feel is a poor witness: "the dot was off" could be the gyroscope
 * drifting, the compass being bent by a speaker, a calibration tap that
 * jolted the phone, or the monitors having moved. Each leaves a different
 * mark here, so the file answers the question without anyone having to run
 * an experiment.
 *
 * Only written while [dev.fling.app.FlingConfig.RECORD_AIM_LOG] is on. The
 * file is `files/aim-log.csv` in the app's private folder; copy it out with
 * the phone on USB:
 *
 *     adb exec-out run-as dev.fling.app cat files/aim-log.csv > aim-log.csv
 *
 * Every line starts with a letter and the time in milliseconds since 1970:
 *
 *     S,<time>,start|stop                 the sensors were switched on or off
 *     T,<time>,<aim>                      once a second while they are on
 *     A,<time>,<shift in degrees>         the compass anchor was measured
 *     C,<time>,<display>,<aim>,<miss x>,<miss y>,<computer>
 *                                         a calibration tap. The miss is how
 *                                         far, in pixels, the calibration in
 *                                         use until then put this tap from
 *                                         the middle of the display: the
 *                                         error that had built up. Empty
 *                                         when there was no calibration.
 *     K,<time>,<what happened>,...        a calibration finished, was
 *                                         restored, or was dropped. The
 *                                         computer's name is among the
 *                                         fields that follow.
 *
 * `<aim>` is eight numbers: yaw and pitch in degrees as used for aiming,
 * the yaw by the compass alone, the offset between gyroscope and compass,
 * 1 if the anchor is set, 1 if the compass is believed right now, the
 * magnetometer's accuracy (0 to 3, -1 unknown) and the field strength in
 * microtesla. While all is well the first and third stay within a few
 * degrees of each other.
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
