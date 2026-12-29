package dev.fling.app.net

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import dev.fling.app.motion.Angles
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * The few things Fling remembers between launches: who this phone is, the
 * token for each computer it has paired with (PROTOCOL.md section 3), where
 * each of those computers was last reached, and which way they are.
 */
class Store(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("fling", Context.MODE_PRIVATE))

    /** A random id made on first launch. It is how a computer recognises this phone. */
    val deviceId: String
        get() {
            prefs.getString("device_id", null)?.let { return it }
            val fresh = UUID.randomUUID().toString().replace("-", "")
            prefs.edit().putString("device_id", fresh).apply()
            return fresh
        }

    /** Goes up with every token kept or forgotten. What is drawn from [tokenFor] is drawn again then. */
    private var tokens by mutableIntStateOf(0)

    fun tokenFor(pcId: String): String? {
        tokens
        return prefs.getString("token_$pcId", null)
    }

    fun saveToken(pcId: String, token: String) {
        prefs.edit().putString("token_$pcId", token).apply()
        tokens++
    }

    fun forgetToken(pcId: String) {
        prefs.edit().remove("token_$pcId").apply()
        tokens++
    }

    /**
     * False when the person chose buttons over moving the phone: flicks and
     * yanks are then ignored, and nothing is aimed by pointing.
     */
    var motionGestures: Boolean
        get() = prefs.getBoolean("motion_gestures", true)
        set(value) {
            prefs.edit().putBoolean("motion_gestures", value).apply()
        }

    /**
     * Fling is yellow for everybody who has not asked for the dark, whatever
     * the phone itself is set to.
     */
    var dark: Boolean
        get() = prefs.getBoolean("dark", false)
        set(value) {
            prefs.edit().putBoolean("dark", value).apply()
        }

    /** Which way each computer is, by its id, as angles from one to the next (motion/Room.kt). */
    var ways: Map<String, Angles>
        get() {
            val saved = runCatching { JSONObject(prefs.getString("ways", null) ?: "{}") }.getOrNull() ?: return emptyMap()
            return saved.keys().asSequence().mapNotNull { id ->
                val one = saved.optJSONArray(id) ?: return@mapNotNull null
                val yaw = one.optDouble(0).toFloat()
                val pitch = one.optDouble(1).toFloat()
                if (yaw.isFinite() && pitch.isFinite()) id to Angles(yaw, pitch) else null
            }.toMap()
        }
        set(value) {
            val all = JSONObject()
            for ((id, way) in value) all.put(id, JSONArray().put(way.yaw.toDouble()).put(way.pitch.toDouble()))
            prefs.edit().putString("ways", all.toString()).apply()
        }

    /**
     * Before 0.2.2 a direction was kept for every screen, measured against
     * the compass. Those are of no use any more. True the one time that there
     * were some, so that it can be said.
     */
    fun dropCalibrations(): Boolean {
        val old = prefs.all.keys.filter { it.startsWith("calibration_") }
        if (old.isEmpty()) return false
        prefs.edit().also { edit -> old.forEach(edit::remove) }.apply()
        return true
    }

    /**
     * The computers this phone has linked with, each with the address that
     * last worked. They are tried at every launch, so a computer the
     * network search misses is still found.
     */
    fun knownPcs(): List<FoundPc> {
        val saved = runCatching { JSONArray(prefs.getString("known_pcs", "[]")) }.getOrNull() ?: return emptyList()
        return (0 until saved.length()).mapNotNull { i ->
            val pc = saved.optJSONObject(i) ?: return@mapNotNull null
            val id = pc.optString("id")
            val host = pc.optString("host")
            val port = pc.optInt("port")
            if (id.isEmpty() || host.isEmpty() || port !in 1..65535) null
            else FoundPc(id, pc.optString("name", host), listOf(host), port)
        }
    }

    /** Remembers that the computer [id] answered at [host]:[port]. */
    fun rememberPc(id: String, name: String, host: String, port: Int) {
        if (id.isEmpty() || host.isEmpty()) return
        val all = knownPcs().filter { it.id != id } + FoundPc(id, name, listOf(host), port)
        val saved = JSONArray()
        for (pc in all) {
            saved.put(JSONObject().put("id", pc.id).put("name", pc.name).put("host", pc.hosts.first()).put("port", pc.port))
        }
        prefs.edit().putString("known_pcs", saved.toString()).apply()
    }

    /** Forgets the computer [id]: its token, where it was reached and which way it is. */
    fun forgetPc(id: String) {
        val left = knownPcs().filter { it.id != id }
        prefs.edit().remove("known_pcs").apply()
        for (pc in left) rememberPc(pc.id, pc.name, pc.hosts.first(), pc.port)
        forgetToken(id)
        if (id in ways) ways -= id
        if (lastTarget == id) lastTarget = null
    }

    /** The computer things were last sent to, so the app opens aimed at it. */
    var lastTarget: String?
        get() = prefs.getString("last_target", null)
        set(value) {
            prefs.edit().putString("last_target", value).apply()
        }

    /** What is known of a newer Fling (Update.kt). */
    var heard: Heard
        get() = Heard(
            latest = prefs.getString("update_version", null)?.let { Release(it, prefs.getString("update_link", null)) },
            later = prefs.getString("update_later", null),
            notBefore = prefs.getLong("update_not_before", 0),
        )
        set(value) {
            prefs.edit().putString("update_version", value.latest?.version).putString("update_link", value.latest?.link)
                .putString("update_later", value.later).putLong("update_not_before", value.notBefore).apply()
        }

    /** An address typed by hand, for a computer the network search cannot find. */
    var manualAddress: String?
        get() = prefs.getString("manual_address", null)
        set(value) {
            prefs.edit().putString("manual_address", value).apply()
        }
}
