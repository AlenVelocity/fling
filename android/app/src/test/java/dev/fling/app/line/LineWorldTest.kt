package dev.fling.app.line

import dev.fling.app.ui.line.Grip
import dev.fling.app.ui.line.LineWorld
import dev.fling.app.ui.line.Look
import dev.fling.app.ui.line.Pose
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cloth, the lip and the clock, without a screen. */
class LineWorldTest {
    private class Plain : Look {
        override val w = 268f
        override val h = 303f
        override val tone = 0x808080
    }

    private fun world() = LineWorld(390f, 844f).apply {
        lip.level = 517f
        lip.bend = 35f
    }

    private fun at() = Pose().apply {
        x = 195f
        y = 232f
    }

    private fun LineWorld.run(seconds: Float, fps: Int = 60, each: () -> Unit = {}) {
        repeat((seconds * fps).toInt()) { step(1f / fps) { each() } }
    }

    @Test
    fun `a print stands flat, keeps its size and falls asleep`() {
        val w = world()
        val s = w.add(Plain(), at())
        w.run(3f)
        assertTrue("asleep", s.asleep)
        assertFalse("nothing moves", w.moving)
        val c = s.cloth
        assertEquals(195f - 134f, c.x[0], .2f)
        assertEquals(195f + 134f, c.x[c.nx], .2f)
        assertEquals(232f, c.y[0], .2f)
        assertEquals(232f + 303f, c.y[c.n - 1], .4f)
        assertEquals(0, w.tangled)
    }

    @Test
    fun `it bends when it is thrown, and does not come apart`() {
        val w = world()
        val s = w.add(Plain(), at())
        w.run(.5f)
        s.grip = Grip.Top
        var behind = 0f
        w.run(.35f) {
            s.pose.y -= 2600 * 3 / 360f
            s.pose.bow = 20f
            val c = s.cloth
            // How far the corners of the top edge are behind its middle.
            behind = maxOf(behind, c.y[0] - c.y[c.nx / 2], c.y[c.nx / 2] - c.y[0])
            for (row in 1..c.ny) {
                val i = row * c.row + c.nx / 2
                val long = kotlin.math.hypot(kotlin.math.hypot(c.x[i] - c.x[i - c.row], c.y[i] - c.y[i - c.row]), c.z[i] - c.z[i - c.row])
                assertTrue("row $row is $long long", long < 303f / c.ny * 1.35f)
            }
        }
        assertTrue("the edge that leads is bent: $behind", behind > 8)
        assertEquals(0, w.tangled)
    }

    @Test
    fun `the lip hangs through in the middle, and swings back after a knock`() {
        val w = world()
        w.run(2f)
        assertEquals(517f, w.lip.at(195f), .5f)
        assertEquals(517f - 35f, w.lip.at(0f), .5f)
        assertEquals(w.lip.at(60f), w.lip.at(330f), .5f)
        w.lip.hit(195f, 141f, -900f)
        var high = 517f
        w.run(.3f) { high = minOf(high, w.lip.at(195f)) }
        assertTrue("it went up to $high", high < 505f)
        w.run(3f)
        assertTrue(w.lip.still)
        assertEquals(517f, w.lip.at(195f), .5f)
    }

    @Test
    fun `a thumb pulls it down where it is, and more there than anywhere else`() {
        val w = world()
        w.run(1f)
        w.run(.5f) { w.lip.tug(100f, 13f) }
        val there = w.lip.at(100f) - (517f - 35f * (2 * 100f / 390f - 1).let { it * it })
        val far = w.lip.at(330f) - (517f - 35f * (2 * 330f / 390f - 1).let { it * it })
        assertTrue("$there there, $far away from it", there > 6 && there > far + 4)
    }

    @Test
    fun `the same at 30, 60 and 120 frames a second`() {
        val ends = listOf(30, 60, 120).map { fps ->
            val w = world()
            val s = w.add(Plain(), at())
            w.lip.hit(195f, 141f, 600f)
            w.gust(195f, 400f, 300f, -900f, 220f, .3f)
            w.run(1f, fps)
            s.pose.x += 30
            s.wake()
            w.run(.5f, fps)
            s.cloth.x + s.cloth.y + FloatArray(20) { w.lip.at(it * 20f) }
        }
        assertArrayEquals(ends[1], ends[0], 0f)
        assertArrayEquals(ends[1], ends[2], 0f)
    }

    @Test
    fun `with motion off everything is where it is to be at once`() {
        val w = world()
        w.flat = true
        val s = w.add(Plain(), at())
        w.lip.hit(195f, 141f, 600f)
        w.gust(195f, 400f, 300f, -900f)
        s.pose.x = 250f
        s.wake()
        w.step(1 / 60f)
        assertEquals(250f - 134f, s.cloth.x[0], .1f)
        assertEquals(517f, w.lip.at(195f), .1f)
        w.run(1.2f)
        assertFalse(w.moving)
    }

    @Test
    fun `timers ring in their order, also when a frame was long`() {
        val w = world()
        val said = ArrayList<String>()
        w.after(40) { said += "b" }
        w.after(10) {
            said += "a"
            w.after(10) { said += "a2" }
        }
        val dropped = w.after(20) { said += "never" }
        w.cancel(dropped)
        w.step(.05f)
        assertEquals(listOf("a", "a2", "b"), said)
        w.after(500) { said += "late" }
        assertEquals(.5, w.nextTimer!!, .001)
        w.wait(.5)
        assertEquals("late", said.last())
    }

    @Test
    fun `a clock that stands still or runs back moves nothing`() {
        val w = world()
        w.step(0f)
        w.step(-1f)
        w.step(Float.NaN)
        assertEquals(0f, w.time, 0f)
    }
}
