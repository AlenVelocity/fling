package dev.fling.app

import dev.fling.app.motion.AimMapping
import dev.fling.app.motion.Angles
import dev.fling.app.motion.Calibration
import dev.fling.app.motion.CalibrationResult
import dev.fling.app.motion.DeskPoint
import dev.fling.app.motion.MotionModel
import dev.fling.app.motion.wrap
import dev.fling.app.net.PcDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What keeps a calibration from going stale: the compass anchor, the aim
 * taken from before a tap, and the mapping that can be stored and restored.
 */
class AimAnchorTest {

    private val degrees = (Math.PI / 180.0).toFloat()

    /** The earth's field at a desk in India, in the room: 38 µT north, 20 µT down. */
    private val field = floatArrayOf(0f, 38f, -20f)

    /**
     * A phone whose top edge points at [bearing] (clockwise from magnetic
     * north) and [pitch] above level, as the sensors would report it.
     * [gyroNorth] is where the gyroscope's own north happens to lie.
     */
    private class Pose(bearing: Float, pitch: Float, gyroNorth: Float, field: FloatArray) {
        val rotation: FloatArray
        val magnet: FloatArray

        init {
            // Rows: east, north, up. Columns: the phone's right edge, top edge, face.
            val real = matrixFor(bearing, pitch)
            rotation = quaternionOf(matrixFor(bearing - gyroNorth, pitch))
            // The field as the phone feels it: the room's field turned into
            // the phone's axes, which is the transpose at work.
            magnet = FloatArray(3) { column -> real[column] * field[0] + real[3 + column] * field[1] + real[6 + column] * field[2] }
        }

        companion object {
            fun matrixFor(bearing: Float, pitch: Float): FloatArray {
                val top = floatArrayOf(sin(bearing) * cos(pitch), cos(bearing) * cos(pitch), sin(pitch))
                val right = floatArrayOf(cos(bearing), -sin(bearing), 0f)
                val face = floatArrayOf(
                    right[1] * top[2] - right[2] * top[1],
                    right[2] * top[0] - right[0] * top[2],
                    right[0] * top[1] - right[1] * top[0],
                )
                return floatArrayOf(right[0], top[0], face[0], right[1], top[1], face[1], right[2], top[2], face[2])
            }

            /** The standard matrix-to-quaternion formula, as x, y, z, w. */
            fun quaternionOf(m: FloatArray): FloatArray {
                val trace = m[0] + m[4] + m[8]
                return if (trace > 0f) {
                    val s = sqrt(trace + 1f) * 2f
                    floatArrayOf((m[7] - m[5]) / s, (m[2] - m[6]) / s, (m[3] - m[1]) / s, s / 4f)
                } else if (m[0] > m[4] && m[0] > m[8]) {
                    val s = sqrt(1f + m[0] - m[4] - m[8]) * 2f
                    floatArrayOf(s / 4f, (m[1] + m[3]) / s, (m[2] + m[6]) / s, (m[7] - m[5]) / s)
                } else if (m[4] > m[8]) {
                    val s = sqrt(1f + m[4] - m[0] - m[8]) * 2f
                    floatArrayOf((m[1] + m[3]) / s, s / 4f, (m[5] + m[7]) / s, (m[2] - m[6]) / s)
                } else {
                    val s = sqrt(1f + m[8] - m[0] - m[4]) * 2f
                    floatArrayOf((m[2] + m[6]) / s, (m[5] + m[7]) / s, s / 4f, (m[3] - m[1]) / s)
                }
            }
        }
    }

    private fun model() = MotionModel(onFlick = { _, _ -> }, onPull = {})

    /** Feeds the sensors' view of a still phone for [ms], 200 rotation and 50 compass readings a second. */
    private fun MotionModel.hold(
        bearing: Float,
        pitch: Float,
        gyroNorth: Float,
        fromMs: Long,
        ms: Long,
        accuracy: Int = 3,
        field: FloatArray = this@AimAnchorTest.field,
    ): Long {
        val pose = Pose(bearing, pitch, gyroNorth, field)
        onGyro(floatArrayOf(0f, 0f, 0f))
        var t = fromMs
        while (t < fromMs + ms) {
            onRotation(pose.rotation, t)
            if (t % 20 == 0L) onMagneticField(pose.magnet, accuracy, t)
            t += 5
        }
        return t
    }

    @Test
    fun `yaw is measured from magnetic north, wherever the gyroscope's north lies`() {
        val model = model()
        // The gyroscope believes north is 73 degrees round to the right.
        model.hold(bearing = 40 * degrees, pitch = 25 * degrees, gyroNorth = 73 * degrees, fromMs = 1000, ms = 1000)
        assertTrue(model.anchored)
        assertEquals(40f, model.aim!!.yaw / degrees, 0.2f)
        assertEquals(25f, model.aim!!.pitch / degrees, 0.2f)
    }

