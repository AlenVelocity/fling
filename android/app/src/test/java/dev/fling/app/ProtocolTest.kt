package dev.fling.app

import dev.fling.app.net.LinkState
import dev.fling.app.net.Protocol
import dev.fling.app.net.smallEnough
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks the phone's messages against the examples in PROTOCOL.md. */
class ProtocolTest {

    @Test
    fun `the proof is HMAC-SHA256 of the nonce text`() {
        // RFC 4231, test case 2. The PC's own tests use the same vector, so
        // the two sides are known to agree.
        assertEquals(
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
            Protocol.proof(token = "Jefe", nonce = "what do ya want for nothing?"),
        )
    }

    @Test
    fun `auth carries the protocol version, the device and a 64 character proof`() {
        val msg = JSONObject(Protocol.auth("c0ffee", "ab".repeat(32), "5b1e0c7a9d3f48e2a6c4b8d07f1e2a39"))
        assertEquals("auth", msg.getString("type"))
        assertEquals(1, msg.getInt("protocol"))
        assertEquals("c0ffee", msg.getString("device_id"))
        assertTrue(Regex("[0-9a-f]{64}").matches(msg.getString("proof")))
    }

    @Test
    fun `another version is told so, and the person which of the two is behind`() {
        val said = JSONObject(Protocol.otherVersion())
        assertEquals("error" to "protocol", said.getString("type") to said.getString("code"))
        assertEquals("This phone needs a newer Fling.", LinkState.Outdated("ALEN-PC", phoneIsOlder = true).words)
        assertEquals("ALEN-PC needs a newer Fling.", LinkState.Outdated("ALEN-PC", phoneIsOlder = false).words)
    }

    @Test
    fun `pairing messages have the documented fields`() {
        val request = JSONObject(Protocol.pairRequest("c0ffee", "Galaxy Z Fold7"))
        assertEquals("pair_request", request.getString("type"))
        assertEquals(1, request.getInt("protocol"))
        assertEquals("Galaxy Z Fold7", request.getString("device_name"))

        val confirm = JSONObject(Protocol.pairConfirm("483920"))
        assertEquals("pair_confirm", confirm.getString("type"))
        assertEquals("483920", confirm.getString("code"))
    }

    @Test
    fun `a thrown link looks like the example`() {
        val msg = JSONObject(Protocol.throwUrl("t7", 3410.5f to 688f, 0.62f, "https://example.com/"))
        assertEquals("throw", msg.getString("type"))
        assertEquals("t7", msg.getString("id"))
        assertEquals(3410.5, msg.getJSONObject("aim").getDouble("x"), 0.001)
        assertEquals(688.0, msg.getJSONObject("aim").getDouble("y"), 0.001)
        assertEquals(0.62, msg.getDouble("speed"), 0.001)
        assertEquals("url", msg.getJSONObject("item").getString("kind"))
        assertEquals("https://example.com/", msg.getJSONObject("item").getString("url"))
    }

    @Test
    fun `a throw that is aimed nowhere sends aim as null, not as a missing field`() {
        val msg = JSONObject(Protocol.throwText("t1", null, 0f, "hi"))
        assertTrue(msg.has("aim"))
        assertTrue(msg.isNull("aim"))
        assertEquals("text", msg.getJSONObject("item").getString("kind"))
    }

    @Test
    fun `a file and a picture differ only in kind`() {
        val file = JSONObject(Protocol.throwBlob("t2", null, 0.5f, isImage = false, "a.pdf", "application/pdf", 48213)).getJSONObject("item")
        val picture = JSONObject(Protocol.throwBlob("t3", null, 0.5f, isImage = true, "b.jpg", "image/jpeg", 990112)).getJSONObject("item")
        assertEquals("file", file.getString("kind"))
        assertEquals(48213L, file.getLong("size"))
        assertEquals("image", picture.getString("kind"))
        assertEquals("image/jpeg", picture.getString("mime"))
    }

    @Test
    fun `a small picture goes along when there is one and is left out when there is not`() {
        fun item(thumb: String?) =
            JSONObject(Protocol.throwBlob("t4", null, 0.5f, isImage = true, "b.jpg", "image/jpeg", 990112, thumb)).getJSONObject("item")
        assertEquals("data:image/jpeg;base64,/9j/4AAQ", item("data:image/jpeg;base64,/9j/4AAQ").getString("thumb"))
        assertFalse(item(null).has("thumb"))
        assertEquals(990112L, item(null).getLong("size"))
    }

