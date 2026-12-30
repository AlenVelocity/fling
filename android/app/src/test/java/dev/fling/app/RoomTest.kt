package dev.fling.app

import dev.fling.app.motion.Angles
import dev.fling.app.motion.DEGREE
import dev.fling.app.motion.Room
import dev.fling.app.motion.wrap
import dev.fling.app.net.PcDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Which computer the phone points at: a PC with two monitors, and a laptop 50 degrees to the right of its main one. */
class RoomTest {
    private fun aim(yaw: Float, pitch: Float = 0f) = Angles(wrap(yaw * DEGREE), pitch * DEGREE)

    private val pc = listOf(
        PcDisplay(0, -1440, -449, 1440, 2560, 1.0, false),
        PcDisplay(1, 0, 0, 2560, 1440, 1.0, true),
    )
    private val laptop = listOf(PcDisplay(0, 0, 0, 3024, 1964, 2.0, true))
    private val both = mapOf("pc" to pc, "mac" to laptop)

    /** Somebody pointed at both of them once. The PC is at [pcYaw] by the gyroscope of that day. */
    private fun placed(pcYaw: Float = 10f) = Room().apply {
        assertNull(place(mapOf("pc" to aim(pcYaw), "mac" to aim(pcYaw + 50f, -5f))))
    }

    /** Holds the phone at [at] for [ms], with things going to [chosen]. */
    private fun Room.rest(at: Angles, ms: Long, chosen: String, from: Long = 10_000L) {
        for (t in from..from + ms step 33) look(at, true, t, chosen)
    }

    @Test
    fun `turning from one computer to the other changes the choice once, and back again`() {
        val room = placed()
        var now: String? = "pc"
        fun sweep(yaws: List<Int>) = yaws.map { room.pointsAt(aim(it.toFloat()), both, now).also { new -> now = new } }.zipWithNext().count { (a, b) -> a != b }
        assertEquals(1, sweep((10..60).toList()))
        assertEquals("mac", now)
        assertEquals(1, sweep((60 downTo 10).toList()))
        assertEquals("pc", now)
        // The monitor beside the main one is the PC as well.
        assertEquals(0, sweep((10 downTo -40).toList()))
        assertEquals("pc", now)
    }

    @Test
    fun `a hand that wavers on the line between two computers does not flip the choice`() {
        val room = placed()
        for (start in listOf("pc", "mac")) {
            // Where it changes over, coming from the one it is on.
            var line = if (start == "pc") 10f else 60f
            while (room.pointsAt(aim(line), both, start) == start) line += if (start == "pc") .1f else -.1f
            var now: String? = if (start == "pc") "mac" else "pc"
            val other = now
            repeat(200) { i ->
                now = room.pointsAt(aim(line + if (i % 2 == 0) 1f else -1f), both, now)
                assertEquals(other, now)
            }
        }
    }

    @Test
    fun `turned away from all of them it leaves the choice alone, and held high or low it does not`() {
        val room = placed()
        for (now in listOf("pc", "mac")) assertEquals(now, room.pointsAt(aim(150f), both, now))
        // The phone is being read, or lies low, and faces the laptop all the same.
        for (pitch in listOf(-35f, 25f, 45f, 58f)) assertEquals("at $pitch", "mac", room.pointsAt(aim(62f, pitch), both, "pc"))
    }

    @Test
    fun `a laptop below the monitors is told apart by height`() {
        val room = Room()
        assertNull(room.place(mapOf("pc" to aim(10f, 3f), "mac" to aim(8f, -23f))))
        assertEquals("pc", room.pointsAt(aim(9f, 0f), both, "mac"))
        assertEquals("mac", room.pointsAt(aim(9f, -20f), both, "pc"))
    }

    @Test
    fun `after the sensors were off, the first thing pointed at is the one things go to`() {
        val room = placed()
        // The gyroscope starts from somewhere new.
        for (chosen in listOf("pc" to 0f, "mac" to 50f)) for (north in listOf(0f, 77f, -160f)) {
            room.lost()
            assertFalse(room.sure)
            assertEquals("it is a guess until then", chosen.first, room.pointsAt(aim(123f), both, chosen.first))
            room.rest(aim(north + chosen.second), 700, chosen.first)
            assertTrue(room.sure)
            assertEquals("pc", room.pointsAt(aim(north), both, chosen.first))
            assertEquals("mac", room.pointsAt(aim(north + 50f), both, chosen.first))
        }
    }