    @Test
    fun `the aim means the same after the sensors have been off and on`() {
        // This is the app going to the background and coming back: the
        // gyroscope starts over with its north somewhere else.
        val model = model()
        model.hold(40 * degrees, 20 * degrees, gyroNorth = 10 * degrees, fromMs = 1000, ms = 800)
        val before = model.aim!!.yaw

        model.reset()
        assertFalse(model.anchored)
        model.hold(40 * degrees, 20 * degrees, gyroNorth = -125 * degrees, fromMs = 60_000, ms = 800)
        assertTrue(model.anchored)
        assertEquals(before / degrees, model.aim!!.yaw / degrees, 0.2f)
    }

    @Test
    fun `the anchor is told about once, with how far yaw jumped`() {
        val model = model()
        val shifts = ArrayList<Float>()
        model.onAnchored = { shifts += it }
        model.hold(0f, 0f, gyroNorth = 30 * degrees, fromMs = 1000, ms = 2000)
        assertEquals(1, shifts.size)
        // The gyroscope read -30 degrees for a phone pointing north.
        assertEquals(30f, shifts[0] / degrees, 0.2f)
    }

    @Test
    fun `the anchor waits until the sensors have settled`() {
        // For the first half second after switching on, the gyroscope's
        // north is still sliding into place, ten degrees every 100 ms.
        val model = model()
        var t = 1000L
        for (step in 0 until 5) {
            t = model.hold(40 * degrees, 20 * degrees, gyroNorth = (50 - step * 10) * degrees, fromMs = t, ms = 100)
        }
        assertFalse("anchored on readings that disagreed", model.anchored)
        model.hold(40 * degrees, 20 * degrees, gyroNorth = 0f, fromMs = t, ms = 800)
        assertTrue(model.anchored)
        assertEquals(40f, model.aim!!.yaw / degrees, 0.3f)
    }

    @Test
    fun `a gyroscope that keeps sliding after the anchor is set is kept up with`() {
        // Seen on the Android emulator: for some seconds after switch-on the
        // gyroscope's north moves at ten degrees a second, smoothly enough
        // to pass for settled.
        val model = model()
        var t = model.hold(40 * degrees, 20 * degrees, gyroNorth = 80 * degrees, fromMs = 1000, ms = 400)
        assertTrue(model.anchored)
        var worst = 0f
        for (step in 1..80) {
            t = model.hold(40 * degrees, 20 * degrees, gyroNorth = (80 - step) * degrees, fromMs = t, ms = 100)
            worst = maxOf(worst, abs(wrap(model.aim!!.yaw - 40 * degrees)) / degrees)
        }
        assertTrue("worst error $worst degrees", worst < 6f)
        // What is left once it stops is under the three degrees that count
        // as a large gap, and goes at the ordinary, slower pace.
        model.hold(40 * degrees, 20 * degrees, gyroNorth = 0f, fromMs = t, ms = 15_000)
        assertEquals(40f, model.aim!!.yaw / degrees, 1f)
    }

    @Test
    fun `a holding phone does not drift with the gyroscope`() {
        val model = model()
        var t = model.hold(40 * degrees, 20 * degrees, gyroNorth = 0f, fromMs = 1000, ms = 1000)
        // Ten minutes in which the gyroscope's north creeps two degrees a
        // minute, twice what a phone normally does.
        var worst = 0f
        for (second in 1..600) {
            val crept = second * (2f / 60f) * degrees
            t = model.hold(40 * degrees, 20 * degrees, gyroNorth = crept, fromMs = t, ms = 1000)
            worst = maxOf(worst, abs(wrap(model.aim!!.yaw - 40 * degrees)) / degrees)
        }
        // Without the anchor this would be 20 degrees by the end.
        assertTrue("worst error $worst degrees", worst < 1.2f)
    }

    @Test
    fun `a compass that cannot be believed is left out`() {
        // Android says the compass needs recalibrating.
        val unsure = model()
        unsure.hold(40 * degrees, 20 * degrees, gyroNorth = 73 * degrees, fromMs = 1000, ms = 1500, accuracy = 1)
        assertFalse(unsure.anchored)
        // The aim still works, measured from the gyroscope's own north.
        assertEquals(40f - 73f, unsure.aim!!.yaw / degrees, 0.2f)

        // A speaker magnet a hand's width away: four times the earth's field.
        val nearMagnet = model()
        nearMagnet.hold(40 * degrees, 20 * degrees, 73 * degrees, 1000, 1500, field = floatArrayOf(120f, 90f, -60f))
        assertFalse(nearMagnet.anchored)
    }

