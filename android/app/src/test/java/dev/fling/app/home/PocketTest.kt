package dev.fling.app.home

import dev.fling.app.ui.home.Entry
import dev.fling.app.ui.home.News
import dev.fling.app.ui.home.PRINT_H
import dev.fling.app.ui.home.PRINT_W
import dev.fling.app.ui.home.Plan
import dev.fling.app.ui.home.Pocket
import dev.fling.app.ui.home.Print
import dev.fling.app.ui.home.Rack
import dev.fling.app.ui.home.Spot
import dev.fling.app.ui.line.LineWorld
import dev.fling.app.ui.line.Look
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** What can be done with the pocket, by a finger that is played here, and what one would see of it. */
class PocketTest {
    private class Plain(val key: String) : Look {
        override val w = PRINT_W
        override val h = PRINT_H
        override val tone = 0x808080
    }

    private val looks = HashMap<String, Look>()
    private fun rack(keys: List<String>, inside: Int = 0) = Rack(keys, keys) { Print(keys[it], looks.getOrPut(keys[it]) { Plain(keys[it]) }, inside = inside) }
    private fun some(n: Int) = rack(List(n) { "p$it" })

    /** A phone, 60 pictures a second. */
    private inner class Phone(n: Int = 8, inside: Int = 0, val plan: Plan = Plan(390f, 844f, top = 32f, bottom = 24f)) {
        val said = ArrayList<News>()
        val world = LineWorld(plan.width, plan.height)
        val pocket = Pocket { said += it }
        var frames = 0

        init {
            pocket.start(world)
            pocket.reach = true
            pocket.show(rack(List(n) { "p$it" }, inside))
            pocket.fit(plan)
            run(1.2f)
            said.clear()
        }

        val sheets get() = world.sheets
        fun sheet(key: String) = sheets.firstOrNull { (it.look as Plain).key == key }
        val front get() = sheets.filter { abs(it.pose.x - 195) < 2 && it.over }.maxByOrNull { it.rank }?.let { (it.look as Plain).key }

        fun frame() {
            world.step(1 / 60f) { pocket.step(world, it) }
            frames++
        }

        fun run(seconds: Float, each: () -> Unit = {}) = repeat((seconds * 60).toInt()) {
            frame()
            each()
        }

        /** Puts a finger down, moves it by so much a frame, and lifts it. */
        fun swipe(x: Float, y: Float, dx: Float, dy: Float, steps: Int, each: () -> Unit = {}, lift: Boolean = true) {
            pocket.down(world, x, y)
            frame()
            for (i in 1..steps) {
                pocket.move(world, x + dx * i, y + dy * i)
                frame()
                each()
            }
            if (lift) pocket.up(world, x + dx * steps, y + dy * steps, dx * 60, dy * 60, false)
        }

        fun tap(x: Float, y: Float) {
            pocket.down(world, x, y)
            run(.08f)
            pocket.up(world, x, y, 0f, 0f, false)
        }

        inline fun <reified T : News> last() = said.filterIsInstance<T>().lastOrNull()
    }

    // ---- who stands there ----

    @Test
    fun `only the front one and two on each side are there, of two thousand`() {
        val p = Phone(2000)
        assertEquals(5, p.sheets.size)
        assertEquals("p0", p.front)
        assertNotNull(p.sheet("p1"))
        assertNotNull(p.sheet("p1999"))
    }

    @Test
    fun `nothing, one, two and three`() {
        assertEquals(0, Phone(0).sheets.size)
        assertEquals(1, Phone(1).sheets.size)
        assertEquals(2, Phone(2).sheets.size)
        assertEquals(3, Phone(3).sheets.size)
    }

    @Test
    fun `everything comes to rest`() {
        val p = Phone()
        p.run(2f)
        assertFalse(p.pocket.busy)
        assertFalse(p.world.moving)
    }

    // ---- leafing ----