    @Test
    fun `a phone that is read, moves or only passes by is not pointed at anything yet`() {
        val room = placed().apply { lost() }
        room.rest(aim(0f, 50f), 5000, "pc")
        assertFalse(room.sure)
        for (t in 0L..5000L step 33) room.look(aim(0f), false, 20_000 + t, "pc")
        assertFalse(room.sure)
        // It never rests anywhere for long enough.
        for (t in 0L..3000L step 33) room.look(aim(t / 33 * 2f), true, 30_000 + t, "pc")
        assertFalse(room.sure)
        // Or it rests, is lifted, and rests again for a moment.
        room.look(aim(0f), true, 35_000, "pc")
        for (t in 0L..900L step 33) room.look(aim(0f, 70f), true, 35_033 + t, "pc")
        room.look(aim(0f), true, 36_000, "pc")
        assertFalse(room.sure)
        // Or things go to somebody else by then.
        room.look(aim(0f), false, 36_500, "pc")
        room.rest(aim(0f), 500, "pc", 37_000)
        room.look(aim(0f), true, 37_700, "mac")
        assertFalse(room.sure)
        // Nor does it matter while things go to one that nobody has pointed at.
        room.rest(aim(0f), 5000, "third", 40_000)
        assertFalse(room.sure)
    }

    @Test
    fun `opened on the wrong one, a tap on the right name puts it right for both`() {
        val room = placed().apply { lost() }
        // It points at the laptop, and is taken to point at the PC.
        room.rest(aim(50f), 700, "pc")
        assertEquals("pc", room.pointsAt(aim(50f), both, "pc"))
        room.told("mac")
        room.rest(aim(50f), 1000, "mac", 20_000)
        assertFalse("a finger was on the screen a moment ago", room.sure)
        room.rest(aim(50f), 1700, "mac", 21_100)
        assertTrue(room.sure)
        assertEquals("mac", room.pointsAt(aim(50f), both, "mac"))
        assertEquals("pc", room.pointsAt(aim(0f), both, "mac"))
    }

    @Test
    fun `a tap on a name that agrees with what is known changes nothing`() {
        val room = placed(10f)
        room.told("mac")
        // On the way there, with the phone still turning, it is locked on what was tapped.
        assertEquals("mac", room.pointsAt(aim(10f), both, "mac"))
        room.look(aim(66f), true, 10_000, "mac")
        assertTrue(room.sure)
        // Had it been measured anew, the line would lie 6 degrees further on.
        assertEquals("pc", room.pointsAt(aim(10f + 21f), both, "mac"))
    }

    @Test
    fun `a flick at the first computer settles it at once`() {
        val room = placed().apply { lost() }
        room.acted("mac", aim(-30f))
        assertEquals("mac", room.pointsAt(aim(-30f), both, "mac"))
        assertEquals("pc", room.pointsAt(aim(-80f), both, "mac"))
        // Later ones do not.
        room.acted("mac", aim(-80f))
        assertEquals("pc", room.pointsAt(aim(-80f), both, "mac"))
    }

    @Test
    fun `grabs keep a creeping gyroscope in check, and none of them moves it far`() {
        // Two degrees a minute, a grab every half minute, by a hand that is up to 10 degrees off.
        val room = placed(0f)
        var worst = 0f
        repeat(120) { i ->
            val crept = i.toFloat()
            val hand = listOf(-10f, 4f, 9f, -3f)[i % 4]
            worst = maxOf(worst, abs(room.nudge("pc", aim(crept + hand))) / DEGREE)
            assertEquals("after ${i / 2} minutes", "pc", room.pointsAt(aim(crept + hand), both, "pc"))
            assertEquals("after ${i / 2} minutes", "mac", room.pointsAt(aim(crept + 50f), both, "mac"))
        }
        assertTrue("moved by $worst", worst <= 4.01f)
        // Without them it is lost within the hour.
        assertEquals("mac", placed(0f).pointsAt(aim(60f), both, "pc"))
    }

    @Test
    fun `computers that are pointed at in the same direction are refused, and so is a phone held upright`() {
        val room = placed()
        val before = room.ways
        assertNotNull(room.place(mapOf("pc" to aim(20f), "mac" to aim(25f, 3f))))
        assertNotNull(room.place(mapOf("pc" to aim(20f, 70f), "mac" to aim(80f, 70f))))
        assertEquals(before, room.ways)
    }

    @Test
    fun `aiming again at some leaves the others where they were beside them`() {
        val room = Room()
        room.place(mapOf("pc" to aim(0f), "mac" to aim(50f), "studio" to aim(-60f)))
        // On another day, with the studio asleep, and the laptop moved ten degrees nearer.
        room.lost()
        room.place(mapOf("pc" to aim(100f), "mac" to aim(140f)))
        val all = both + ("studio" to laptop)
        assertEquals("studio", room.pointsAt(aim(40f), all, "pc"))
        assertEquals("mac", room.pointsAt(aim(140f), all, "pc"))
        assertEquals("pc", room.pointsAt(aim(100f), all, "mac"))
    }

    @Test
    fun `one that was never pointed at is never chosen by pointing`() {
        val room = Room()
        assertNull(room.pointsAt(aim(0f), both, null))
        assertEquals("mac", room.pointsAt(aim(0f), both, "mac"))
        val known = placed(0f)
        assertEquals("pc", known.pointsAt(aim(50f), mapOf("pc" to pc, "new" to laptop), "pc"))
    }
}
