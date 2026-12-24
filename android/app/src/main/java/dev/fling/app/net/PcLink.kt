package dev.fling.app.net

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import dev.fling.app.Held
import dev.fling.app.share.FolderReader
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
import java.util.concurrent.ConcurrentHashMap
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

    /** The two do not speak the same version of PROTOCOL.md. It is not tried again until somebody asks. */
    data class Outdated(val pcName: String, val phoneIsOlder: Boolean) : LinkState {
        val words: String get() = "${if (phoneIsOlder) "This phone" else pcName} needs a newer Fling."
    }
}

/** What [PcLink] reports. Every call arrives on the main thread. */
interface LinkEvents {
    fun onLinkState(state: LinkState)
    fun onDisplays(displays: List<PcDisplay>)

    /** What the computer can do beyond the first version, and how throws arrive on it. */
    fun onFeatures(features: Set<String>, landing: String?)

    /** Somebody chose another landing, on the computer or on a phone. */
    fun onLanding(landing: String)

    /** How far a picture, a file or a folder is. Several times a second while it is sent. */
    fun onSending(throwId: String, progress: Progress)

    /** The card touched down on the PC screen. */
    fun onLanded(throwId: String)
    fun onThrowResult(throwId: String, ok: Boolean, error: String?)
    /** [grabbed] is true when this answers a grab, not a clipboard pull. */
    fun onPulled(items: List<Held>, grabbed: Boolean)
    /** [busy]: the computer is still sending what it was asked for before. */
    fun onPullFailed(busy: Boolean)

    /** While Grab is held: what letting go would take. See PROTOCOL.md. */
    fun onGrabTarget(kind: String, label: String)
}

/** Where the small pictures that go ahead of a throw come from. */
interface Smalls {
    fun thumb(item: Held.File): String?
    fun peeks(item: Held.Folder): List<String>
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
    private val reader = FolderReader(context)

    /** A way to stop each throw that is being sent or waits its turn. */
    private val stops = ConcurrentHashMap<String, Stop>()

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
    private var folders = 0

