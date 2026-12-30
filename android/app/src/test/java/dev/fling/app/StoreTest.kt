package dev.fling.app

import dev.fling.app.motion.Angles
import dev.fling.app.net.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which way the computers are, from one launch to the next. */
class StoreTest {
    private val ways = mapOf("pc" to Angles(0.25f, -0.125f), "mac" to Angles(-3.0f, 0.5f))

    @Test
    fun `the ways to the computers are there again at the next launch`() {
        val kept = HashMap<String, Any?>()
        assertEquals(emptyMap<String, Angles>(), Store(prefs(kept)).ways)
        Store(prefs(kept)).ways = ways
        assertEquals(ways, Store(prefs(kept)).ways)
    }

    @Test
    fun `what makes no sense there is left out`() {
        assertEquals(emptyMap<String, Angles>(), Store(prefs(hashMapOf("ways" to "[1"))).ways)
        assertEquals(mapOf("mac" to Angles(1f, 0f)), Store(prefs(hashMapOf("ways" to """{"pc":[1],"mac":[1,0],"old":"x"}"""))).ways)
    }

    @Test
    fun `forgetting a computer forgets the way to it, and no other`() {
        val kept = HashMap<String, Any?>()
        val store = Store(prefs(kept))
        store.ways = ways
        store.rememberPc("pc", "Desk PC", "10.0.0.2", 47800)
        store.rememberPc("mac", "MacBook", "10.0.0.3", 47800)
        store.forgetPc("pc")
        assertEquals(setOf("mac"), Store(prefs(kept)).ways.keys)
        assertEquals(listOf("mac"), store.knownPcs().map { it.id })
    }

    @Test
    fun `calibrations from before are dropped once, and nothing else with them`() {
        val kept = hashMapOf<String, Any?>("calibration_pc_0,0,2560,1440" to "1", "calibration_mac_0,0,3024,1964" to "2", "token_pc" to "aa")
        assertTrue(Store(prefs(kept)).dropCalibrations())
        assertEquals(setOf("token_pc"), kept.keys)
        assertFalse(Store(prefs(kept)).dropCalibrations())
    }
}
