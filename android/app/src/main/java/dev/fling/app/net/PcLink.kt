package dev.fling.app.net

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import dev.fling.app.Held
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Where the connection to one computer stands. The screen is drawn from this. */
sealed interface LinkState {
    /** Not connected: not reached yet, or the connection ended. */
    data object Searching : LinkState

    data class Connecting(val pcName: String) : LinkState

    /** Connected, but this phone has no token for that PC. */
    data class NeedsPairing(val pcName: String, val message: String? = null) : LinkState

    /** The PC is showing a code and waiting for it to be typed here. */
    data class EnteringCode(val pcName: String, val message: String? = null) : LinkState

    data class Linked(val pcName: String) : LinkState
}

/** What [PcLink] reports. Every call arrives on the main thread. */
interface LinkEvents {
    fun onLinkState(state: LinkState)
    fun onDisplays(displays: List<PcDisplay>)

    /** The card touched down on the PC screen. */
    fun onLanded(throwId: String)
    fun onThrowResult(throwId: String, ok: Boolean, error: String?)
    /** [grabbed] is true when this answers a grab, not a clipboard pull. */
    fun onPulled(items: List<Held>, grabbed: Boolean)
    fun onPullFailed()

    /** While Grab is held: what letting go would take. See PROTOCOL.md. */
    fun onGrabTarget(kind: String, label: String)
}

/**
 * The phone's end of PROTOCOL.md: one WebSocket to one computer. The phone
 * keeps one of these open for every computer it is linked with.
 *
 * Threads, for when you read the code:
 *  - The public functions are called from the main thread.
 *  - OkHttp calls the listener at the bottom on its own reader thread.
 *  - Anything that sends more than one small message goes through [sender],
 *    a single background thread, so two throws can never interleave.
 *  - Results go back to the main thread with [main].post.
 */