    @Test
    fun `a swipe leafs to the next one, all the way round`() {
        val p = Phone(5)
        for (want in listOf("p1", "p2", "p3", "p4", "p0")) {
            p.swipe(300f, 400f, -12f, 0f, 8)
            p.run(.8f)
            assertEquals(want, p.front)
            assertEquals(want, p.last<News.Front>()?.key)
        }
        p.swipe(100f, 400f, 12f, 0f, 8)
        p.run(.8f)
        assertEquals("p4", p.front)
    }

    @Test
    fun `too short a swipe goes back`() {
        val p = Phone()
        p.swipe(300f, 400f, -2f, 0f, 20)
        p.run(.8f)
        assertEquals("p0", p.front)
        assertNull(p.last<News.Front>())
    }

    @Test
    fun `nothing jumps while it is leafed, back and forth and without waiting`() {
        for (n in listOf(3, 4, 5, 8)) {
            val p = Phone(n)
            var before = p.sheets.associate { it.id to it.pose.x }
            var worst = 0f
            val watch = {
                val now = p.sheets.associate { it.id to it.pose.x }
                for ((id, x) in now) before[id]?.let { was ->
                    // Out of sight it may go where it wants.
                    if (abs(was - 195) < 330 && abs(x - 195) < 330) worst = maxOf(worst, abs(x - was))
                }
                before = now
            }
            p.swipe(300f, 400f, -20f, 0f, 6, watch)
            p.run(.1f, watch)
            p.swipe(300f, 400f, -20f, 0f, 6, watch)
            p.run(.05f, watch)
            p.swipe(100f, 400f, 20f, 0f, 6, watch)
            p.run(1f, watch)
            assertTrue("of $n one jumped by $worst", worst < 75)
        }
    }

    @Test
    fun `of two there is no way on after the last`() {
        val p = Phone(2)
        p.swipe(300f, 400f, -20f, 0f, 6)
        p.run(.8f)
        assertEquals("p1", p.front)
        p.swipe(300f, 400f, -20f, 0f, 6)
        p.run(.8f)
        assertEquals("p1", p.front)
        p.swipe(100f, 400f, 20f, 0f, 6)
        p.run(.8f)
        assertEquals("p0", p.front)
    }

    // ---- choosing ----

    @Test
    fun `a tap chooses, in order, and a tap beside the front one leafs`() {
        val p = Phone()
        p.tap(195f, 400f)
        assertEquals(listOf("p0"), p.last<News.Chosen>()?.keys)
        p.tap(375f, 440f)
        p.run(.8f)
        assertEquals("p1", p.front)
        p.tap(195f, 400f)
        assertEquals(listOf("p0", "p1"), p.last<News.Chosen>()?.keys)
        p.run(.3f)
        assertEquals(2, p.sheet("p1")?.number)
        p.tap(195f, 400f)
        assertEquals(listOf("p0"), p.last<News.Chosen>()?.keys)
    }

    @Test
    fun `chosen ones that are no longer there are not chosen`() {
        val p = Phone(4)
        p.pocket.choose("p0")
        p.pocket.choose("p2")
        p.pocket.show(rack(listOf("p1", "p2", "p3")))
        assertEquals(listOf("p2"), p.last<News.Chosen>()?.keys)
    }

    // ---- throwing ----

    @Test
    fun `a flick throws the front one over the header, and the next comes up`() {
        val p = Phone()
        p.swipe(195f, 420f, 0f, -30f, 5)
        assertEquals(listOf("p0"), p.last<News.Thrown>()?.keys)
        var top = 999f
        p.run(.5f) { p.sheet("p0")?.let { top = minOf(top, it.pose.y) } }
        assertTrue("it flew up to $top", top < -100)
        p.run(.8f)
        assertEquals("p1", p.front)
        assertEquals("p1", p.last<News.Front>()?.key)
        assertNull("only once", p.said.filterIsInstance<News.Thrown>().getOrNull(1))
    }

