package dev.fling.app

import dev.fling.app.motion.GestureDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

/**
 * Feeds the detector made-up traces shaped like the real thing. The numbers
 * are accelerations toward the screen, in m/s², held for a while; negative
 * is toward you. RecordedGesturesTest does the same with real recordings.
 *
 * Run with: gradlew test
 */
class GestureDetectorTest {
    private val flicks = mutableListOf<Float>()
    private var pulls = 0
    private val detector = GestureDetector(onFlick = { strength, _ -> flicks += strength }, onPull = { pulls++ })
    private var clock = 1_000L

    /**
     * Feeds a constant acceleration [toward] the screen for [ms], one reading
     * every 5 ms. [push] is the size of the whole acceleration, which is at
     * least as large as the part toward the screen.
     */
    private fun feed(toward: Float, ms: Long, push: Float = abs(toward)) {
        repeat((ms / 5).toInt()) {
            clock += 5
            detector.onSample(toward, push, clock)
        }
    }

    /** A flick the way the recordings show it: gentle draw back, burst, sharp stop. */
    private fun flick(burst: Float = 28f) {
        feed(-6f, 150)                // draw back, to about 0.8 m/s
        feed(burst, 110, push = 32f)  // burst toward the screen
        feed(-45f, 45, push = 55f)    // the wrist stops it dead
        feed(0f, 110)
    }

    /** A yank the way the recordings show it: gentle push forward, burst back, drift forward. */
    private fun yank() {
        feed(5f, 200)                 // push forward, to about 0.9 m/s
        feed(-30f, 100, push = 36f)   // burst toward you
        feed(22f, 90, push = 30f)     // the arm stops
        feed(5f, 250)                 // the hand drifts forward again, reaching about 1.2 m/s
        feed(-12f, 80)
    }

    @Test
    fun `a flick with its wind-up is one throw and no pull`() {
        feed(0f, 300)
        flick()
        feed(0f, 800)
        assertEquals(1, flicks.size)
        assertEquals(0, pulls)
        assertTrue(detector.verdict, detector.verdict.startsWith("Flick"))
    }

    @Test
    fun `a yank with its push forward and drift back is one pull and no throw`() {
        feed(0f, 300)
        yank()
        feed(0f, 900)
        assertEquals(0, flicks.size)
        assertEquals(1, pulls)
        assertTrue(detector.verdict, detector.verdict.startsWith("Pull"))
    }

    @Test
    fun `a pull is only announced once no flick has followed`() {
        feed(0f, 300)
        feed(-30f, 100, push = 36f)
        feed(22f, 90, push = 30f)
        assertEquals("too early to know it is not a wind-up", 0, pulls)
        feed(0f, 400)
        assertEquals(1, pulls)
    }

    @Test
    fun `a hard wind-up followed by a flick is a flick`() {
        // The draw back is itself a burst toward you, as some real ones are.
        feed(0f, 300)
        feed(-22f, 80, push = 25f)
        feed(34f, 120, push = 36f)
        feed(-45f, 45, push = 55f)
        feed(0f, 900)
        assertEquals(1, flicks.size)
        assertEquals(0, pulls)
    }

    @Test
    fun `a harder flick is stronger`() {
        feed(0f, 300)
        flick(burst = 24f)
        feed(0f, 1500)
        flick(burst = 45f)
        feed(0f, 800)
        assertEquals(2, flicks.size)
        assertTrue("gentle ${flicks[0]} should be weaker than hard ${flicks[1]}", flicks[0] < flicks[1])
        assertTrue(flicks.all { it in 0f..1f })
    }

    @Test
    fun `flicks in quick succession each throw`() {
        // People flick in runs, about 700 ms apart. Each one counts.
        feed(0f, 300)
        repeat(3) {
            flick()
            feed(0f, 280)
        }
        feed(0f, 900)
        assertEquals(3, flicks.size)
        assertEquals(0, pulls)
    }

    @Test
    fun `the hand coming back after a flick is not a pull`() {
        feed(0f, 300)
        flick()
        feed(-9f, 200)  // back toward the body at a relaxed pace, about 1.5 m/s
        feed(9f, 150)
        feed(0f, 900)
        assertEquals(1, flicks.size)
        assertEquals(0, pulls)
    }

    @Test
    fun `gentle handling does nothing`() {
        // Four seconds of the phone being waved about at walking strength.
        repeat(800) { i ->
            clock += 5
            val a = 5f * sin(i / 16f)
            detector.onSample(a, abs(a), clock)
        }
        assertEquals(0, flicks.size)
        assertEquals(0, pulls)
    }

    @Test
    fun `a smooth reach forward is not a throw`() {
        // Fast enough, but the speed comes on gradually: putting the phone
        // down on the desk in front of you.
        feed(0f, 300)
        feed(6f, 350)
        feed(-6f, 350)
        feed(0f, 800)
        assertEquals(0, flicks.size)
        assertEquals(0, pulls)
        assertTrue(detector.verdict, detector.verdict.startsWith("No flick: too gradual"))
    }

    @Test
    fun `the stop after a flick is not a pull`() {
        // A very hard stop makes the speed estimate dip below zero.
        feed(0f, 300)
        feed(30f, 100, push = 32f)
        feed(-60f, 60, push = 62f)
        feed(0f, 1500)
        assertEquals(1, flicks.size)
        assertEquals(0, pulls)
    }

    @Test
    fun `a pull right after a flick is heard once the cooldown has passed`() {
        feed(0f, 300)
        flick()
        feed(0f, 600)
        yank()
        feed(0f, 900)
        assertEquals(1, flicks.size)
        assertEquals(1, pulls)
    }

    @Test
    fun `a gap in the readings starts the detector over`() {
        feed(8f, 200, push = 25f)  // moving toward the screen, speed 1.6
        clock += 2_000             // the app was in the background
        feed(0f, 50)
        assertEquals("the speed from before the gap must be forgotten", 0, flicks.size)
    }

    @Test
    fun `the tuning readout keeps the peaks of a movement until the next one`() {
        feed(0f, 300)
        flick()
        feed(0f, 600)
        assertTrue(detector.peakForwardSpeed > 1.5f)
        assertTrue(detector.peakForwardBurst > 1.5f)
        assertTrue(detector.peakBackwardSpeed > 0.5f)
        assertTrue(detector.settled)
        val first = detector.movement

        feed(0f, 600)
        feed(5f, 100)
        feed(0f, 600)
        assertEquals(first + 1, detector.movement)
        assertTrue(detector.peakForwardSpeed < 1f)
        assertTrue(detector.verdict, detector.verdict.startsWith("No flick: under FLICK_MIN_SPEED"))
    }

}