    @Test
    fun `a burst of bad compass readings barely moves the aim`() {
        val model = model()
        var t = model.hold(40 * degrees, 20 * degrees, gyroNorth = 0f, fromMs = 1000, ms = 120_000)
        // Two seconds beside something that bends the compass 25 degrees
        // without changing the field's strength enough to give it away.
        val bent = floatArrayOf(38f * sin(25 * degrees), 38f * cos(25 * degrees), -20f)
        t = model.hold(40 * degrees, 20 * degrees, 0f, t, 2000, field = bent)
        assertEquals(40f, model.aim!!.yaw / degrees, 2f)
        model.hold(40 * degrees, 20 * degrees, 0f, t, 60_000)
        assertEquals(40f, model.aim!!.yaw / degrees, 0.5f)
    }

    @Test
    fun `while frozen the anchor stands still`() {
        val model = model()
        var t = model.hold(40 * degrees, 20 * degrees, gyroNorth = 0f, fromMs = 1000, ms = 2000)
        val offset = model.yawOffset
        model.anchorFrozen = true
        val bent = floatArrayOf(38f * sin(25 * degrees), 38f * cos(25 * degrees), -20f)
        t = model.hold(40 * degrees, 20 * degrees, 0f, t, 5000, field = bent)
        assertEquals(offset, model.yawOffset, 1e-6f)
        model.anchorFrozen = false
        model.hold(40 * degrees, 20 * degrees, 0f, t, 3000, field = bent)
        assertTrue(model.yawOffset != offset)
    }

    @Test
    fun `a calibration tap is measured from before the tap knocked the phone`() {
        val model = model()
        var t = model.hold(40 * degrees, 20 * degrees, gyroNorth = 0f, fromMs = 1000, ms = 1500)
        // The finger landing tips the phone down six degrees for 80 ms.
        t = model.hold(41 * degrees, 14 * degrees, 0f, t, 80)
        assertTrue("the aim itself has moved", model.aim!!.pitch / degrees < 17f)
        val steady = model.aimBeforeTap()!!
        assertEquals(40f, steady.yaw / degrees, 0.3f)
        assertEquals(20f, steady.pitch / degrees, 0.3f)
    }

    // ---- the mapping ----------------------------------------------------------

    private val portrait = PcDisplay(0, -1440, -469, 1440, 2560, 1.0, false)
    private val landscape = PcDisplay(1, 0, 0, 2560, 1440, 1.0, true)

    private fun solved(vararg samples: Pair<PcDisplay, Angles>) =
        (Calibration.solve(samples.toList()) as CalibrationResult.Ok).mapping

    @Test
    fun `every spot pointed at comes back exactly, even when the monitors are not where Windows draws them`() {
        // Windows says the two middles are 91 px apart in height. On this
        // desk the portrait monitor really stands four degrees higher.
        val atPortrait = Angles(yaw = 1.00f, pitch = 0.10f + 4 * degrees)
        val atLandscape = Angles(yaw = 1.60f, pitch = 0.10f)
        val mapping = solved(portrait to atPortrait, landscape to atLandscape)

        assertNear(DeskPoint(portrait.centerX, portrait.centerY), mapping.toDesk(atPortrait))
        assertNear(DeskPoint(landscape.centerX, landscape.centerY), mapping.toDesk(atLandscape))
        assertTrue("it took a slant to do that", abs(mapping.slantY) > 50f)
        // Tipping the phone up still moves the aim straight up.
        val higher = mapping.toDesk(Angles(1.60f, 0.20f))
        assertEquals(landscape.centerX, higher.x, 0.5f)
        assertTrue(higher.y < landscape.centerY)
    }

    @Test
    fun `a wild difference in height is not turned into a slant`() {
        // A slip: the phone pointed at the ceiling for one of the taps.
        val mapping = solved(portrait to Angles(1.00f, 0.90f), landscape to Angles(1.60f, 0.10f))
        assertEquals(0f, mapping.slantY, 0f)
    }

    @Test
    fun `a mapping survives being stored and restored`() {
        val mapping = solved(portrait to Angles(1.00f, 0.17f), landscape to Angles(1.60f, 0.10f))
        val restored = AimMapping.restore(mapping.store())
        assertNotNull(restored)
        val aim = Angles(1.37f, 0.02f)
        assertNear(mapping.toDesk(aim), restored!!.toDesk(aim))

        assertNull(AimMapping.restore(null))
        assertNull(AimMapping.restore("1,2,3"))
        assertNull(AimMapping.restore("a,b,c,d,e,f,g,h"))
        assertNull(AimMapping.restore("0,0,0,0,0,-5,0,0"))
    }

    @Test
    fun `a mapping made before the anchor is moved along with it`() {
        val mapping = solved(portrait to Angles(1.00f, 0.17f), landscape to Angles(1.60f, 0.10f))
        // Every yaw is now 0.7 rad larger than when the taps were made.
        val moved = mapping.shifted(0.7f)
        assertNear(mapping.toDesk(Angles(1.30f, 0.12f)), moved.toDesk(Angles(2.00f, 0.12f)))
    }

    private fun assertNear(expected: DeskPoint, actual: DeskPoint) {
        assertEquals(expected.x, actual.x, 1.5f)
        assertEquals(expected.y, actual.y, 1.5f)
    }
}
