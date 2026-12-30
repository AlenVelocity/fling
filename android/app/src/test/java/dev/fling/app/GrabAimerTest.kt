package dev.fling.app

import dev.fling.app.motion.Angles
import dev.fling.app.motion.DEGREE
import dev.fling.app.motion.DeskPoint
import dev.fling.app.motion.GrabAimer
import dev.fling.app.motion.nearestOnDesk
import dev.fling.app.motion.wrap
import dev.fling.app.net.PcDisplay
import dev.fling.app.net.Protocol
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

private fun angles(yaw: Float, pitch: Float) = Angles(wrap(yaw * DEGREE), pitch * DEGREE)

/** The grab marker: steering by hand, and steering by the thumb alone. */
class GrabAimerTest {

    // This PC's real desk: a portrait monitor left of a landscape one.
    private val desk = listOf(
        PcDisplay(0, -1440, -449, 1440, 2560, 1.0, false),
        PcDisplay(1, 0, 0, 2560, 1440, 1.0, true),
    )
    private val middle = DeskPoint(1280f, 720f)

    /** Pixels for each degree the phone turns. */
    private val pace = 2560f / FlingConfig.GRAB_SPAN_DEGREES

    /** A hand that turns the phone, read 200 times a second as the sensors do. */
    private inner class Hand(var yaw: Float = 0f, var pitch: Float = 0f, turning: Float = 0f) {
        val aimer = GrabAimer.byHand(angles(yaw, pitch), desk, turning)!!
        var time = 1000L

        fun turn(right: Float, up: Float = 0f, seconds: Float) {
            val steps = (seconds * 200).toInt()
            repeat(steps) {
                yaw += right / steps
                pitch += up / steps
                read(yaw, pitch)
            }
        }

        fun rest(seconds: Float) = turn(0f, 0f, seconds)

        fun read(yaw: Float, pitch: Float) {
            time += 5
            aimer.onAim(angles(yaw, pitch), time)
        }
    }

    @Test
    fun `it begins in the middle, whichever way the phone is held`() {
        for (yaw in listOf(0f, 45f, 171f, -120f)) assertEquals(middle, Hand(yaw, 14f).aimer.marker)
        // Across the place where the angles start over.
        val hand = Hand(yaw = 171f)
        hand.turn(right = 15f, up = 5f, seconds = 0.4f)
        hand.rest(0.5f)
        assertEquals(1280f + 15f * pace, hand.aimer.marker.x, 8f)
        assertEquals(720f - 5f * pace, hand.aimer.marker.y, 8f)
    }

    @Test
    fun `the same turn takes it equally far at any speed, and turning back brings it back`() {
        for ((out, back) in listOf(0.15f to 0.15f, 0.15f to 2.5f, 2.5f to 0.15f, 2.5f to 2.5f)) {
            val hand = Hand()
            hand.turn(right = 12f, up = 6f, seconds = out)
            hand.rest(0.6f)
            assertEquals("out in $out s", 1280f + 12f * pace, hand.aimer.marker.x, 8f)
            hand.turn(right = -12f, up = -6f, seconds = back)
            hand.rest(0.6f)
            assertEquals("back in $back s", 1280f, hand.aimer.marker.x, 8f)
            assertEquals("back in $back s", 720f, hand.aimer.marker.y, 8f)
        }
    }

    @Test
    fun `a hand that trembles hardly moves it`() {
        // 0.14 of a degree at 9 Hz is 9 pixels either way.
        val hand = Hand()
        var worst = 0f
        repeat(800) { i ->
            val tremor = 0.14f * sin(2 * PI.toFloat() * 9f * i / 200f)
            hand.read(tremor, tremor)
            worst = maxOf(worst, abs(hand.aimer.marker.y - 720f))
        }
        assertTrue("strayed $worst", worst < 4f)
    }

