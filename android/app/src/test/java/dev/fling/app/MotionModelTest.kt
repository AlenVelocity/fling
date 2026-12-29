package dev.fling.app

import dev.fling.app.motion.Angles
import dev.fling.app.motion.DEGREE
import dev.fling.app.motion.MotionModel
import dev.fling.app.motion.wrap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Where the phone points, worked out from made-up sensor readings. RecordedGesturesTest has real ones. */
class MotionModelTest {
    private fun model() = MotionModel(onFlick = {}, onPull = {})

    /**
     * What the sensor says for a phone whose top edge points [yaw] degrees to
     * the right and [pitch] up. [roll] is how far it is then turned to the
     * left about its own face, as for watching a film.
     */
    private fun pose(yaw: Float, pitch: Float, roll: Float = 0f): FloatArray {
        val y = yaw * DEGREE
        val p = pitch * DEGREE
        val top = floatArrayOf(sin(y) * cos(p), cos(y) * cos(p), sin(p))
        val right = floatArrayOf(cos(y), -sin(y), 0f)
        val face = cross(right, top)
        val c = cos(roll * DEGREE)
        val s = sin(roll * DEGREE)
        val newRight = FloatArray(3) { c * right[it] + s * top[it] }
        val newTop = FloatArray(3) { c * top[it] - s * right[it] }
        return quaternion(newRight, newTop, face)
    }

    private fun cross(a: FloatArray, b: FloatArray) =
        floatArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])

    /** The rotation that takes the phone's axes to these three, as x, y, z, w. */
    private fun quaternion(right: FloatArray, top: FloatArray, face: FloatArray): FloatArray {
        val w = sqrt((1 + right[0] + top[1] + face[2]).coerceAtLeast(0f)) / 2
        val x = sqrt((1 + right[0] - top[1] - face[2]).coerceAtLeast(0f)) / 2
        val y = sqrt((1 - right[0] + top[1] - face[2]).coerceAtLeast(0f)) / 2
        val z = sqrt((1 - right[0] - top[1] + face[2]).coerceAtLeast(0f)) / 2
        fun signed(size: Float, like: Float) = if (like < 0) -size else size
        return floatArrayOf(signed(x, top[2] - face[1]), signed(y, face[0] - right[2]), signed(z, right[1] - top[0]), w)
    }

    /** Holds the phone like that from one moment to another, at 200 readings a second. */
    private fun MotionModel.hold(pose: FloatArray, from: Long, to: Long, turning: Float = 0f, push: Float = 0f) {
        for (t in from until to step 5) {
            onGyro(floatArrayOf(turning, 0f, 0f))
            onAccel(floatArrayOf(0f, 0f, push), t)
            onRotation(pose, t)
        }
    }

    private fun assertPoints(yaw: Float, pitch: Float, at: Angles?, within: Float = 0.2f) {
        assertNotNull(at)
        assertTrue("$yaw, $pitch but ${at!!.yaw / DEGREE}, ${at.pitch / DEGREE}", abs(wrap(at.yaw - yaw * DEGREE)) / DEGREE < within && abs(at.pitch / DEGREE - pitch) < within)
    }

    @Test
    fun `the top edge says where the phone points`() {
        for (yaw in listOf(-120f, -30f, 0f, 45f, 100f)) for (pitch in listOf(-30f, 0f, 25f)) {
            val model = model().apply { hold(pose(yaw, pitch), 1000, 1500) }
            assertPoints(yaw, pitch, model.aim)
            assertPoints(yaw, pitch, model.heldAim)
        }
    }

    @Test
    fun `held sideways, the edge that is up on the screen says it`() {
        // Turned to the left, its right edge is on top, and the other way round.
        for ((rotation, roll) in listOf(1 to 90f, 3 to -90f)) {
            val model = model().apply { screenRotation = rotation; hold(pose(40f, 10f, roll), 1000, 1500) }
            assertPoints(40f, 10f, model.aim)
        }
    }

    @Test
    fun `a phone that swings upright still points where it was held out to`() {
        val model = model()
        model.hold(pose(30f, 5f), 1000, 1500)
        // Upright and leaning over the back of the hand, which is the start of
        // a flick: its top edge points behind whoever holds it.
        model.hold(pose(-150f, 75f), 1500, 1600, turning = 6f, push = 12f)
        assertPoints(30f, 5f, model.heldAim)
        // And it does not when it is turned level.
        model.hold(pose(80f, 5f), 1600, 1700, turning = 6f)
        assertPoints(80f, 5f, model.heldAim)
    }

    @Test
    fun `a flick and a yank are for where the phone pointed as they began`() {
        for (way in listOf(1f, -1f)) {
            var begun: Angles? = null
            var done = 0
            lateinit var model: MotionModel
            model = MotionModel(onFlick = { done++ }, onPull = { done-- }, onBegin = { begun = model.heldAim })
            model.hold(pose(0f, 5f), 1000, 1500)
            // Toward the first computer, and on to one 60 degrees beside it before it is known what that was.
            var t = 1500L
            while (t < 2200) {
                val yaw = ((t - 1610) * .4f).coerceIn(0f, 60f)
                model.onAccel(floatArrayOf(0f, if (t < 1600) 22f * way else 0f, 0f), t)
                model.onRotation(pose(yaw, 5f), t)
                t += 5
            }
            assertEquals(way.toInt(), done)
            assertPoints(0f, 5f, begun)
            assertPoints(60f, 5f, model.heldAim)
        }
    }

    @Test
    fun `held up for reading it faces somewhere too, unless it leans to one side`() {
        val model = model()
        model.hold(pose(30f, 50f), 1000, 1500)
        assertPoints(30f, 50f, model.heldAim)
        model.hold(pose(70f, 58f, roll = 30f), 1500, 2000)
        assertPoints(30f, 50f, model.heldAim)
    }

    @Test
    fun `a tap on the screen does not move where the phone pointed`() {
        val model = model()
        model.hold(pose(30f, 5f), 1000, 2000)
        // The finger knocks it to the side for the last tenth of a second.
        model.hold(pose(38f, -4f), 2000, 2100, turning = 2f)
        assertPoints(30f, 5f, model.aimBeforeTap(), within = 0.5f)
        assertTrue(abs(model.aim!!.yaw / DEGREE - 30) > 5)
    }

    @Test
    fun `when the readings stop for a while, every direction is forgotten`() {
        var lost = 0
        val model = model().apply { onLost = { lost++ } }
        model.hold(pose(30f, 5f), 1000, 2000)
        // A stutter is nothing.
        model.hold(pose(31f, 5f), 2600, 3000)
        assertEquals(0, lost)
        // Then the phone lay in a pocket, and its gyroscope starts from a new north.
        model.hold(pose(-100f, 5f), 9000, 9005)
        assertEquals(1, lost)
        assertPoints(-100f, 5f, model.aim)
        assertPoints(-100f, 5f, model.heldAim)
        model.reset()
        assertEquals(2, lost)
        assertNull(model.aim)
        assertNull(model.heldAim)
    }
}
