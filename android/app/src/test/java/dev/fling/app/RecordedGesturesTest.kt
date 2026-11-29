package dev.fling.app

import dev.fling.app.motion.Angles
import dev.fling.app.motion.MotionModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Replays real sensor readings through the same code the phone runs.
 *
 * Both files were recorded on a Galaxy Z Fold 7 with FlingConfig.RECORD_TRACE
 * on (TraceRecorder.kt describes the format):
 *
 *  - real-flicks.csv: 21 seconds cut from the first recording. Ten wrist
 *    flicks in four runs, and some fidgeting. No yanks.
 *  - real-flicks-and-yanks.csv: 29 seconds of the second. A yank, a flick,
 *    a run of eight flicks, three yanks, then flicks and a yank mixed.
 *
 * What each movement was is read off its shape: a flick is a burst toward
 * the screen, a yank a burst toward you. Earlier detectors got these wrong
 * in three different ways; GestureDetector.kt tells the story.
 *
 * To add a recording of your own, copy it off the phone, drop it in
 * src/test/resources and write a test like the ones below.
 */
class RecordedGesturesTest {

    private class Replay(resource: String) {
        /** One letter per gesture, in order: F for a flick, P for a pull. */
        val sequence = StringBuilder()
        val flickTimes = mutableListOf<Double>()
        val flickStrengths = mutableListOf<Float>()
        val aims = mutableListOf<Angles?>()
        private var now = 0.0

        init {
            val model = MotionModel(
                onFlick = { strength, aimedAt ->
                    sequence.append('F')
                    flickTimes += now
                    flickStrengths += strength
                    aims += aimedAt
                },
                onPull = { sequence.append('P') },
            )
            val stream = checkNotNull(javaClass.getResourceAsStream(resource)) { "missing $resource" }
            stream.bufferedReader().forEachLine { line ->
                val parts = line.split(',')
                val micros = parts[1].toLong()
                now = micros / 1_000_000.0
                val values = FloatArray(parts.size - 2) { parts[it + 2].toFloat() }
                when (parts[0]) {
                    "A" -> model.onAccel(values, micros / 1000)
                    "G" -> model.onGyro(values)
                    "R" -> model.onRotation(values, micros / 1000)
                }
            }
        }
    }

    @Test
    fun `a session of real flicks and yanks is read gesture for gesture`() {
        val replay = Replay("/real-flicks-and-yanks.csv")
        //            yank, flick, eight flicks in a row, three yanks, flick, yank, three flicks
        assertEquals("P" + "F" + "FFFFFFFF" + "PPP" + "F" + "P" + "FFF", replay.sequence.toString())
    }

    @Test
    fun `real wrist flicks are all throws and none is a pull`() {
        val replay = Replay("/real-flicks.csv")
        assertEquals("FFFFFFF", replay.sequence.toString())
        val expected = listOf(1.21, 14.82, 39.90, 41.19, 44.95, 45.62, 46.17)
        expected.zip(replay.flickTimes).forEach { (want, got) -> assertEquals(want, got, 0.05) }
    }

    @Test
    fun `harder real flicks come out stronger`() {
        val replay = Replay("/real-flicks.csv")
        // The second throw (2.8 m/s) was a harder flick than the first (2.0 m/s).
        assertTrue(replay.flickStrengths.toString(), replay.flickStrengths[1] > replay.flickStrengths[0] + 0.3f)
        assertTrue(replay.flickStrengths.all { it in 0.1f..1f })
    }

    @Test
    fun `each throw is aimed where the phone was last held still`() {
        val replay = Replay("/real-flicks.csv")
        replay.aims.forEach { assertNotNull(it) }
        // The phone was held pointing a little above level before each flick.
        // The flick itself swings it far below that, which must not be used.
        replay.aims.forEach { aim ->
            val degrees = Math.toDegrees(aim!!.pitch.toDouble())
            assertTrue("aim pitch $degrees", degrees in -10.0..40.0)
        }
    }
}