    @Test
    fun `it waits in the middle while a phone that was being read comes down`() {
        val hand = Hand(yaw = 20f, pitch = 52f)
        assertFalse(hand.aimer.pointing)
        // The button going down jolts it.
        hand.turn(right = 0f, up = -1.5f, seconds = 0.04f)
        hand.turn(right = 0f, up = 1.5f, seconds = 0.04f)
        hand.rest(0.3f)
        assertFalse(hand.aimer.pointing)
        hand.turn(right = 4f, up = -49f, seconds = 0.5f)
        var arrivals = 0
        repeat(100) {
            hand.rest(0.005f)
            if (hand.aimer.arrived) arrivals++
        }
        assertEquals("it arrives once", 1, arrivals)
        assertTrue(hand.aimer.pointing)
        assertFalse(hand.aimer.away)
        assertEquals(1280f, hand.aimer.marker.x, 20f)
        assertEquals(720f, hand.aimer.marker.y, 20f)
        assertEquals(24f * DEGREE, hand.aimer.from!!.yaw, 0.5f * DEGREE)
        // From there on it is steered, up and down as well.
        hand.turn(right = 0f, up = -8f, seconds = 0.3f)
        hand.rest(0.5f)
        assertEquals(720f + 8f * pace, hand.aimer.marker.y, 25f)
        // Lower than any screen stands.
        hand.turn(right = 0f, up = -70f, seconds = 0.6f)
        assertTrue(hand.aimer.away)
    }

    @Test
    fun `lowered slowly, or turned a little before, it is in the middle all the same`() {
        for (seconds in listOf(0.7f, 1.5f, 3f)) for (before in listOf(0f, 10f)) {
            val hand = Hand(pitch = 52f)
            hand.turn(right = before, seconds = 0.5f)
            hand.turn(right = 0f, up = -46f, seconds = seconds)
            hand.rest(0.5f)
            assertTrue(hand.aimer.pointing)
            assertEquals("$seconds s, $before before", 1280f, hand.aimer.marker.x, 20f)
            assertEquals("$seconds s, $before before", 720f, hand.aimer.marker.y, 20f)
        }
    }

    @Test
    fun `held as steeply as a hand does that points, it goes along from the first moment`() {
        // In the recordings the phone rests at 20 to 45 degrees between two flicks.
        for (pitch in listOf(0f, 20f, 32f, 44f)) for (seconds in listOf(0.2f, 1f)) {
            val hand = Hand(pitch = pitch)
            hand.turn(right = 0f, up = -9f, seconds = seconds)
            hand.rest(0.5f)
            assertEquals("from $pitch in $seconds s", 720f + 9f * pace, hand.aimer.marker.y, 15f)
        }
    }

    @Test
    fun `pressed before the first reading, it begins with that one`() {
        val aimer = GrabAimer.byHand(null, desk)!!
        assertEquals(middle, aimer.marker)
        for (i in 0..100) aimer.onAim(angles(130f, 10f), 1000L + i * 5)
        assertEquals(middle, aimer.marker)
        assertEquals(130f, aimer.from!!.yaw / DEGREE, 0.1f)
        for (i in 1..200) aimer.onAim(angles(130f + minOf(i, 100) * .1f, 10f), 1500L + i * 5)
        assertEquals(1280f + 10f * pace, aimer.marker.x, 10f)
    }

    @Test
    fun `when directions mean something else, where it began is not known any more`() {
        val hand = Hand(yaw = 10f)
        hand.turn(right = 5f, seconds = 0.3f)
        hand.rest(0.5f)
        assertEquals(10f, hand.aimer.from!!.yaw / DEGREE, 0.1f)
        hand.aimer.startOver()
        hand.yaw += 60f
        hand.rest(0.5f)
        assertEquals(null, hand.aimer.from)
        assertEquals(1280f + 5f * pace, hand.aimer.marker.x, 10f)
    }

    @Test
    fun `it knows when it stands at the end of the screens`() {
        val hand = Hand()
        assertFalse(hand.aimer.atEdge)
        // The side by which the monitors touch is no end.
        hand.turn(right = -20f, seconds = 0.6f)
        hand.rest(0.5f)
        assertFalse(hand.aimer.atEdge)
        hand.turn(right = 41f, seconds = 1f)
        hand.rest(1f)
        assertTrue(hand.aimer.atEdge)
    }

