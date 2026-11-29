package dev.fling.app

import dev.fling.app.motion.Angles
import dev.fling.app.motion.Calibration
import dev.fling.app.motion.CalibrationResult
import dev.fling.app.motion.DeskPoint
import dev.fling.app.motion.isNearDesk
import dev.fling.app.motion.wrap
import dev.fling.app.net.PcDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class CalibrationTest {
    // The desk this app was written for: a portrait monitor on the left of a
    // landscape one, both 2560 x 1440 panels.
    private val portrait = PcDisplay(id = 0, x = -1440, y = -449, width = 1440, height = 2560, scale = 1.0, primary = false)
    private val landscape = PcDisplay(id = 1, x = 0, y = 0, width = 2560, height = 1440, scale = 1.0, primary = true)

    private fun solved(vararg samples: Pair<PcDisplay, Angles>) =
        (Calibration.solve(samples.toList()) as CalibrationResult.Ok).mapping

    @Test
    fun `pointing at a calibrated spot gives that spot back`() {
        // The two middles are 2000 px apart sideways and 111 px apart in
        // height. Here that is 0.6 rad of yaw, so 3333 px per radian, and
        // 0.0333 rad of pitch.
        val atPortrait = Angles(yaw = 1.00f, pitch = 0.1000f)
        val atLandscape = Angles(yaw = 1.60f, pitch = 0.1333f)
        val mapping = solved(portrait to atPortrait, landscape to atLandscape)

        assertEquals(3333f, mapping.pixelsPerRadian, 2f)
        assertNear(DeskPoint(-720f, 831f), mapping.toDesk(atPortrait))
        assertNear(DeskPoint(1280f, 720f), mapping.toDesk(atLandscape))
    }

    @Test
    fun `turning right moves the aim right and tilting up moves it up`() {
        val mapping = solved(portrait to Angles(1.00f, 0.1000f), landscape to Angles(1.60f, 0.1333f))
        val start = mapping.toDesk(Angles(1.30f, 0.10f))
        val turnedRight = mapping.toDesk(Angles(1.40f, 0.10f))
        val tiltedUp = mapping.toDesk(Angles(1.30f, 0.20f))
        assertTrue(turnedRight.x > start.x)
        assertEquals(start.y, turnedRight.y, 0.5f)
        assertTrue("up on the desk is a smaller y", tiltedUp.y < start.y)
        assertEquals(start.x, tiltedUp.x, 0.5f)
    }

    @Test
    fun `yaw that wraps past 180 degrees between the screens still works`() {
        // 0.6 rad apart again, but straddling the point where yaw jumps
        // from +pi to -pi.
        val before = PI.toFloat() - 0.2f
        val after = -PI.toFloat() + 0.4f
        val mapping = solved(portrait to Angles(before, 0.1000f), landscape to Angles(after, 0.1333f))
        assertEquals(3333f, mapping.pixelsPerRadian, 2f)
        // Halfway between them is the wrap point itself.
        val halfway = mapping.toDesk(Angles(PI.toFloat() + 0.1f, 0.11665f))
        assertEquals(280f, halfway.x, 3f)
    }

    @Test
    fun `screens stacked above each other are told apart by pitch`() {
        val top = PcDisplay(0, 0, -1440, 2560, 1440, 1.0, false)
        val bottom = PcDisplay(1, 0, 0, 2560, 1440, 1.0, true)
        val mapping = solved(top to Angles(0.5f, 0.50f), bottom to Angles(0.5f, 0.10f))
        assertEquals(3600f, mapping.pixelsPerRadian, 2f)
        assertNear(DeskPoint(1280f, -720f), mapping.toDesk(Angles(0.5f, 0.50f)))
    }

    @Test
    fun `one screen uses the assumed field of view`() {
        val mapping = solved(landscape to Angles(0.3f, 0.2f))
        // 2560 px over 40 degrees.
        assertEquals(2560f / (40f * PI.toFloat() / 180f), mapping.pixelsPerRadian, 1f)
        assertNear(DeskPoint(1280f, 720f), mapping.toDesk(Angles(0.3f, 0.2f)))
    }

    @Test
    fun `three screens are fitted with a best line`() {
        val left = PcDisplay(0, -2560, 0, 2560, 1440, 1.0, false)
        val right = PcDisplay(2, 2560, 0, 2560, 1440, 1.0, false)
        // A shaky hand: the middle sample is a little off the line.
        val mapping = solved(
            left to Angles(0.00f, 0.1f),
            landscape to Angles(0.52f, 0.1f),
            right to Angles(1.00f, 0.1f),
        )
        assertEquals(5120f, mapping.pixelsPerRadian, 60f)
    }

    @Test
    fun `pointing at the same spot twice is refused`() {
        val result = Calibration.solve(listOf(portrait to Angles(1.0f, 0.1f), landscape to Angles(1.01f, 0.1f)))
        assertTrue(result is CalibrationResult.Failed)
    }

    @Test
    fun `pointing at the screens in the wrong order is refused`() {
        // The left screen sampled to the right of the right one.
        val result = Calibration.solve(listOf(portrait to Angles(1.6f, 0.1f), landscape to Angles(1.0f, 0.1f)))
        assertTrue(result is CalibrationResult.Failed)
    }

    @Test
    fun `wrap keeps angles within half a turn`() {
        assertEquals(0.1f, wrap(0.1f), 1e-5f)
        assertEquals(-0.1f, wrap(2f * PI.toFloat() - 0.1f), 1e-4f)
        assertEquals(0.1f, wrap(-2f * PI.toFloat() + 0.1f), 1e-4f)
    }

    @Test
    fun `the aim marker is only shown near the desk`() {
        val desk = listOf(portrait, landscape) // 4000 px wide in total
        assertTrue(isNearDesk(DeskPoint(1280f, 720f), desk, 0.25f))
        assertTrue(isNearDesk(DeskPoint(3000f, 720f), desk, 0.25f))   // 440 px past the right edge
        assertFalse(isNearDesk(DeskPoint(4000f, 720f), desk, 0.25f))  // 1440 px past it
        assertFalse(isNearDesk(DeskPoint(1280f, 5000f), desk, 0.25f)) // pointing at the floor
        assertFalse(isNearDesk(DeskPoint(0f, 0f), emptyList(), 0.25f))
    }

    private fun assertNear(expected: DeskPoint, actual: DeskPoint) {
        assertEquals("x", expected.x, actual.x, 2f)
        assertEquals("y", expected.y, actual.y, 2f)
    }
}