    @Test
    fun `the small picture steps its quality down until it fits`() {
        val tried = mutableListOf<Int>()
        // 720 bytes for every point of quality, so the first ones are too long.
        val address = smallEnough { quality -> tried += quality; ByteArray(quality * 720) }!!
        assertEquals(listOf(82, 68, 52, 36, 22).take(tried.size), tried)
        assertTrue(tried.size > 1)
        assertTrue(address.startsWith("data:image/jpeg;base64,"))
        assertTrue(address.length <= 64 * 1024)
        assertNull(smallEnough { ByteArray(70_000) })
    }

    @Test
    fun `calibrate uses null to remove the target`() {
        assertEquals(1, JSONObject(Protocol.calibrate(1)).getInt("display"))
        assertTrue(JSONObject(Protocol.calibrate(null)).isNull("display"))
        assertEquals("aim_off", JSONObject(Protocol.aimOff()).getString("type"))
    }

    @Test
    fun `the display list is read as the PC sends it`() {
        val displays = Protocol.parseDisplays(
            JSONArray(
                """[
                  { "id": 0, "x": -1440, "y": -449, "width": 1440, "height": 2560, "scale": 1.0, "primary": false },
                  { "id": 1, "x": 0, "y": 0, "width": 2560, "height": 1440, "scale": 1.25, "primary": true }
                ]""",
            ),
        )
        assertEquals(2, displays.size)
        assertEquals(-720f, displays[0].centerX, 0.01f)
        assertEquals(831f, displays[0].centerY, 0.01f)
        assertEquals(1.25, displays[1].scale, 0.001)
        assertTrue(displays[1].primary)
        assertTrue(Protocol.parseDisplays(null).isEmpty())
    }

    @Test
    fun `a folder is announced, sent file by file and closed as documented`() {
        val msg = JSONObject(Protocol.throwFolder("t8", null, 0.7f, "Lisbon", 214, 1812390213, listOf("data:image/jpeg;base64,AA")))
        assertEquals("throw", msg.getString("type"))
        assertTrue(msg.has("aim") && msg.isNull("aim"))
        val item = msg.getJSONObject("item")
        assertEquals("folder", item.getString("kind"))
        assertEquals("Lisbon", item.getString("name"))
        assertEquals(214, item.getInt("count"))
        assertEquals(1812390213, item.getLong("size"))
        assertEquals("data:image/jpeg;base64,AA", item.getJSONArray("peek").getString(0))
        assertFalse(JSONObject(Protocol.throwFolder("t8", null, 0.7f, "Lisbon", 1, 1, emptyList())).getJSONObject("item").has("peek"))

        fun fields(text: String) = JSONObject(text).let { o -> o.keys().asSequence().associateWith { o.get(it).toString() } }
        fun same(documented: String, ours: String) = assertEquals(fields(documented), fields(ours))
        same("""{ "type": "folder_file", "id": "t8", "path": "Day 2/IMG_2041.jpg", "size": 3120443 }""", Protocol.folderFile("t8", "Day 2/IMG_2041.jpg", 3120443))
        same("""{ "type": "folder_file_end", "id": "t8", "sha256": "ab" }""", Protocol.folderFileEnd("t8", "ab"))
        same("""{ "type": "throw_end", "id": "t8", "files": 213 }""", Protocol.folderEnd("t8", 213))
        same("""{ "type": "set_landing", "landing": "flock" }""", Protocol.setLanding("flock"))
    }

    @Test
    fun `trying a landing says where and how hard, like a throw`() {
        val tried = JSONObject(Protocol.tryLanding("flock", null, 0.5f))
        assertEquals("set_landing", tried.getString("type"))
        assertTrue(tried.getBoolean("try") && tried.has("aim") && tried.isNull("aim"))
        assertEquals(0.5, tried.getDouble("speed"), 1e-6)
        assertEquals(3.0, JSONObject(Protocol.tryLanding("flock", 3f to 4f, 0.5f)).getJSONObject("aim").getDouble("x"), 1e-6)
    }

    @Test
    fun `a computer that lists no features has none`() {
        assertEquals(setOf("folder", "landing"), Protocol.parseFeatures(JSONArray("""["folder", "landing"]""")))
        assertTrue(Protocol.parseFeatures(null).isEmpty())
    }

    @Test
    fun `what peeks out of a folder has a tighter limit than a thumb`() {
        val sizes = mapOf(82 to 40_000, 68 to 30_000, 52 to 17_000, 36 to 9_000, 22 to 5_000)
        assertTrue(smallEnough(24 * 1024) { ByteArray(sizes.getValue(it)) }!!.length in 20_000..24 * 1024)
    }
}