    @Test
    fun `pressed in the middle of a turn, it waits for the end of it`() {
        val hand = Hand(yaw = -20f, turning = 150f)
        assertFalse(hand.aimer.pointing)
        repeat(20) {
            hand.turn(right = 1.5f, seconds = 0.01f)
            assertEquals(middle, hand.aimer.marker)
        }
        hand.rest(0.3f)
        assertTrue(hand.aimer.pointing)
        assertEquals(1280f, hand.aimer.marker.x, 8f)
        assertEquals(10f, hand.aimer.from!!.yaw / DEGREE, 1f)
        // From then on it goes along, however fast.
        hand.turn(right = -12f, seconds = 0.15f)
        hand.rest(0.5f)
        assertEquals(1280f - 12f * pace, hand.aimer.marker.x, 8f)
        // A slow turn is one as well.
        val slow = Hand(turning = 32f)
        slow.turn(right = 12f, seconds = 0.4f)
        slow.rest(0.4f)
        assertEquals(1280f, slow.aimer.marker.x, 8f)
    }

    @Test
    fun `at an edge it stops, and the first turn back takes it along`() {
        val hand = Hand()
        hand.turn(right = 32f, seconds = 0.8f)
        assertEquals(2559f, hand.aimer.marker.x, 0f)
        assertTrue(hand.aimer.leaning)
        assertFalse(hand.aimer.away)
        hand.rest(0.2f)
        hand.turn(right = -5f, seconds = 0.3f)
        hand.rest(0.5f)
        assertEquals(2559f - 5f * pace, hand.aimer.marker.x, 15f)
        assertFalse(hand.aimer.leaning)
    }

    @Test
    fun `it goes on to the monitor beside the main one`() {
        val hand = Hand()
        hand.turn(right = -31f, seconds = 0.6f)
        hand.rest(0.5f)
        assertEquals(1280f - 31f * pace, hand.aimer.marker.x, 20f)
        assertTrue(hand.aimer.marker.x < 0f)
    }

    @Test
    fun `swinging it away calls the grab off and leaning on an edge does not`() {
        val hand = Hand()
        // Pushed slowly against the right edge, a long way.
        hand.turn(right = 45f, seconds = 5f)
        assertFalse(hand.aimer.away)
        assertEquals(2559f, hand.aimer.marker.x, 0f)

        hand.turn(right = 45f, seconds = 0.4f)
        assertTrue(hand.aimer.away)
        hand.rest(1.5f)
        assertTrue("it stays called off", hand.aimer.away)
        // Back where the screens are it is there again, and goes on from the edge.
        hand.turn(right = -45f, seconds = 0.5f)
        assertFalse(hand.aimer.away)
        assertTrue("at ${hand.aimer.marker.x}", hand.aimer.marker.x in 1800f..2559f)
    }

    @Test
    fun `the phone's screen turning does not move it`() {
        val hand = Hand()
        hand.rest(0.2f)
        // Every direction jumps by 30 degrees, and then goes on from there.
        hand.yaw += 30f
        hand.rest(0.2f)
        assertEquals(1280f, hand.aimer.marker.x, 1f)
        // Or by so little that the hand could have done it, but it is said.
        hand.aimer.startOver()
        hand.yaw += 5f
        hand.rest(0.2f)
        assertEquals(1280f, hand.aimer.marker.x, 1f)
        hand.turn(right = 10f, seconds = 0.3f)
        hand.rest(0.5f)
        assertEquals(1280f + 10f * pace, hand.aimer.marker.x, 10f)
    }

