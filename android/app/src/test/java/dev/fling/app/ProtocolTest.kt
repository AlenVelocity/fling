package dev.fling.app

import dev.fling.app.net.Protocol
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
    fun `an uncalibrated throw sends aim as null, not as a missing field`() {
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
}
