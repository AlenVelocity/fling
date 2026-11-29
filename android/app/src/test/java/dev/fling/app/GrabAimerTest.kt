package dev.fling.app

import dev.fling.app.motion.DeskPoint
import dev.fling.app.motion.GrabAimer
import dev.fling.app.motion.nearestOnDesk
import dev.fling.app.net.PcDisplay
import dev.fling.app.net.Protocol
import dev.fling.app.net.DeskBox
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The grab marker: pointing, drawing a box, and steering by thumb alone. */
class GrabAimerTest {

    // This PC's real desk: a portrait monitor left of a landscape one.
    private val desk = listOf(
        PcDisplay(0, -1440, -449, 1440, 2560, 1.0, false),
        PcDisplay(1, 0, 0, 2560, 1440, 1.0, true),
    )

    @Test
    fun `while pointing the marker follows the phone, steadied`() {
        val aimer = GrabAimer(pointing = true, start = DeskPoint(1000f, 700f), displays = desk)
        // The hand jumps 100 pixels to the right and stays there.
        var time = 1000L
        aimer.onPointing(DeskPoint(1000f, 700f), time)
        repeat(3) {
            time += 16
            aimer.onPointing(DeskPoint(1100f, 700f), time)
        }
        // After 48 ms it is on its way but not there: a twitch does not move it far.
        assertTrue("moved ${aimer.marker.x}", aimer.marker.x > 1020f && aimer.marker.x < 1060f)
        repeat(60) {
            time += 16
            aimer.onPointing(DeskPoint(1100f, 700f), time)
        }
        // A second later it has arrived.
        assertEquals(1100f, aimer.marker.x, 1f)
        assertNull(aimer.box)
    }

    @Test
    fun `a small slip of the thumb does not start a box`() {
        val aimer = GrabAimer(pointing = true, start = DeskPoint(500f, 500f), displays = desk)
        aimer.onPointing(DeskPoint(500f, 500f), 1000)
        aimer.onThumb(6f, -8f, 1010)
        assertNull(aimer.box)
        assertEquals(DeskPoint(500f, 500f), aimer.marker)
    }

    @Test
    fun `sliding the thumb draws a box from where the marker was`() {
        val aimer = GrabAimer(pointing = true, start = DeskPoint(500f, 500f), displays = desk)
        aimer.onPointing(DeskPoint(500f, 500f), 1000)

        // Crossing the threshold starts the box at nothing, not at a jump.
        aimer.onThumb(20f, 0f, 1010)
        assertEquals(DeskBox(500f, 500f, 0f, 0f), aimer.box)

        aimer.onThumb(120f, 60f, 1100)
        val px = FlingConfig.GRAB_PIXELS_PER_DP
        assertEquals(DeskBox(500f, 500f, 100f * px, 60f * px), aimer.box)
        // The marker rides on the corner being dragged.
        assertEquals(DeskPoint(500f + 100f * px, 500f + 60f * px), aimer.marker)

        // The hand wobbling no longer moves the fixed corner.
        aimer.onPointing(DeskPoint(900f, 100f), 1200)
        assertEquals(500f, aimer.box!!.x, 0f)

        val (point, box) = aimer.release(1300)
        assertNotNull(box)
        assertEquals(aimer.marker, point)
    }

    @Test
    fun `a box can be drawn up and to the left`() {
        val aimer = GrabAimer(pointing = true, start = DeskPoint(800f, 800f), displays = desk)
        aimer.onPointing(DeskPoint(800f, 800f), 1000)
        aimer.onThumb(-20f, 0f, 1010)
        aimer.onThumb(-70f, -40f, 1050)
        val box = aimer.box!!
        assertTrue(box.width < 0f && box.height < 0f)
    }

    @Test
    fun `letting go takes where the marker was just before, not the jolt`() {
        val aimer = GrabAimer(pointing = true, start = DeskPoint(1000f, 700f), displays = desk)
        var time = 1000L
        // Held steady on a link for half a second.
        repeat(30) {
            aimer.onPointing(DeskPoint(1000f, 700f), time)
            time += 16
        }
        // The thumb lifting kicks the phone down over the last 60 ms.
        repeat(4) {
            aimer.onPointing(DeskPoint(1000f, 900f), time)
            time += 16
        }
        assertTrue("the marker did move", aimer.marker.y > 720f)
        val (point, box) = aimer.release(time)
        assertNull(box)
        assertEquals(700f, point.y, 1f)
    }

    @Test
    fun `without pointing the thumb moves the marker like a trackpad`() {
        val aimer = GrabAimer(pointing = false, start = DeskPoint(1280f, 720f), displays = desk)
        // Readings from the sensors are ignored in this mode.
        aimer.onPointing(DeskPoint(0f, 0f), 1000)
        assertEquals(DeskPoint(1280f, 720f), aimer.marker)

        aimer.onThumb(-50f, 10f, 1010)
        val px = FlingConfig.GRAB_PIXELS_PER_DP
        assertEquals(DeskPoint(1280f - 50f * px, 720f + 10f * px), aimer.marker)
        assertNull(aimer.box)

        // It stops at the edge of the desk instead of leaving it.
        aimer.onThumb(5000f, 5000f, 1100)
        assertEquals(DeskPoint(2559f, 1439f), aimer.marker)
        assertEquals(aimer.marker, aimer.release(1200).first)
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
}
