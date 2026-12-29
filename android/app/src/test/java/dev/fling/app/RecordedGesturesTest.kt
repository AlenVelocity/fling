package dev.fling.app

import dev.fling.app.motion.Angles
import dev.fling.app.motion.DEGREE
import dev.fling.app.motion.MotionModel
import dev.fling.app.motion.Room
import dev.fling.app.motion.wrap
import dev.fling.app.net.PcDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Replays real sensor readings through the same code the phone runs.
 *
 * Both files were recorded on a Galaxy Z Fold 7 with FlingConfig.RECORD_TRACE
 * on (TraceRecorder.kt describes the format):
 *
 *  - real-flicks.csv: 21 seconds cut from the first recording. Ten wrist
 *    flicks in four runs, and some fidgeting. No yanks.
 *  - real-flicks-and-yanks.csv: 29 seconds of the second. Ten flicks, four
 *    yanks, four flicks.
 *
 * What each movement was follows from the readings alone. Throughout both
 * recordings the screen was at about -90 degrees. A flick is a burst of speed
 * toward there, out of a phone that stands upright. A yank is a burst the
 * other way, out of a level one.
 *
 * Until 0.2.1 the direction of the screen was taken from the last time the
 * phone had been still, also when it stood upright and pointed anywhere. That
 * read the first flick of the second recording as a yank, the last yank as a
 * flick and the flick after it as a yank, and this test had it that way too.
 *
 * To add a recording of your own, copy it off the phone, drop it in
 * src/test/resources and write a test like the ones below.
 */
class RecordedGesturesTest {

    /**
     * A recording, fed to the model. [turn] is how far the whole phone is
     * turned to the right in addition, in radians, at a moment in seconds: as
     * if whoever holds it had turned around.
     */
    private class Replay(
        resource: String,
        private val from: Double = 0.0,
        private val to: Double = 1e9,
        private val turn: ((Double) -> Float)? = null,
    ) {
        /** One letter per gesture, in order: F for a flick, P for a pull. */
        val sequence = StringBuilder()
        val times = mutableListOf<Double>()
        val flickStrengths = mutableListOf<Float>()
        val aims = mutableListOf<Angles?>()
        private var now = 0.0

        init {
            lateinit var model: MotionModel
            var begun: Angles? = null
            model = MotionModel(
                onFlick = { strength ->
                    sequence.append('F')
                    times += now
                    flickStrengths += strength
                    aims += begun
                },
                onPull = {
                    sequence.append('P')
                    times += now
                    aims += begun
                },
                onBegin = { begun = model.heldAim },
            )
            val stream = checkNotNull(javaClass.getResourceAsStream(resource)) { "missing $resource" }
            stream.bufferedReader().forEachLine { line ->
                val parts = line.split(',')
                val micros = parts[1].toLong()
                now = micros / 1_000_000.0
                if (now < from || now > to) return@forEachLine
                val values = FloatArray(parts.size - 2) { parts[it + 2].toFloat() }
                val millis = 1000 + micros / 1000
                when (parts[0]) {
                    "A" -> model.onAccel(values, millis)
                    // The turn is felt as well, about whatever is up.
                    "G" -> model.onGyro(if (turn == null) values else FloatArray(3) { values[it] + if (it == 2) (turn(now + .005) - turn(now)) / .005f else 0f })
                    "R" -> model.onRotation(turn?.let { turned(values, it(now)) } ?: values, millis)
                }
            }
        }

        /** The quaternion [q], turned to the right by [by] about the room's up. */
        private fun turned(q: FloatArray, by: Float): FloatArray {
            val z = sin(-by / 2)
            val w = cos(by / 2)
            return floatArrayOf(w * q[0] - z * q[1], w * q[1] + z * q[0], w * q[2] + z * q[3], w * q[3] - z * q[2])
        }
    }

    private val flicksAndYanks = "F".repeat(10) + "P".repeat(4) + "F".repeat(4)

    @Test
    fun `a session of real flicks and yanks is read gesture for gesture`() {
        val replay = Replay("/real-flicks-and-yanks.csv")
        assertEquals(flicksAndYanks, replay.sequence.toString())
    }

    @Test
    fun `real wrist flicks are all throws and none is a pull`() {
        val replay = Replay("/real-flicks.csv")
        assertEquals("FFFFFFFF", replay.sequence.toString())
        val expected = listOf(1.21, 13.69, 14.82, 39.90, 41.19, 44.95, 45.62, 46.17)
        expected.zip(replay.times).forEach { (want, got) -> assertEquals(want, got, 0.05) }
    }