    @Test
    fun `slowly it has to be lifted past the mark`() {
        val p = Phone()
        p.swipe(195f, 420f, 0f, -4f, 30, lift = false)
        assertNotNull(p.last<News.Holding>()?.mark)
        p.pocket.up(p.world, 195f, 300f, 0f, 0f, false)
        assertNull(p.last<News.Thrown>())
        assertNull(p.last<News.Holding>()?.mark)
        p.run(1f)
        assertEquals("p0", p.front)
        p.swipe(195f, 420f, 0f, -4f, 46, lift = false)
        p.pocket.up(p.world, 195f, 420f - 184, 0f, 0f, false)
        assertEquals(listOf("p0"), p.last<News.Thrown>()?.keys)
    }

    @Test
    fun `a print in the hand is where the finger is`() {
        val p = Phone()
        val was = p.sheet("p0")!!.pose.y
        p.swipe(195f, 420f, 0f, -4f, 30, lift = false)
        // The way until it was clear what the finger wants, and the lift, are not in it.
        assertEquals(was - 120, p.sheet("p0")!!.pose.y, 18f)
    }

    @Test
    fun `all that were chosen go, also the one that is not in sight`() {
        val p = Phone(20)
        for (key in listOf("p0", "p7", "p12")) p.pocket.choose(key)
        p.pocket.throwUp()
        assertEquals(listOf("p0", "p7", "p12"), p.last<News.Thrown>()?.keys)
        var most = 0
        p.run(.6f) { most = maxOf(most, listOf("p0", "p7", "p12").count { p.sheet(it) != null && p.sheet(it)!!.pose.y < 200 }) }
        assertTrue("$most were seen to fly", most >= 2)
        p.run(1f)
        assertEquals("p1", p.front)
        assertEquals(emptyList<String>(), p.last<News.Chosen>()?.keys)
    }

    @Test
    fun `without anybody there it stays, and says so`() {
        val p = Phone()
        p.pocket.reach = false
        p.swipe(195f, 420f, 0f, -30f, 5)
        assertEquals(listOf("p0"), p.last<News.Refused>()?.keys)
        assertNull(p.last<News.Thrown>())
        assertFalse(p.pocket.throwUp())
        p.run(1f)
        assertEquals("p0", p.front)
        assertEquals(5, p.sheets.size)
    }

    @Test
    fun `the last one leaves an empty pocket until it is known what comes`() {
        val p = Phone(1)
        p.pocket.throwUp()
        p.pocket.show(rack(emptyList()))
        p.run(1f)
        assertEquals(0, p.sheets.size)
        assertNull(p.last<News.Front>()?.key)
    }

    @Test
    fun `a second swipe throws nothing that has not stood in front`() {
        val p = Phone(3)
        p.swipe(195f, 420f, 0f, -40f, 3)
        assertEquals(listOf("p0"), p.last<News.Thrown>()?.keys)
        // Right away again, before the next one has come.
        p.swipe(195f, 420f, 0f, -40f, 3)
        p.swipe(195f, 420f, 0f, -40f, 3)
        assertEquals(1, p.said.filterIsInstance<News.Thrown>().size)
        p.run(.6f)
        assertEquals("p1", p.front)
        p.swipe(195f, 420f, 0f, -40f, 3)
        assertEquals(listOf("p1"), p.last<News.Thrown>()?.keys)
        for (thrown in p.said.filterIsInstance<News.Thrown>().drop(1)) {
            assertTrue(p.said.indexOf(thrown) > p.said.indexOfFirst { it is News.Front && it.key == thrown.keys[0] })
        }
    }

    @Test
    fun `what comes by itself is not thrown before it was seen`() {
        val p = Phone(3)
        p.pocket.show(rack(listOf("new", "p0", "p1", "p2")), "new")
        assertFalse(p.pocket.throwUp(.5f))
        p.run(.4f)
        assertTrue(p.pocket.throwUp(.5f))
        assertEquals(listOf("new"), p.last<News.Thrown>()?.keys)
    }

