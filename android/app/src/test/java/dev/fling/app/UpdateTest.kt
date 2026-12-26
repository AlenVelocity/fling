package dev.fling.app

import dev.fling.app.net.Heard
import dev.fling.app.net.Release
import dev.fling.app.net.isNewer
import dev.fling.app.net.releaseIn
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same as the tests in update.rs, with the file for a phone. */
class UpdateTest {
    private val page = "https://github.com/AlenVelocity/fling/releases"

    private fun answer(tag: String, vararg files: String) = JSONObject()
        .put("tag_name", tag).put("draft", false).put("prerelease", false)
        .put("assets", JSONArray(files.map { JSONObject().put("name", it).put("size", 1) })).toString()

    private fun found(version: String) = Heard().hear(answer("v$version", "Fling_$version.apk"), 0)

    @Test
    fun `versions are numbers`() {
        assertTrue(isNewer("0.10.0", "0.9.1"))
        assertTrue(isNewer("v0.2.1", "0.2.0"))
        assertTrue(isNewer("1.0.0", "0.99.99"))
        assertFalse(isNewer("0.2.1", "0.2.1"))
        assertFalse(isNewer("0.1.0", "0.2.1"))
        for (odd in listOf("", "v", "0.3", "0.3.0.1", "0.3.0-beta", "0.3.x", "+0.3.0", "0.+3.0", " 0.3.0", "0..3", "99999999999.0.0", "vv1.0.0")) {
            assertFalse(odd, isNewer(odd, "0.2.1"))
            assertFalse(odd, isNewer("9.9.9", odd))
        }
    }

    @Test
    fun `the link is the file for a phone`() {
        fun link(vararg files: String) = releaseIn(answer("v0.3.0", *files))!!.link
        assertEquals("$page/download/v0.3.0/Fling_0.3.0.apk", link("Fling_0.3.0_universal.dmg", "Fling_0.3.0.apk", "Fling_0.3.0_x64-setup.exe"))
        // Called something else, one that Android would refuse, and not there at all.
        assertEquals("$page/tag/v0.3.0", link("Fling_0.3.0_arm64.apk"))
        assertNull(link("Fling_0.3.0_test-key.apk"))
        assertNull(link("Fling_0.3.0_universal.dmg"))
        assertNull(link())
    }

    @Test
    fun `an odd answer says nothing`() {
        for (odd in listOf("", "null", "[]", "{}", "<html>", """{"message":"API rate limit exceeded"}""", """{"tag_name":7}""", """{"tag_name":"nightly"}""", """{"tag_name":"../../evil"}"""))
            assertNull(odd, releaseIn(odd))
        assertNull(releaseIn("""{"tag_name":"v0.3.0","prerelease":true}"""))
        assertNull(releaseIn("""{"tag_name":"v0.3.0","draft":true}"""))
        // What was known before stays known.
        assertEquals("0.3.0", found("0.3.0").hear("{}", 5).hear(null, 6).newer("0.2.1")?.version)
    }

    @Test
    fun `it tells only whoever has an older one`() {
        assertEquals("0.3.0", found("0.3.0").newer("0.2.1")?.version)
        assertNull(found("0.3.0").newer("0.3.0"))
        assertNull(found("0.3.0").newer("0.4.0"))
        assertNull(Heard().newer("0.2.1"))
        assertNull(Heard(Release("0.3.0", link = null)).newer("0.2.1"))
    }

    @Test
    fun `later is for one version`() {
        val later = found("0.3.0").copy(later = "0.3.0")
        assertEquals(later.later, later.newer("0.2.1")?.version)
        val next = later.hear(answer("v0.3.1", "Fling_0.3.1.apk"), 0)
        assertNotEquals(next.later, next.newer("0.2.1")?.version)
    }

    @Test
    fun `asks about once a day`() {
        val start = 1_800_000_000_000
        assertTrue(Heard().isDue(start))
        // An answer that says nothing is an answer.
        val answered = Heard().hear("", start)
        assertFalse(answered.isDue(start + Heard.ANSWERED - 1))
        assertTrue(answered.isDue(start + Heard.ANSWERED))
        // Without a connection it can be tried sooner, but not at every turn.
        val unheard = Heard().hear(null, start)
        assertFalse(unheard.isDue(start + Heard.UNHEARD - 1))
        assertTrue(unheard.isDue(start + Heard.UNHEARD))
        // The clock was a year ahead when it was asked.
        assertTrue(Heard().hear("", start + 365 * Heard.ANSWERED).isDue(start))
    }
}