    @Test
    fun `harder real flicks come out stronger`() {
        val replay = Replay("/real-flicks.csv")
        // The third throw (2.8 m/s) was a harder flick than the first (2.0 m/s).
        assertTrue(replay.flickStrengths.toString(), replay.flickStrengths[2] > replay.flickStrengths[0] + 0.3f)
        assertTrue(replay.flickStrengths.all { it in 0.05f..1f })
    }

    /** How far beside the screen a throw or a yank was aimed, in degrees. */
    private fun off(aim: Angles?) = abs(wrap(aim!!.yaw + 90 * DEGREE)) / DEGREE

    @Test
    fun `each throw is aimed where the phone was held out to`() {
        // The flick itself swings it upright and right round, which must not be used.
        for (resource in listOf("/real-flicks.csv", "/real-flicks-and-yanks.csv")) {
            val off = Replay(resource).aims.map { off(it) }.sorted()
            assertTrue("$resource $off", off[off.size / 2] < 15f)
            // The one furthest off was thrown with the phone turned 33 degrees
            // to the side, where it stayed for a second.
            assertTrue("$resource $off", off.last() < 36f)
        }
    }

    /** Which of two computers [aim] goes to, by the degrees they are at beside the screen of the recording. */
    private fun goesTo(aim: Angles?, vararg at: Float): Float {
        val screen = listOf(PcDisplay(0, 0, 0, 2560, 1440, 1.0, true))
        val room = Room().apply { place(at.associate { "$it" to Angles(wrap((it - 90) * DEGREE), 0f) }) }
        return room.pointsAt(aim!!, at.associate { "$it" to screen }, "${at.first()}")!!.toFloat()
    }

    /** Every recorded flick, with the whole phone turned by [degrees] just before it. Null for one that was not read. */
    private fun turnedBefore(degrees: Float): List<Angles?> = listOf("/real-flicks.csv", "/real-flicks-and-yanks.csv").flatMap { resource ->
        val whole = Replay(resource)
        whole.sequence.indices.filter { whole.sequence[it] == 'F' }.map { i ->
            val at = whole.times[i]
            // The turn takes a third of a second, and ends 0.45 before the flick is read: as its swing begins.
            val replay = Replay(resource, at - 3, at + .15, turn = { t ->
                val u = ((t - (at - .8)) / .35).coerceIn(0.0, 1.0).toFloat()
                degrees * DEGREE * u * u * (3 - 2 * u)
            })
            if (abs((replay.times.lastOrNull() ?: 0.0) - at) > .15) return@map null
            assertEquals("$resource $at turned $degrees", 'F', replay.sequence.last())
            replay.aims.last()
        }
    }

    @Test
    fun `turning and flicking in one motion goes to the computer that the phone was turned to`() {
        var all = 0
        val read = ArrayList<Pair<Float, Float>>()
        for (degrees in listOf(50f, -50f, 70f, -70f, 90f, -90f)) for (aim in turnedBefore(degrees)) {
            all++
            if (aim != null) read += degrees to goesTo(aim, 0f, degrees)
        }
        val lost = all - read.size
        val astray = read.count { (to, went) -> to != went }
        // 14 and 11 of 132. Not good enough to do it blindly, which the README
        // says too. 0.2.1 read a quarter of such flicks, and some of them as yanks.
        assertTrue("not read: $lost of $all", lost <= 14)
        assertTrue("to the wrong computer: $astray of $all", astray <= 11)
        // Those are the ones that were off to the side in the recording as well.
        val apart = read.count { (to, went) -> abs(to) > 60 && to != went }
        assertTrue("to the wrong computer, 70 degrees away or more: $apart", apart <= 4)
    }

    @Test
    fun `real flicks and yanks without a turn go to the computer they were made at`() {
        fun astray(resource: String, side: Float) = Replay(resource).aims.count { goesTo(it, 0f, side) != 0f }
        for (side in listOf(-70f, 70f)) for (resource in listOf("/real-flicks.csv", "/real-flicks-and-yanks.csv")) assertEquals(0, astray(resource, side))
        // Closer together, the one flick made with the phone held 33 degrees to the side does point at the other computer.
        assertEquals(listOf(0, 1), listOf(-50f, 50f).map { astray("/real-flicks.csv", it) })
        assertEquals(listOf(0, 0), listOf(-50f, 50f).map { astray("/real-flicks-and-yanks.csv", it) })
    }
}