    @Test
    fun `the one under the finger goes, also if a newer one comes meanwhile`() {
        val p = Phone(3)
        p.pocket.down(p.world, 195f, 420f)
        p.frame()
        p.pocket.show(rack(listOf("new", "p0", "p1", "p2")), "new")
        for (i in 1..5) {
            p.pocket.move(p.world, 195f, 420f - 40 * i)
            p.frame()
        }
        p.pocket.up(p.world, 195f, 220f, 0f, -2400f, false)
        assertEquals(listOf("p0"), p.last<News.Thrown>()?.keys)
    }

    @Test
    fun `what joins the hand behind the same front one is not thrown before it was seen`() {
        val p = Phone(3)
        p.pocket.show(rack(listOf("a")), "a", Entry.Fall, lot = 1)
        p.run(1f)
        p.pocket.show(rack(listOf("b", "a")), lot = 2)
        assertEquals("the same is in front", "a", p.front)
        assertFalse(p.pocket.throwUp(.5f))
        assertNull(p.last<News.Thrown>())
        p.run(.4f)
        assertTrue(p.pocket.throwUp(.5f))
        assertEquals(listOf("b", "a"), p.last<News.Thrown>()?.keys)
    }

    @Test
    fun `what is thrown is told with what stood there, also if some of it has gone meanwhile`() {
        val p = Phone(3)
        p.pocket.choose("p0")
        p.pocket.choose("p1")
        p.pocket.down(p.world, 195f, 420f)
        p.frame()
        // One of them was deleted on the phone.
        p.pocket.show(rack(listOf("p1", "p2")))
        for (i in 1..5) {
            p.pocket.move(p.world, 195f, 420f - 40 * i)
            p.frame()
        }
        p.pocket.up(p.world, 195f, 220f, 0f, -2400f, false)
        val thrown = p.last<News.Thrown>()!!
        assertEquals(listOf("p0", "p1"), thrown.keys)
        assertEquals(listOf("p0", "p1", "p2"), thrown.from)
    }

    @Test
    fun `what was chosen before has nothing to do with what is in the hand`() {
        val p = Phone(3)
        p.pocket.choose("p0")
        p.pocket.show(rack(listOf("p0", "other")), "p0", Entry.Fall, lot = 2)
        assertEquals(emptyList<String>(), p.last<News.Chosen>()?.keys)
        p.run(1.5f)
        p.pocket.throwUp()
        assertEquals(listOf("p0", "other"), p.last<News.Thrown>()?.keys)
    }

    @Test
    fun `what was caught before stands behind the hand, and goes by itself`() {
        val p = Phone(3)
        p.pocket.show(rack(listOf("a", "b", "old", "older")), "a", Entry.Fall, lot = 2)
        p.run(1.5f)
        assertEquals("two weigh a little", 6f, p.world.lip.load, .5f)
        p.pocket.turn(1)
        p.pocket.turn(1)
        p.run(1f)
        assertEquals("old", p.front)
        assertEquals("it is alone", 0f, p.world.lip.load, .5f)
        p.pocket.throwUp()
        assertEquals(listOf("old"), p.last<News.Thrown>()?.keys)
        p.pocket.show(rack(listOf("a", "b", "older")), null, lot = 2)
        p.run(1f)
        p.pocket.turn(if (p.front == "older") 1 else 0)
        p.run(1f)
        p.pocket.throwUp()
        assertEquals(listOf("a", "b"), p.last<News.Thrown>()?.keys)
    }

    @Test
    fun `one that is large flies, and then stands there until it has arrived`() {
        val p = Phone(1, inside = 40)
        p.pocket.throwUp()
        p.pocket.locked = true
        p.pocket.show(rack(listOf("p0"), 40), lot = 1)
        p.run(1.2f)
        assertEquals("p0", p.front)
        assertFalse("not twice", p.pocket.throwUp())
        p.swipe(195f, 420f, 0f, -30f, 5)
        assertEquals(1, p.said.filterIsInstance<News.Thrown>().size)
    }

