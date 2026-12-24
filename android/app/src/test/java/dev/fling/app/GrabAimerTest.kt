package dev.fling.app

import dev.fling.app.motion.AimMapping
import dev.fling.app.motion.Angles
import dev.fling.app.motion.DeskPoint
import dev.fling.app.motion.GrabAimer
import dev.fling.app.motion.nearestOnDesk
import dev.fling.app.motion.wrap
import dev.fling.app.net.PcDisplay
import dev.fling.app.net.Protocol
import dev.fling.app.net.DeskBox
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

private const val DEGREE = PI.toFloat() / 180f

private fun angles(yaw: Float, pitch: Float) = Angles(wrap(yaw * DEGREE), pitch * DEGREE)

/** The grab marker: steering by hand, drawing a box, and steering by the thumb alone. */
class GrabAimerTest {

    // This PC's real desk: a portrait monitor left of a landscape one.
    private val desk = listOf(
        PcDisplay(0, -1440, -449, 1440, 2560, 1.0, false),
        PcDisplay(1, 0, 0, 2560, 1440, 1.0, true),
    )

    /** One degree moves the aim 50 pixels, and yaw 0 with pitch 0 is the middle of the main monitor. */
    private val calibration = AimMapping(0f, 0f, 0f, 1280f, 720f, 50f / DEGREE)

