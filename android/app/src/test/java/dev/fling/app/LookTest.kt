package dev.fling.app

import android.content.SharedPreferences
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import dev.fling.app.net.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/** What a phone keeps, and that the screen follows it. Fling is yellow until somebody asks for the dark. */
class LookTest {
    /** What a phone keeps, in memory. */
    private fun prefs(kept: MutableMap<String, Any?>): SharedPreferences {
        val loader = javaClass.classLoader
        lateinit var editor: SharedPreferences.Editor
        editor = Proxy.newProxyInstance(loader, arrayOf(SharedPreferences.Editor::class.java)) { _, method, args ->
            if (method.name.startsWith("put")) kept[args[0] as String] = args[1]
            if (method.name == "remove") kept -= args[0] as String
            if (method.name == "apply") null else editor
        } as SharedPreferences.Editor
        return Proxy.newProxyInstance(loader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            if (method.name == "edit") editor else kept[args[0] as String] ?: args[1]
        } as SharedPreferences
    }

    @Test
    fun `it is yellow on a new phone and after an update`() {
        assertFalse(Store(prefs(HashMap())).dark)
        // Somebody who has used it since before there was a choice.
        assertFalse(Store(prefs(hashMapOf("device_id" to "a", "motion_gestures" to false))).dark)
    }

    @Test
    fun `the choice is kept, both ways`() {
        val kept = HashMap<String, Any?>()
        Store(prefs(kept)).dark = true
        assertTrue(Store(prefs(kept)).dark)
        Store(prefs(kept)).dark = false
        assertFalse(Store(prefs(kept)).dark)
    }

    /** The first computer has just been paired, and the button said "Add computer" on. */
    @Test
    fun `what is drawn from a pairing is drawn again when it is kept and when it is forgotten`() {
        val store = Store(prefs(HashMap()))
        val known by derivedStateOf { store.tokenFor("mac") != null }
        assertFalse(known)
        store.saveToken("mac", "00ff")
        assertTrue(known)
        store.forgetToken("mac")
        assertFalse(known)
    }

    @Test
    fun `nothing asks the phone whether it is dark`() {
        val main = File("src/main")
        assertTrue(main.isDirectory)
        val asks = Regex("isSystemInDarkTheme|UI_MODE_NIGHT|isNightModeActive|SystemBarStyle\\.auto")
        assertEquals(emptyList<File>(), main.walk().filter { it.extension == "kt" && asks.containsMatchIn(it.readText()) }.toList())
        assertEquals(emptyList<File>(), File(main, "res").listFiles()!!.filter { "night" in it.name })
    }
}