    @Test
    fun `the foot of a print is never to be seen, however far the lip hangs`() {
        val plans = listOf(360f to 780f, 320f to 680f, 700f to 800f).map { (w, h) -> Plan(w, h, top = 32f, bottom = 24f, font = if (w < 340) 1.3f else 1f) }
        for (plan in plans) {
            for (inside in listOf(1, 40, 4000)) {
                val p = Phone(1, inside, plan)
                assertTrue("$plan, $inside", p.sheet("p0")!!.pose.y + plan.tall > p.world.lip.level + 2)
            }
            val p = Phone(8, plan = plan)
            repeat(6) {
                p.pocket.choose("p$it")
                p.run(.8f)
                assertTrue("$plan, ${it + 1} chosen", p.sheet("p0")!!.pose.y + plan.tall > p.world.lip.level + 2)
            }
        }
    }

    @Test
    fun `however much hangs from the lip, it is known to be at home`() {
        for (inside in listOf(1, 40, 4000)) {
            val p = Phone(1, inside)
            p.run(1f)
            val lip = p.world.lip
            assertTrue("$inside weigh something", lip.load > 5)
            assertEquals("$inside", p.plan.home, lip.at(195f) - lip.load, 1f)
        }
    }

    // ---- what comes ----

    @Test
    fun `what was caught falls in from above, once`() {
        val p = Phone()
        p.pocket.show(rack(listOf("new")), "new", Entry.Fall, lot = 1)
        val way = ArrayList<Float>()
        p.run(1f) { p.sheet("new")?.let { way += it.pose.y } }
        assertTrue("from above", way.first() < -200)
        assertEquals(1, p.said.count { it is News.Landed })
        assertEquals("new", p.front)
        assertEquals(1, p.sheets.size)
    }

    @Test
    fun `what comes back turns round in the air`() {
        val p = Phone()
        p.pocket.throwUp()
        p.run(.1f)
        val there = p.sheet("p0")!!.pose.y
        p.pocket.show(some(8), "p0", Entry.Fall)
        p.frame()
        assertEquals("it went on from where it was", there, p.sheet("p0")!!.pose.y, 40f)
        p.run(1.2f)
        assertEquals("p0", p.front)
        assertEquals(5, p.sheets.size)
    }

    @Test
    fun `something new while a print is in the hand waits until it is put back`() {
        val p = Phone()
        p.swipe(195f, 420f, 0f, -4f, 20, lift = false)
        p.pocket.show(rack(listOf("new")), "new", Entry.Fall)
        p.run(.2f)
        assertNull(p.sheet("new"))
        p.pocket.up(p.world, 195f, 340f, 0f, 0f, false)
        p.run(1f)
        assertEquals("new", p.front)
    }

    // ---- the lip ----

    @Test
    fun `pulled down far enough it asks for the clipboard`() {
        val p = Phone()
        p.swipe(195f, 650f, 0f, 5f, 10)
        assertNull(p.last<News.Pulled>())
        p.swipe(195f, 600f, 0f, 5f, 20)
        assertNotNull(p.last<News.Pulled>())
        assertEquals(listOf(false, true, null), p.said.filterIsInstance<News.Pulling>().map { it.far }.takeLast(3))
        p.run(1.5f)
        assertEquals(p.plan.home, p.world.lip.at(195f), 1f)
    }

    @Test
    fun `it goes up for a page, is dragged down again, and says that it is shut`() {
        val p = Phone()
        p.pocket.raise()
        p.run(1.2f)
        assertEquals(p.plan.up, p.world.lip.at(195f), 1f)
        p.swipe(195f, 125f, 0f, 8f, 3)
        p.run(1f)
        assertEquals("not far enough", p.plan.up, p.world.lip.at(195f), 1f)
        p.swipe(195f, 125f, 0f, 10f, 9)
        assertNotNull(p.last<News.Shut>())
        p.run(1.5f)
        assertEquals(p.plan.home, p.world.lip.at(195f), 1f)
        assertEquals("p0", p.front)
    }

