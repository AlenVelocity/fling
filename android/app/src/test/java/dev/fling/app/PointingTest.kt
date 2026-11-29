package dev.fling.app

import dev.fling.app.motion.AimMapping
import dev.fling.app.motion.Angles
import dev.fling.app.motion.Calibration
import dev.fling.app.motion.CalibrationResult
import dev.fling.app.motion.DeskPoint
import dev.fling.app.motion.Pointing
import dev.fling.app.net.PcDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

/**
 * Choosing between computers by pointing: a PC with two monitors on the
 * desk, and a laptop standing in front of them, lower down.
 */
class PointingTest {
    private fun deg(d: Float) = (d * PI / 180.0).toFloat()

    private val pcScreens = listOf(
        PcDisplay(0, -1440, -449, 1440, 2560, 1.0, false),
        PcDisplay(1, 0, 0, 2560, 1440, 1.0, true),
    )
    private val laptopScreen = listOf(PcDisplay(0, 0, 0, 3024, 1964, 2.0, true))

    /** The PC's monitors: the left one 25 degrees to the left, the right one 10 to the right. */
    private val pc: AimMapping = solve(
        pcScreens[0] to Angles(deg(-25f), deg(4f)),
        pcScreens[1] to Angles(deg(10f), deg(2f)),
    )

    /** The laptop: straight ahead, 25 degrees below the monitors. */
    private val laptop: AimMapping = solve(laptopScreen[0] to Angles(deg(0f), deg(-23f)))

    private fun solve(vararg samples: Pair<PcDisplay, Angles>): AimMapping =
        (Calibration.solve(samples.toList()) as CalibrationResult.Ok).mapping

    /** How far off each computer the phone points, the way the app works it out. */
    private fun offBy(aim: Angles): List<Float?> = listOf(
        Pointing.offBy(pc.toDesk(aim), pcScreens, pc.pixelsPerRadian),
        Pointing.offBy(laptop.toDesk(aim), laptopScreen, laptop.pixelsPerRadian),
    )

    @Test
    fun `a point on a screen is not off the desk at all`() {
        assertEquals(0f, Pointing.offBy(DeskPoint(100f, 100f), pcScreens, 3000f), 0f)
        // 300 pixels right of the right-hand monitor, at 3000 pixels a radian.
        assertEquals(0.1f, Pointing.offBy(DeskPoint(2859f, 700f), pcScreens, 3000f), 0.001f)
        // The corner above the landscape monitor belongs to neither screen.
        assertTrue(Pointing.offBy(DeskPoint(1000f, -300f), pcScreens, 3000f) > 0f)
    }

    @Test
    fun `pointing at a computer's screen picks that computer`() {
        assertEquals(0, Pointing.choose(offBy(Angles(deg(10f), deg(2f))), null))
        assertEquals(0, Pointing.choose(offBy(Angles(deg(-25f), deg(4f))), null))
        assertEquals(1, Pointing.choose(offBy(Angles(deg(0f), deg(-23f))), null))
    }

    @Test
    fun `swinging from one computer to the other changes the pick`() {
        var picked: Int? = null
        // From the middle of the right-hand monitor down to the laptop.
        val picks = (0..25).map { step ->
            picked = Pointing.choose(offBy(Angles(deg(10f - step * 0.4f), deg(2f - step))), picked)
            picked
        }
        assertEquals(0, picks.first())
        assertEquals(1, picks.last())
        // It changes over once, not back and forth.
        assertEquals(1, picks.zipWithNext().count { (a, b) -> a != b })
    }

    @Test
    fun `a hand that wavers on the line between two computers does not flip the pick`() {
        // Find the pitch at which both are equally far off, straight ahead.
        var boundary = 0f
        var smallest = Float.MAX_VALUE
        for (tenth in -230..20) {
            val off = offBy(Angles(deg(5f), deg(tenth / 10f)))
            val gap = kotlin.math.abs(off[0]!! - off[1]!!)
            if (gap < smallest) {
                smallest = gap
                boundary = tenth / 10f
            }
        }
        var picked: Int? = 0
        for (i in 0 until 200) {
            val wobble = if (i % 2 == 0) 0.6f else -0.6f
            picked = Pointing.choose(offBy(Angles(deg(5f), deg(boundary + wobble))), picked)
            assertEquals(0, picked)
        }
    }

    @Test
    fun `pointing at nothing in particular leaves the pick alone`() {
        val ceiling = offBy(Angles(deg(0f), deg(80f)))
        assertEquals(1, Pointing.choose(ceiling, 1))
        assertEquals(0, Pointing.choose(ceiling, 0))
        assertNull(Pointing.choose(ceiling, null))
    }

    @Test
    fun `a computer that is not calibrated is never picked by pointing`() {
        // Pointing right at where the laptop is, but only the PC is calibrated.
        val aim = Angles(deg(0f), deg(-23f))
        val onlyPc = listOf(offBy(aim)[0], null)
        assertEquals(0, Pointing.choose(onlyPc, null))
        // And a pick that has lost its calibration is forgotten.
        assertEquals(0, Pointing.choose(onlyPc, 1))
        assertNull(Pointing.choose(listOf(null, null), 1))
    }
}
