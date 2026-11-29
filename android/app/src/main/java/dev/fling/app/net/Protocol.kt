package dev.fling.app.net

import org.json.JSONArray
import org.json.JSONObject
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The messages of PROTOCOL.md, as plain JSON strings.
 *
 * Every function here returns the text of one message, ready to send. There
 * is no clever serialisation: each message is built field by field so it can
 * be compared with the examples in PROTOCOL.md at a glance.
 */
object Protocol {
    const val VERSION = 1

    /** What the phone searches the network for. */
    const val SERVICE_TYPE = "_fling._tcp"
    const val DEFAULT_PORT = 47800

    /** Size of the pieces a file is sent in. */
    const val CHUNK_SIZE = 256 * 1024

    // ---- section 3: handshake ------------------------------------------------

    fun auth(deviceId: String, token: String, nonce: String): String = JSONObject()
        .put("type", "auth")
        .put("protocol", VERSION)
        .put("device_id", deviceId)
        .put("proof", proof(token, nonce))
        .toString()

    fun pairRequest(deviceId: String, deviceName: String): String = JSONObject()
        .put("type", "pair_request")
        .put("protocol", VERSION)
        .put("device_id", deviceId)
        .put("device_name", deviceName)
        .toString()

    fun pairConfirm(code: String): String = JSONObject()
        .put("type", "pair_confirm")
        .put("code", code)
        .toString()

    /**
     * Proves the phone knows the token without sending it: HMAC-SHA256,
     * keyed with the token's text, over the nonce's text, as lowercase hex.
     */
    fun proof(token: String, nonce: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(token.toByteArray(Charsets.US_ASCII), "HmacSHA256"))
        return mac.doFinal(nonce.toByteArray(Charsets.US_ASCII)).toHex()
    }

    // ---- section 4: aim, calibrate, throw, pull ---------------------------------

    fun aim(x: Float, y: Float): String = JSONObject()
        .put("type", "aim")
        .put("x", x.toDouble())
        .put("y", y.toDouble())
        .toString()

    fun aimOff(): String = """{"type":"aim_off"}"""

    /** [display] is a display id, or null to remove the target. */
    fun calibrate(display: Int?): String = JSONObject()
        .put("type", "calibrate")
        .put("display", display ?: JSONObject.NULL)
        .toString()

    fun throwText(id: String, aim: Pair<Float, Float>?, speed: Float, text: String): String =
        throwHeader(id, aim, speed, JSONObject().put("kind", "text").put("text", text))

    fun throwUrl(id: String, aim: Pair<Float, Float>?, speed: Float, url: String): String =
        throwHeader(id, aim, speed, JSONObject().put("kind", "url").put("url", url))

    /** For pictures and files. The bytes follow as binary frames. */
    fun throwBlob(id: String, aim: Pair<Float, Float>?, speed: Float, isImage: Boolean, name: String, mime: String, size: Long): String =
        throwHeader(
            id, aim, speed,
            JSONObject()
                .put("kind", if (isImage) "image" else "file")
                .put("name", name)
                .put("mime", mime)
                .put("size", size),
        )

    private fun throwHeader(id: String, aim: Pair<Float, Float>?, speed: Float, item: JSONObject): String = JSONObject()
        .put("type", "throw")
        .put("id", id)
        .put("aim", pointOrNull(aim))
        .put("speed", speed.toDouble())
        .put("item", item)
        .toString()

    fun throwEnd(id: String, sha256: String): String = JSONObject()
        .put("type", "throw_end")
        .put("id", id)
        .put("sha256", sha256)
        .toString()

    fun throwCancel(id: String): String = JSONObject()
        .put("type", "throw_cancel")
        .put("id", id)
        .toString()

    fun pull(id: String, aim: Pair<Float, Float>?): String = JSONObject()
        .put("type", "pull")
        .put("id", id)
        .put("aim", pointOrNull(aim))
        .toString()

    /**
     * Sent while the Grab button is held: where the marker is, and the box
     * being drawn with the thumb, if any.
     */
    fun grabAim(x: Float, y: Float, box: DeskBox?): String = JSONObject()
        .put("type", "grab_aim")
        .put("x", x.toDouble())
        .put("y", y.toDouble())
        .put("box", boxOrNull(box))
        .toString()

    fun grabOff(): String = """{"type":"grab_off"}"""

    /** The button was let go: take what is outlined, or the box. */
    fun grab(id: String, aim: Pair<Float, Float>?, box: DeskBox?): String = JSONObject()
        .put("type", "grab")
        .put("id", id)
        .put("aim", pointOrNull(aim))
        .put("box", boxOrNull(box))
        .toString()

    private fun boxOrNull(box: DeskBox?): Any =
        if (box == null) JSONObject.NULL
        else JSONObject()
            .put("x", box.x.toDouble())
            .put("y", box.y.toDouble())
            .put("width", box.width.toDouble())
            .put("height", box.height.toDouble())

    private fun pointOrNull(point: Pair<Float, Float>?): Any =
        if (point == null) JSONObject.NULL
        else JSONObject().put("x", point.first.toDouble()).put("y", point.second.toDouble())

    // ---- section 2: displays --------------------------------------------------

    fun parseDisplays(array: JSONArray?): List<PcDisplay> {
        if (array == null) return emptyList()
        return (0 until array.length()).map { i ->
            val d = array.getJSONObject(i)
            PcDisplay(
                id = d.getInt("id"),
                x = d.getInt("x"),
                y = d.getInt("y"),
                width = d.getInt("width"),
                height = d.getInt("height"),
                scale = d.optDouble("scale", 1.0),
                primary = d.optBoolean("primary", false),
            )
        }
    }
}

/** One of the PC's monitors, in desktop pixels. */
data class PcDisplay(
    val id: Int,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val scale: Double,
    val primary: Boolean,
) {
    val centerX: Float get() = x + width / 2f
    val centerY: Float get() = y + height / 2f
}

/**
 * A box on the PC's desk, in desktop pixels. Width and height may be
 * negative when it was drawn up or to the left; the PC sorts that out.
 */
data class DeskBox(val x: Float, val y: Float, val width: Float, val height: Float)

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