    /** What was asked of the computer last, and its answer as it comes in. */
    private val incoming = Incoming({ tidying.execute(it) }) { File(context.filesDir, "pulled/${System.currentTimeMillis()}-$number-${++folders}") }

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
        // The rest of it will not be listened to.
        incoming.cut()
    }

    /** Called when the socket ends for any reason. */
    private fun connectionEnded(mine: Int) {
        if (mine != attempt) return
        val wasLinked = isLinked
        isLinked = false
        socket = null
        incoming.cut()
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

    // ---- the landing (PROTOCOL.md, set_landing) -------------------------------------

    fun setLanding(landing: String): Boolean = isLinked && socket?.send(Protocol.setLanding(landing)) == true

    fun tryLanding(landing: String, aim: Pair<Float, Float>?, speed: Float): Boolean =
        isLinked && socket?.send(Protocol.tryLanding(landing, aim, speed)) == true

    // ---- throwing ---------------------------------------------------------------------

    /**
     * Throws [items] one after another and returns the id given to each, in
     * the same order. Results arrive later through [LinkEvents]. [small] is
     * asked for small pictures when a thing's turn comes, on the sending
     * thread.
     */
    fun throwItems(items: List<Held>, aim: Pair<Float, Float>?, speed: Float, small: Smalls): List<String> {
        val ws = socket ?: return emptyList()
        val ids = items.map { "t${nextId++}" }
        // A link does not wait minutes for the folder thrown before it: the
        // protocol lets words in between the bytes.
        val busy = stops.isNotEmpty()
        items.forEachIndexed { index, item ->
            val id = ids[index]
            when (item) {
                is Held.Text -> Protocol.throwText(id, aim, speed, item.text)
                is Held.Link -> Protocol.throwUrl(id, aim, speed, item.url)
                else -> null
            }?.let { words ->
                val stop = Stop()
                val say = say@{
                    stops.remove(id)
                    if (!stop.finish()) return@say
                    // Refused, it would never have an end.
                    if (socket !== ws || !ws.send(words)) main.post { events.onThrowResult(id, false, "The connection to $pcName was lost.") }
                }
                stops[id] = stop
                if (busy) say() else sender.execute(say)
                return@forEachIndexed
            }
            stops[id] = Stop()
            sender.execute { sendBytes(ws, id, item, aim, speed, small) }
        }
        return ids
    }

    /** Sends one picture, file or folder, on the sending thread, and says how it ended if it did not get there. */
    private fun sendBytes(ws: WebSocket, id: String, item: Held, aim: Pair<Float, Float>?, speed: Float, small: Smalls) {
        val stop = stops[id] ?: return
        val out = Sender(Way(ws), stop) { progress -> main.post { events.onSending(id, progress) } }
        val ended = try {
            when (item) {
                is Held.File -> out.file(id, item.name, { reader.open(item.uri, stop) }) { size ->
                    Protocol.throwBlob(id, aim, speed, item.isImage, item.name, item.mime, size, small.thumb(item))
                }
                is Held.Folder -> {
                    // Only now is it looked up what is in it.
                    val found = reader.list(item, stop)
                    if (found == null) if (stop.asked) Ended.Stopped else Ended.Unreadable()
                    // What was there when it was picked and is not now counts as left out.
                    else out.folder(id, found.files, maxOf(found.left, item.count - found.files.size)) { count, size ->
                        Protocol.throwFolder(id, aim, speed, item.name, count, size, small.peeks(item))
                    }
                }
                else -> return
            }
        } catch (e: Exception) {
            Log.w(TAG, "throw $id failed", e)
            ws.send(Protocol.throwCancel(id))
            Ended.Unreadable()
        } finally {
            stops.remove(id)
        }
        val why = when (ended) {
            Ended.Sent -> return
            Ended.Stopped -> "Stopped."
            Ended.Lost -> "The connection to $pcName was lost."
            is Ended.Changed -> "${ended.name} changed while it was being sent."
            is Ended.Unreadable -> when {
                item is Held.File -> "The phone could not read that file."
                ended.name != null -> "The phone could not read ${ended.name}."
                else -> "The phone could not read anything in ${(item as Held.Folder).name}."
            }
        }
        main.post { events.onThrowResult(id, false, why) }
    }

    /**
     * Gives up on throws that are being sent or wait their turn. The computer
     * keeps nothing of them. Returns the ones that it is not too late for.
     */
    fun stopSending(ids: Collection<String>): List<String> = stopEach(ids.mapNotNull { id -> stops[id]?.let { id to it } })

    /** This connection, as [Sender] sees it. */
    private inner class Way(private val ws: WebSocket) : Wire {
        override val open: Boolean get() = socket === ws
        override val waiting: Long get() = ws.queueSize()
        override fun say(message: String) = open && ws.send(message)
        override fun send(bytes: ByteArray, count: Int) = open && ws.send(bytes.toByteString(0, count))
    }

    // ---- pulling ------------------------------------------------------------------------

    /** Asks for the PC's clipboard. Returns false when not linked. */
    fun pull(aim: Pair<Float, Float>?): Boolean {
        val ws = socket ?: return false
        if (!isLinked) return false
        return ask("p${nextId++}") { ws.send(Protocol.pull(it, aim)) }
    }

    /** Before it is sent: the answer can be here before this goes on. */
    private fun ask(id: String, send: (String) -> Boolean): Boolean {
        incoming.ask(id)
        return send(id).also { if (!it) incoming.forget() }
    }

    /** Another computer was asked since. What this one still brings is not wanted. */
    fun forgetAnswer() = incoming.forget()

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
        return ask("g${nextId++}") { ws.send(Protocol.grab(it, aim, box)) }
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

                "landing" -> msg.optString("landing").let { landing -> post { events.onLanding(landing) } }

                "landed" -> msg.optString("id").let { id -> post { events.onLanded(id) } }
                "throw_result" -> {
                    val id = msg.optString("id")
                    val ok = msg.optBoolean("ok")
                    val error = if (ok) null else describeError(msg.optString("error"))
                    // It has given up on it, so the rest need not be sent.
                    if (!ok) stops[id]?.ask()
                    post { events.onThrowResult(id, ok, error) }
                }

                "clip" -> incoming.begin(msg.optString("id"), msg.optJSONArray("items") ?: JSONArray())
                "clip_item_end" -> incoming.itemEnd(msg.optString("id"), msg.optInt("index", -1), msg.optString("sha256"))
                // All of it is here, so it is brought also when the connection ends right after it.
                "clip_end" -> if (incoming.end(msg.optString("id"))) main.post {
                    val answer = incoming.take() ?: return@post
                    // Ids that start with "g" were given to grabs.
                    if (answer.items == null) events.onPullFailed(busy = false) else events.onPulled(answer.items.map(::held), grabbed = answer.id.startsWith("g"))
                }

                "grab_target" -> {
                    val kind = msg.optString("kind")
                    val label = msg.optString("label")
                    post { events.onGrabTarget(kind, label) }
                }

                "error" -> {
                    Log.w(TAG, "the PC said: ${msg.optString("code")} ${msg.optString("message")}")
                    // The one thing it says that of is a pull or a grab, while it still sends the one before.
                    if (msg.optString("code") == "busy" && incoming.refused()) post { events.onPullFailed(busy = true) }
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (mine == attempt) incoming.bytes(bytes.toByteArray())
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
            pcId = msg.optString("server_id")
            pcName = msg.optString("server_name", pcName)
            val theirs = msg.optInt("protocol")
            if (theirs != Protocol.VERSION) {
                ws.send(Protocol.otherVersion())
                post {
                    disconnect()
                    events.onLinkState(LinkState.Outdated(pcName, phoneIsOlder = theirs > Protocol.VERSION))
                }
                return
            }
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
            val features = Protocol.parseFeatures(msg.optJSONArray("features"))
            val landing = msg.optString("landing").ifEmpty { null }
            isLinked = true
            post {
                events.onFeatures(features, landing)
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
                // Five wrong codes, or too many codes within a minute.
                "too_many_attempts" -> post { events.onLinkState(LinkState.NeedsPairing(pcName, "Too many tries. Wait a minute.")) }
                "expired" -> post { events.onLinkState(LinkState.NeedsPairing(pcName, "The code ran out. Start again.")) }
                // The code was right all the same.
                "io" -> post { events.onLinkState(LinkState.NeedsPairing(pcName, "$pcName could not save the pairing.")) }
                else -> post { events.onLinkState(LinkState.NeedsPairing(pcName, "Pairing was cancelled on $pcName.")) }
            }
        }

        /** Runs [block] on the main thread unless this connection is history. */
        private fun post(block: () -> Unit) {
            main.post { if (mine == attempt) block() }
        }
    }

    /** On the main thread, for its key. */
    private fun held(got: Got): Held = when (got) {
        is Got.Words -> Held.Text(Held.newKey(), got.text, fromPc = true)
        is Got.Link -> Held.Link(Held.newKey(), got.url, fromPc = true)
        is Got.Blob -> Held.File(
            Held.newKey(),
            // A content:// address other apps can be given, for Share.
            FileProvider.getUriForFile(context, "${context.packageName}.files", got.file),
            got.file.name, got.mime, got.file.length(), fromPc = true,
        )
    }

    /** PROTOCOL.md's error codes, in words for the person holding the phone. */
    private fun describeError(code: String): String = when (code) {
        "hash_mismatch", "size_mismatch" -> "It arrived damaged. Try again."
        "io" -> "$pcName could not save it."
        "no_display" -> "$pcName has no screen on."
        "busy" -> "$pcName was still receiving something else."
        "cancelled" -> "The throw was cancelled."
        "bad_request" -> "$pcName did not accept that item."
        else -> "$pcName refused it."
    }

    private companion object {
        const val TAG = "Fling"

        private var linksMade = 0

        /** Deletes what is not wanted any more. */
        private val tidying = Executors.newSingleThreadExecutor { Thread(it, "tidying").apply { isDaemon = true } }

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
    }
}