    @Test
    fun `a page that is pushed back up fast stays below what is written above it`() {
        val p = Phone()
        p.pocket.raise()
        p.run(1.2f)
        var least = Float.MAX_VALUE
        for ((far, speed) in listOf(0f to -3000f, 30f to -3000f, 200f to -3000f, -12f to -1500f)) {
            p.pocket.down(p.world, 195f, 125f)
            for (y in listOf(20f, 200f, far)) {
                p.pocket.move(p.world, 195f, 125f + y)
                p.frame()
            }
            p.pocket.up(p.world, 195f, 125f + far, 0f, speed, false)
            p.run(1.2f) { least = minOf(least, p.world.lip.at(195f)) }
            assertNull("pushed back is not shut", p.last<News.Shut>())
            assertEquals(p.plan.up, p.world.lip.at(195f), 1f)
        }
        assertTrue("$least above ${p.plan.up}", least > p.plan.up - 16)
    }

    @Test
    fun `it turns round half way`() {
        val p = Phone()
        p.pocket.raise()
        p.run(.12f)
        val there = p.world.lip.at(195f)
        assertTrue(there < p.plan.home - 40 && there > p.plan.up + 40)
        p.pocket.home()
        p.frame()
        assertEquals(there, p.world.lip.at(195f), 40f)
        p.run(1.5f)
        assertEquals(p.plan.home, p.world.lip.at(195f), 1f)
    }

    // ---- the library ----

    private val tile = Spot(20f, 260f, 111f, 111f)

    @Test
    fun `the prints fly to their tiles, and come back from there`() {
        val p = Phone()
        p.pocket.spread(mapOf("p0" to tile))
        p.run(.37f)
        val s = p.sheet("p0")!!
        // The picture without its border covers the tile.
        val w = PRINT_W * s.pose.kx
        assertEquals(tile.x, s.pose.x - w / 2 + s.crop[0] * w, 1f)
        assertEquals(tile.w, s.crop[2] * w, 1f)
        assertEquals(tile.y, s.pose.y + s.crop[1] * PRINT_H * s.pose.ky, 1f)
        assertNotNull(p.last<News.Spread>())
        p.run(1f)
        assertEquals("the tile itself is there now", 0, p.sheets.size)

        p.pocket.gather(rack(listOf("p3", "p5")), "p3", mapOf("p3" to tile), lot = 2)
        p.frame()
        assertEquals(tile.w, p.sheet("p3")!!.let { it.crop[2] * PRINT_W * it.pose.kx }, 1f)
        p.run(1.5f)
        assertEquals("p3", p.front)
        assertEquals(1f, p.sheet("p3")!!.crop[2], .001f)
        assertEquals("two weigh a little", p.plan.home + 6, p.world.lip.at(195f), 1f)
    }

    @Test
    fun `without tiles it opens as well`() {
        val p = Phone()
        p.pocket.spread(emptyMap())
        p.run(1f)
        assertNotNull(p.last<News.Spread>())
        assertEquals(0, p.sheets.size)
        assertEquals(p.plan.down, p.world.lip.at(195f), 1f)
        // Its lip is dragged up again.
        p.swipe(195f, 740f, 0f, -10f, 8)
        assertNotNull(p.last<News.Shut>())
    }

    // ---- motion off ----

    @Test
    fun `with motion off all of it works, and nothing flies`() {
        val p = Phone()
        p.world.flat = true
        p.pocket.throwUp()
        p.frame()
        p.frame()
        assertEquals("p1", p.front)
        p.pocket.raise()
        p.frame()
        p.frame()
        assertEquals(p.plan.up, p.world.lip.at(195f), .5f)
        p.pocket.home()
        p.pocket.show(rack(listOf("new")), "new", Entry.Fall)
        p.frame()
        p.frame()
        assertEquals("new", p.front)
        assertEquals(p.plan.home, p.world.lip.at(195f), .5f)
    }
}