class PcLink(
    private val context: Context,
    private val store: Store,
    private val events: LinkEvents,
) {
    private val main = Handler(Looper.getMainLooper())
    private val sender = Executors.newSingleThreadExecutor()

    private var pc: FoundPc? = null
    private var hostIndex = 0

    /** Counts connection attempts, so a late callback from an old one is ignored. */
    @Volatile private var attempt = 0
    @Volatile private var socket: WebSocket? = null

    // Learned from the PC's hello.
    @Volatile private var pcId = ""
    @Volatile private var pcName = ""
    @Volatile private var nonce = ""

    @Volatile var isLinked = false
        private set

    /** The computer's id, known once it has said hello. Empty before. */
    val serverId: String get() = pcId

    /** The address this connection is on, for remembering what worked. */
    val host: String? get() = pc?.hosts?.getOrNull(hostIndex)
    val port: Int get() = pc?.port ?: Protocol.DEFAULT_PORT

    private var nextId = 1

    /** Which link this is, so two of them never share a folder for pulled files. */
    private val number = ++linksMade

    /** A pull in progress. Only touched on OkHttp's reader thread. */
    private var incoming: IncomingClip? = null

    val isConnectedOrConnecting: Boolean get() = socket != null

    // ---- connecting -----------------------------------------------------------

    /** Opens a connection to [target], trying its addresses in turn. */
    fun connect(target: FoundPc) {
        disconnect()
        pc = target
        hostIndex = 0
        pcName = target.name
        open()
    }

    private fun open() {
        val target = pc ?: return
        val host = target.hosts.getOrNull(hostIndex) ?: return
        val mine = ++attempt
        // Empty until this attempt's hello arrives. connectionEnded() uses it
        // to tell "this address never answered" from "the session ended".
        nonce = ""
        events.onLinkState(LinkState.Connecting(target.name))
        val request = Request.Builder().url("ws://$host:${target.port}/").build()
        socket = client.newWebSocket(request, Listener(mine))
    }

    fun disconnect() {
        attempt++ // anything still in flight belongs to the past now
        isLinked = false
        socket?.close(1000, null)
        socket = null
    }

    /** Called when the socket ends for any reason. */
    private fun connectionEnded(mine: Int) {
        if (mine != attempt) return
        val wasLinked = isLinked
        isLinked = false
        socket = null
        incoming?.abandon()
        incoming = null
        main.post {
            if (mine != attempt) return@post
            val target = pc
            // Never got as far as hello on this address: try the next one.
            if (!wasLinked && nonce.isEmpty() && target != null && hostIndex + 1 < target.hosts.size) {
                hostIndex++
                open()
            } else {
                events.onLinkState(LinkState.Searching)
            }
        }
    }

    // ---- pairing (PROTOCOL.md 3.2) ----------------------------------------------

    /** Asks the PC to show a pairing code. */
    fun requestPairing() {
        socket?.send(Protocol.pairRequest(store.deviceId, deviceName()))
    }

    fun submitCode(code: String) {
        socket?.send(Protocol.pairConfirm(code))
    }

    /** The name the PC shows next to its code, e.g. "Galaxy Z Fold7". */
    private fun deviceName(): String =
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: Build.MODEL

    // ---- aim and calibration ------------------------------------------------------

    fun sendAim(x: Float, y: Float) {
        if (isLinked) socket?.send(Protocol.aim(x, y))
    }

    fun aimOff() {
        if (isLinked) socket?.send(Protocol.aimOff())
    }

    fun calibrate(display: Int?) {
        if (isLinked) socket?.send(Protocol.calibrate(display))
    }

    // ---- throwing ---------------------------------------------------------------------

    /**
     * Throws [items] one after another and returns the id given to each, in
     * the same order. Results arrive later through [LinkEvents].
     */
    fun throwItems(items: List<Held>, aim: Pair<Float, Float>?, speed: Float): List<String> {
        val ws = socket ?: return emptyList()
        val ids = items.map { "t${nextId++}" }
        items.forEachIndexed { index, item ->
            val id = ids[index]
            sender.execute {
                when (item) {
                    is Held.Text -> ws.send(Protocol.throwText(id, aim, speed, item.text))
                    is Held.Link -> ws.send(Protocol.throwUrl(id, aim, speed, item.url))
                    is Held.File -> sendFile(ws, id, item, aim, speed)
                }
            }
        }
        return ids
    }

    /** Sends a file's header, its bytes in chunks, and its hash. */
    private fun sendFile(ws: WebSocket, id: String, item: Held.File, aim: Pair<Float, Float>?, speed: Float) {
        var spooled: File? = null
        try {
            var size = item.size
            if (size < 0) {
                // The sharing app did not say how big it is, and the PC must
                // be told up front. Copy it to a temporary file to find out.
                spooled = File(context.cacheDir, "outgoing-$id").also { copy ->
                    openForReading(item).use { input -> copy.outputStream().use { input.copyTo(it) } }
                }
                size = spooled.length()
            }

            ws.send(Protocol.throwBlob(id, aim, speed, item.isImage, item.name, item.mime, size))

            val hash = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(Protocol.CHUNK_SIZE)
            var sent = 0L
            (spooled?.inputStream() ?: openForReading(item)).use { input ->
                while (sent < size) {
                    val want = minOf(buffer.size.toLong(), size - sent).toInt()
                    val read = input.read(buffer, 0, want)
                    if (read < 0) break
                    hash.update(buffer, 0, read)
                    if (!ws.send(buffer.toByteString(0, read))) throw IOException("the connection closed")
                    sent += read
                    // OkHttp keeps unsent frames in memory and closes the
                    // socket if that passes 16 MiB. Wait for it to drain.
                    while (ws.queueSize() > 2L * 1024 * 1024) Thread.sleep(8)
                }
            }

            if (sent != size) throw IOException("the file ended after $sent of $size bytes")
            ws.send(Protocol.throwEnd(id, hash.digest().toHex()))
        } catch (e: Exception) {
            Log.w(TAG, "throw $id failed", e)
            ws.send(Protocol.throwCancel(id))
            main.post { events.onThrowResult(id, false, "The phone could not read that file.") }
        } finally {
            spooled?.delete()
        }
    }

    private fun openForReading(item: Held.File): InputStream =
        context.contentResolver.openInputStream(item.uri) ?: throw IOException("cannot open ${item.uri}")

    // ---- pulling ------------------------------------------------------------------------

    /** Asks for the PC's clipboard. Returns false when not linked. */
    fun pull(aim: Pair<Float, Float>?): Boolean {
        val ws = socket ?: return false
        if (!isLinked) return false
        return ws.send(Protocol.pull("p${nextId++}", aim))
    }

    // ---- grabbing ------------------------------------------------------------------------

    fun sendGrabAim(x: Float, y: Float, box: DeskBox?) {
        if (isLinked) socket?.send(Protocol.grabAim(x, y, box))
    }

    fun grabOff() {
        if (isLinked) socket?.send(Protocol.grabOff())
    }

    /** Takes what is under the marker, or [box]. Returns false when not linked. */
    fun grab(aim: Pair<Float, Float>?, box: DeskBox?): Boolean {
        val ws = socket ?: return false
        if (!isLinked) return false
        // Ids that start with "g" are how the answer is told from a pull's.
        return ws.send(Protocol.grab("g${nextId++}", aim, box))
    }

    /** Collects the answer to a pull or a grab: the item list, then each blob's bytes. */
    private inner class IncomingClip(val id: String, val items: JSONArray) {
        val folder = File(context.cacheDir, "pulled/${System.currentTimeMillis()}-$number").apply { mkdirs() }
        val held = arrayOfNulls<Held>(items.length())
        var failed = false

        // The blob currently being received.
        private var index = -1
        private var file: File? = null
        private var out: OutputStream? = null
        private var hash: MessageDigest? = null

        init {
            // Text and links are complete as they are.
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                when (item.optString("kind")) {
                    "text" -> held[i] = Held.Text(Held.newKey(), item.optString("text"), fromPc = true)
                    "url" -> held[i] = Held.Link(Held.newKey(), item.optString("url"), fromPc = true)
                }
            }
            openNextBlob()
        }

        private fun isBlob(i: Int) = items.getJSONObject(i).optString("kind").let { it == "image" || it == "file" }

        /** Blobs arrive in list order, so the next one is the next blob item. */
        private fun openNextBlob() {
            index = ((index + 1) until items.length()).firstOrNull { isBlob(it) } ?: -1
            if (index < 0) return
            val name = safeName(items.getJSONObject(index).optString("name", "file"))
            file = uniqueFile(folder, name)
            out = file!!.outputStream().buffered(Protocol.CHUNK_SIZE)
            hash = MessageDigest.getInstance("SHA-256")
        }

        fun onBytes(bytes: ByteString) {
            if (index < 0) return
            try {
                bytes.write(out!!)
                hash!!.update(bytes.asByteBuffer())
            } catch (e: IOException) {
                failed = true
            }
        }

        fun onItemEnd(sha256: String) {
            val done = file ?: return
            runCatching { out?.close() }
            val item = items.getJSONObject(index)
            val intact = hash!!.digest().toHex().equals(sha256, ignoreCase = true) &&
                done.length() == item.optLong("size", -1)
            if (!intact) {
                failed = true
            } else {
                // A content:// address other apps can be given, for Share.
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", done)
                held[index] = Held.File(
                    key = Held.newKey(),
                    uri = uri,
                    name = done.name,
                    mime = item.optString("mime", "application/octet-stream"),
                    size = done.length(),
                    fromPc = true,
                )
            }
            openNextBlob()
        }

        fun abandon() {
            runCatching { out?.close() }
            folder.deleteRecursively()
        }
    }

    // ---- messages from the PC ----------------------------------------------------------

    private inner class Listener(private val mine: Int) : WebSocketListener() {

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (mine != attempt) return
            val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
            when (msg.optString("type")) {
                "hello" -> onHello(webSocket, msg)

                "auth_ok" -> entered(msg)
                "auth_failed" -> {
                    // The computer no longer knows this phone ("Forget" was pressed
                    // there). Drop the stale token and offer to pair again.
                    store.forgetToken(pcId)
                    post { events.onLinkState(LinkState.NeedsPairing(pcName)) }
                }

                "pair_pending" -> post { events.onLinkState(LinkState.EnteringCode(pcName)) }
                "pair_ok" -> {
                    store.saveToken(pcId, msg.optString("token"))
                    entered(msg)
                }
                "pair_failed" -> onPairFailed(msg)

                "displays" -> {
                    val displays = Protocol.parseDisplays(msg.optJSONArray("displays"))
                    post { events.onDisplays(displays) }
                }

                "landed" -> msg.optString("id").let { id -> post { events.onLanded(id) } }
                "throw_result" -> {
                    val id = msg.optString("id")
                    val ok = msg.optBoolean("ok")
                    val error = if (ok) null else describeError(msg.optString("error"))
                    post { events.onThrowResult(id, ok, error) }
                }

                "clip" -> {
                    incoming?.abandon()
                    incoming = IncomingClip(msg.optString("id"), msg.optJSONArray("items") ?: JSONArray())
                }
                "clip_item_end" -> incoming?.onItemEnd(msg.optString("sha256"))
                "clip_end" -> {
                    val clip = incoming ?: return
                    incoming = null
                    if (clip.failed) {
                        clip.abandon()
                        post { events.onPullFailed() }
                    } else {
                        val items = clip.held.filterNotNull()
                        val grabbed = clip.id.startsWith("g")
                        post { events.onPulled(items, grabbed) }
                    }
                }

                "grab_target" -> {
                    val kind = msg.optString("kind")
                    val label = msg.optString("label")
                    post { events.onGrabTarget(kind, label) }
                }

                "error" -> Log.w(TAG, "the PC said: ${msg.optString("code")} ${msg.optString("message")}")
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (mine == attempt) incoming?.onBytes(bytes)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = connectionEnded(mine)

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.i(TAG, "connection ended: ${t.message}")
            connectionEnded(mine)
        }

        /** The PC speaks first. Answer with a proof if we have its token. */
        private fun onHello(ws: WebSocket, msg: JSONObject) {
            if (msg.optInt("protocol") != Protocol.VERSION) {
                post { events.onLinkState(LinkState.NeedsPairing(pcName, "$pcName runs a different version of Fling.")) }
                return
            }
            pcId = msg.optString("server_id")
            pcName = msg.optString("server_name", pcName)
            nonce = msg.optString("nonce")
            val token = store.tokenFor(pcId)
            if (token != null) {
                ws.send(Protocol.auth(store.deviceId, token, nonce))
            } else {
                post { events.onLinkState(LinkState.NeedsPairing(pcName)) }
            }
        }

        /** Paired or authenticated: the session is open. */
        private fun entered(msg: JSONObject) {
            val displays = Protocol.parseDisplays(msg.optJSONArray("displays"))
            isLinked = true
            post {
                events.onDisplays(displays)
                events.onLinkState(LinkState.Linked(pcName))
            }
        }

        private fun onPairFailed(msg: JSONObject) {
            val left = msg.optInt("attempts_left", 0)
            when (msg.optString("reason")) {
                "wrong_code" -> {
                    val tries = if (left == 1) "1 try left" else "$left tries left"
                    post { events.onLinkState(LinkState.EnteringCode(pcName, "That code didn't match. $tries.")) }
                }
                "too_many_attempts" -> post { events.onLinkState(LinkState.NeedsPairing(pcName, "Too many wrong codes. Start again.")) }
                "expired" -> post { events.onLinkState(LinkState.NeedsPairing(pcName, "The code ran out. Start again.")) }
                else -> post { events.onLinkState(LinkState.NeedsPairing(pcName, "Pairing was cancelled on $pcName.")) }
            }
        }

        /** Runs [block] on the main thread unless this connection is history. */
        private fun post(block: () -> Unit) {
            main.post { if (mine == attempt) block() }
        }
    }

    /** PROTOCOL.md's error codes, in words for the person holding the phone. */
    private fun describeError(code: String): String = when (code) {
        "hash_mismatch", "size_mismatch" -> "It arrived damaged. Try again."
        "io" -> "$pcName could not save it."
        "busy" -> "$pcName was still receiving something else."
        "cancelled" -> "The throw was cancelled."
        "bad_request" -> "$pcName did not accept that item."
        else -> "$pcName refused it."
    }

    private companion object {
        const val TAG = "Fling"

        private var linksMade = 0

        /** One client for every link: they share its threads and its timer. */
        val client: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(3, TimeUnit.SECONDS)
                // PROTOCOL.md: ping at least every 15 seconds. OkHttp also drops
                // the connection if a ping goes unanswered, which is how a
                // computer that vanished is noticed.
                .pingInterval(10, TimeUnit.SECONDS)
                .build()
        }

        /** A file name with nothing that could leave the folder. */
        fun safeName(raw: String): String {
            val base = raw.substringAfterLast('/').substringAfterLast('\\')
            val cleaned = base.map { if (it.isISOControl() || it in "<>:\"/\\|?*") '_' else it }.joinToString("").trim()
            return cleaned.ifEmpty { "file" }.take(120)
        }

        /** name, or name (2), name (3)... if several pulled files share a name. */
        fun uniqueFile(folder: File, name: String): File {
            var candidate = File(folder, name)
            var n = 2
            while (candidate.exists()) {
                val dot = name.lastIndexOf('.')
                val numbered = if (dot > 0) "${name.substring(0, dot)} ($n)${name.substring(dot)}" else "$name ($n)"
                candidate = File(folder, numbered)
                n++
            }
            return candidate
        }
    }
}