    @Test
    fun `what the thumb does makes no difference to a pointing hand`() {
        val hand = Hand()
        hand.rest(0.1f)
        hand.aimer.onThumb(0f, 0f, 1000)
        for (i in 1..60) hand.aimer.onThumb(3f * i, -7f * i, 1000L + 8 * i)
        assertEquals(middle, hand.aimer.marker)
        hand.turn(right = 10f, seconds = 0.3f)
        hand.rest(0.5f)
        assertEquals(1280f + 10f * pace, hand.aimer.marker.x, 10f)
        assertEquals(hand.aimer.marker.x, hand.aimer.release().x, 1f)
    }

    @Test
    fun `letting go takes where the marker was just before, not the jolt`() {
        val hand = Hand()
        hand.rest(0.5f)
        // The thumb lifting kicks the phone down over the last 60 ms.
        hand.turn(right = 0f, up = -5f, seconds = 0.06f)
        assertTrue("the marker did move", hand.aimer.marker.y > 740f)
        assertEquals(720f, hand.aimer.release().y, 1f)
    }

    @Test
    fun `by the thumb it moves like a pointer on a trackpad`() {
        val px = FlingConfig.GRAB_PIXELS_PER_DP
        fun slide(dp: Float, ms: Int): GrabAimer {
            val aimer = GrabAimer.byThumb(middle, desk)
            aimer.onThumb(0f, 0f, 1000)
            // Readings from the sensors are ignored in this mode.
            aimer.onAim(angles(40f, 0f), 1000)
            for (i in 1..ms / 10) aimer.onThumb(dp * i / (ms / 10), 0f, 1000L + 10 * i)
            return aimer
        }
        val slow = slide(-20f, 600).marker.x - 1280f
        val quick = slide(-60f, 100).marker.x - 1280f
        assertTrue("$slow", slow < 0f && slow > -20f * px * 0.5f)
        assertTrue("$quick", quick < -60f * px * 1.3f)

        // It stops at the edge of the desk instead of leaving it.
        val far = slide(3000f, 300)
        assertEquals(DeskPoint(2559f, 720f), far.marker)
        assertEquals(far.marker, far.release())
    }

    @Test
    fun `the nearest place on the desk skips the corners no monitor covers`() {
        // Above the landscape monitor, level with the top of the portrait one.
        assertEquals(DeskPoint(1500f, 0f), nearestOnDesk(DeskPoint(1500f, -400f), desk))
        // Close to the portrait monitor, that one is nearer than the edge below.
        assertEquals(DeskPoint(-1f, -400f), nearestOnDesk(DeskPoint(300f, -400f), desk))
        // Inside the portrait monitor it is left alone.
        assertEquals(DeskPoint(-700f, -400f), nearestOnDesk(DeskPoint(-700f, -400f), desk))
    }

    @Test
    fun `grab messages have the documented fields`() {
        val aim = JSONObject(Protocol.grabAim(812f, 440.5f))
        assertEquals("grab_aim", aim.getString("type"))
        assertEquals(812.0, aim.getDouble("x"), 0.0)
        // The field is part of the protocol, and this app never fills it in.
        assertTrue(aim.has("box") && aim.isNull("box"))

        val grab = JSONObject(Protocol.grab("g4", 812f to 440.5f))
        assertEquals("grab", grab.getString("type"))
        assertEquals("g4", grab.getString("id"))
        assertEquals(440.5, grab.getJSONObject("aim").getDouble("y"), 0.0)
        assertTrue(grab.has("box") && grab.isNull("box"))

        assertEquals("grab_off", JSONObject(Protocol.grabOff()).getString("type"))
    }

    @Test
    fun `a finger on the drawing of the screens puts the marker there, a pointing hand is not moved by it`() {
        val thumb = GrabAimer.byThumb(DeskPoint(1280f, 720f), desk)
        thumb.put(DeskPoint(-700f, 300f))
        assertEquals(DeskPoint(-700f, 300f), thumb.marker)
        // Next to a screen counts as its edge.
        thumb.put(DeskPoint(9000f, 100f))
        assertEquals(DeskPoint(2559f, 100f), thumb.marker)

        val hand = Hand()
        hand.aimer.put(DeskPoint(-700f, 300f))
        assertEquals(DeskPoint(1280f, 720f), hand.aimer.marker)
    }
}