    /** A hand that turns the phone, read 200 times a second as the sensors do. */
    private inner class Hand(var yaw: Float = 0f, var pitch: Float = 0f, calibration: AimMapping? = this@GrabAimerTest.calibration) {
        val aimer = GrabAimer.byHand(angles(yaw, pitch), calibration, desk)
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
    fun `a quick turn goes where the phone points`() {
        val hand = Hand()
        assertEquals(DeskPoint(1280f, 720f), hand.aimer.marker)
        hand.turn(right = 15f, up = 5f, seconds = 0.4f)
        hand.rest(0.4f)
        assertEquals(1280f + 750f, hand.aimer.marker.x, 40f)
        assertEquals(720f - 250f, hand.aimer.marker.y, 30f)
        assertNull(hand.aimer.box)
    }

    @Test
    fun `a slow turn moves it less than half as far`() {
        val hand = Hand()
        hand.turn(right = 3f, seconds = 1f)
        hand.rest(0.5f)
        val moved = hand.aimer.marker.x - 1280f
        assertEquals(3f * 50f * FlingConfig.GRAB_SLOW_GAIN, moved, 3f)
    }

    @Test
    fun `a hand that trembles rests on a link`() {
        // A tenth of a degree at 9 Hz, and a slow wander of a third of one:
        // 5 and 15 pixels, for a line of text 20 pixels high.
        val hand = Hand()
        var worst = 0f
        repeat(800) { i ->
            val t = i / 200f
            val tremor = 0.14f * sin(2 * PI.toFloat() * 9f * t)
            hand.read(tremor, tremor + 0.3f * sin(2 * PI.toFloat() * 0.4f * t))
            worst = maxOf(worst, abs(hand.aimer.marker.y - 720f))
        }
        assertTrue("strayed $worst", worst < 11f)
    }

    @Test
    fun `without a calibration it starts in the middle and is steered all the same`() {
        // Whichever way the phone happens to be held.
        val hand = Hand(yaw = 171f, pitch = 14f, calibration = null)
        assertEquals(DeskPoint(1280f, 720f), hand.aimer.marker)
        // Across the place where the angles start over.
        hand.turn(right = 15f, seconds = 0.4f)
        hand.rest(0.4f)
        assertTrue("at ${hand.aimer.marker}", hand.aimer.marker.x > 1800f && hand.aimer.marker.x < 2300f)
        assertEquals(720f, hand.aimer.marker.y, 1f)
        hand.turn(right = 0f, up = -8f, seconds = 0.3f)
        hand.rest(0.4f)
        assertTrue("at ${hand.aimer.marker}", hand.aimer.marker.y > 1050f)
    }

    @Test
    fun `a calibration that went stale begins at the edge and gives way`() {
        // It says the phone points 20 degrees right of the screens.
        val hand = Hand(yaw = 45.6f)
        assertEquals(2559f, hand.aimer.marker.x, 0f)
        // The first turn back already moves it.
        hand.turn(right = -10f, seconds = 0.4f)
        hand.rest(0.3f)
        assertEquals(2559f - 500f, hand.aimer.marker.x, 40f)
        // One that is hopelessly off is not believed at all.
        assertEquals(DeskPoint(1280f, 720f), Hand(yaw = 170f).aimer.marker)
    }

    @Test
    fun `lowered to the screen it comes in where the phone does`() {
        // Held up for reading when the button is pressed.
        val hand = Hand(yaw = 4f, pitch = 50f)
        assertEquals(DeskPoint(1480f, 0f), hand.aimer.marker)
        hand.rest(0.8f)
        assertFalse(hand.aimer.away)
        hand.turn(right = 0f, up = -45f, seconds = 0.6f)
        hand.rest(0.4f)
        assertFalse(hand.aimer.away)
        assertEquals(1480f, hand.aimer.marker.x, 5f)
        assertEquals(720f - 250f, hand.aimer.marker.y, 40f)
    }

    @Test
    fun `lowered to the screen it does not come in on a taller one beside it`() {
        // The portrait monitor reaches higher, and its top right corner is the
        // nearest place to a phone that points well above the other one.
        val hand = Hand(yaw = -5f, pitch = 45f)
        assertEquals(DeskPoint(1030f, 0f), hand.aimer.marker)
        hand.turn(right = 0f, up = -45f, seconds = 0.6f)
        hand.rest(0.4f)
        assertEquals(1030f, hand.aimer.marker.x, 5f)
        assertEquals(720f, hand.aimer.marker.y, 40f)
    }

    @Test
    fun `without a calibration it waits in the middle while the phone is lowered`() {
        val hand = Hand(yaw = 20f, pitch = 45f, calibration = null)
        // The button going down jolts it.
        hand.turn(right = 0f, up = -1.5f, seconds = 0.04f)
        hand.turn(right = 0f, up = 1.5f, seconds = 0.04f)
        hand.rest(0.3f)
        hand.turn(right = 4f, up = -42f, seconds = 0.5f)
        hand.rest(0.5f)
        assertFalse(hand.aimer.away)
        assertEquals(1280f, hand.aimer.marker.x, 60f)
        assertEquals(720f, hand.aimer.marker.y, 60f)
        // From there on it is steered, up and down as well.
        hand.turn(right = 0f, up = -8f, seconds = 0.3f)
        hand.rest(0.3f)
        assertTrue("at ${hand.aimer.marker}", hand.aimer.marker.y > 1000f)
        // Lower than any screen stands.
        hand.turn(right = 0f, up = -50f, seconds = 0.6f)
        assertTrue(hand.aimer.away)
    }

    @Test
    fun `swinging it away calls the grab off and leaning on an edge does not`() {
        val hand = Hand(yaw = 24f)
        // Pushed slowly against the right edge, a long way.
        hand.turn(right = 25f, seconds = 3f)
        assertFalse(hand.aimer.away)
        assertEquals(2559f, hand.aimer.marker.x, 0f)
        // Which gives way: turning back moves it at once.
        hand.turn(right = -6f, seconds = 0.25f)
        assertTrue("at ${hand.aimer.marker.x}", hand.aimer.marker.x < 2400f)

        hand.turn(right = 35f, seconds = 0.4f)
        assertTrue(hand.aimer.away)
        hand.rest(1.5f)
        assertTrue("it stays called off", hand.aimer.away)
        // No box starts there, however far the thumb goes, nor when it is back.
        hand.aimer.onThumb(0f, 0f, 1000)
        hand.aimer.onThumb(60f, 0f, 1020)
        assertNull(hand.aimer.box)
        hand.turn(right = -35f, seconds = 0.5f)
        assertFalse(hand.aimer.away)
        hand.aimer.onThumb(62f, 0f, 1040)
        assertNull(hand.aimer.box)
    }

    @Test
    fun `the compass settling does not move it`() {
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
        hand.rest(0.3f)
        assertEquals(1780f, hand.aimer.marker.x, 40f)
    }

    @Test
    fun `sliding the thumb draws a box from where the marker was`() {
        val hand = Hand()
        hand.rest(0.1f)
        val aimer = hand.aimer
        aimer.onThumb(0f, 0f, 1000)

        // Crossing the threshold starts the box at nothing, not at a jump.
        aimer.onThumb(30f, 0f, 1020)
        assertEquals(DeskBox(1280f, 720f, 0f, 0f), aimer.box)

        aimer.onThumb(130f, 60f, 1100)
        val px = FlingConfig.GRAB_PIXELS_PER_DP
        assertEquals(DeskBox(1280f, 720f, 100f * px, 60f * px), aimer.box)
        // The marker rides on the corner being dragged.
        assertEquals(DeskPoint(1280f + 100f * px, 720f + 60f * px), aimer.marker)

        // The hand wobbling no longer moves the fixed corner.
        hand.turn(right = 10f, seconds = 0.3f)
        assertEquals(1280f, aimer.box!!.x, 0f)

        val (point, box) = aimer.release()
        assertNotNull(box)
        assertEquals(aimer.marker, point)
    }

    @Test
    fun `a box can be drawn up and to the left`() {
        val aimer = Hand().aimer
        aimer.onThumb(0f, 0f, 1000)
        aimer.onThumb(-30f, 0f, 1020)
        aimer.onThumb(-70f, -40f, 1050)
        val box = aimer.box!!
        assertTrue(box.width < 0f && box.height < 0f)
    }

    @Test
    fun `a thumb that slips or creeps does not start a box`() {
        val aimer = Hand().aimer
        aimer.onThumb(0f, 0f, 1000)
        aimer.onThumb(9f, -12f, 1010)
        assertNull(aimer.box)
        // Forty dp in two seconds, while the wrist turns.
        repeat(120) { i -> aimer.onThumb(9f + i / 3f, -12f, 1010L + 16 * i) }
        assertNull(aimer.box)
        assertEquals(DeskPoint(1280f, 720f), aimer.marker)
    }

    @Test
    fun `letting go takes where the marker was just before, not the jolt`() {
        val hand = Hand()
        hand.rest(0.5f)
        // The thumb lifting kicks the phone down over the last 60 ms.
        hand.turn(right = 0f, up = -5f, seconds = 0.06f)
        assertTrue("the marker did move", hand.aimer.marker.y > 740f)
        val (point, box) = hand.aimer.release()
        assertNull(box)
        assertEquals(720f, point.y, 1f)
    }

    @Test
    fun `by the thumb it moves like a pointer on a trackpad`() {
        val px = FlingConfig.GRAB_PIXELS_PER_DP
        fun slide(dp: Float, ms: Int): GrabAimer {
            val aimer = GrabAimer.byThumb(DeskPoint(1280f, 720f), desk)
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
        assertNull(slide(-60f, 100).box)

        // It stops at the edge of the desk instead of leaving it.
        val far = slide(3000f, 300)
        assertEquals(DeskPoint(2559f, 720f), far.marker)
        assertEquals(far.marker, far.release().first)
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
        val aim = JSONObject(Protocol.grabAim(812f, 440.5f, null))
        assertEquals("grab_aim", aim.getString("type"))
        assertEquals(812.0, aim.getDouble("x"), 0.0)
        assertTrue(aim.isNull("box"))

        val grab = JSONObject(Protocol.grab("g4", 812f to 440.5f, DeskBox(700f, 300f, 640f, 360f)))
        assertEquals("grab", grab.getString("type"))
        assertEquals("g4", grab.getString("id"))
        assertEquals(440.5, grab.getJSONObject("aim").getDouble("y"), 0.0)
        assertEquals(640.0, grab.getJSONObject("box").getDouble("width"), 0.0)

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
