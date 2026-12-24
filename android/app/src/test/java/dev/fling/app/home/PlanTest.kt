package dev.fling.app.home

import dev.fling.app.ui.home.Plan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where things are at home, on the phones it has to look right on. */
class PlanTest {
    private val sizes = listOf(360f to 780f, 390f to 844f, 320f to 680f, 412f to 915f, 700f to 800f, 673f to 841f)
    private val plans = sizes.flatMap { (w, h) -> listOf(1f, 1.3f).map { Plan(w, h, top = 32f, bottom = 24f, font = it) } }

    @Test
    fun `it is what was drawn, on the phone it was drawn for`() {
        val plan = Plan(390f, 844f, top = 32f, bottom = 24f)
        assertEquals(37f, plan.head, 1f)
        assertEquals(517f, plan.home, 1f)
        assertEquals(119f, plan.up, 1f)
        assertEquals(844 - 99f, plan.down, 1f)
        assertEquals(282f, plan.print, .5f)
        assertEquals(185f, plan.apart, 1f)
    }

    @Test
    fun `what is on the front has room between the lip and the row`() {
        for (plan in plans) {
            val name = 31 * plan.font
            val rest = 23 * plan.font + 3 + 6 + 32
            assertTrue("$plan", plan.home + plan.words + name + rest <= plan.height - plan.foot - plan.row + 1)
        }
    }

    @Test
    fun `a print never touches the header, nor the sides`() {
        for (plan in plans) {
            val top = plan.home - plan.print * 1.01f - 27
            assertTrue("$plan: $top", top >= plan.head + plan.headHeight)
            assertTrue("$plan", plan.print <= plan.width - 100)
            assertTrue("$plan: ${plan.print}", plan.print >= 150)
        }
    }

    @Test
    fun `the lip has three places, in this order`() {
        for (plan in plans) {
            assertTrue("$plan", plan.up >= plan.head + plan.headHeight)
            assertTrue("$plan", plan.up + 200 < plan.home)
            assertTrue("$plan", plan.home + 90 < plan.down)
            // What is on the front below it then is 54 high.
            assertTrue("$plan", plan.down + 13 + 54 <= plan.height - plan.bottom)
        }
    }

    @Test
    fun `it hangs deepest at home, and never the wrong way`() {
        val plan = Plan(390f, 844f, top = 32f, bottom = 24f)
        assertEquals(10f, plan.bend(plan.up), .1f)
        assertEquals(35f, plan.bend(plan.home), .1f)
        assertEquals(15f, plan.bend(plan.down), .1f)
        assertEquals(10f, plan.bend(0f), .1f)
        assertEquals(15f, plan.bend(2000f), .1f)
    }

    @Test
    fun `a phone on its side still has a pocket`() {
        val plan = Plan(800f, 360f, top = 24f, bottom = 24f)
        assertTrue(plan.home > plan.up)
        assertTrue(plan.print >= 64)
    }
}
