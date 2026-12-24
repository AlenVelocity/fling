package dev.fling.app.net

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest

// How the answer to a pull or a grab comes in: a list of what there is, then
// the bytes of each file. It knows neither Android nor the socket.

/** One thing out of an answer. */
sealed interface Got {
    data class Words(val text: String) : Got

    /** Always http or https. */
    data class Link(val url: String) : Got
    data class Blob(val file: File, val mime: String) : Got
}

/** Null for [items] when it did not arrive in one piece. */
class Answer(val id: String, val items: List<Got>?)

/**
 * Only what was asked for last is let in. An answer to anything else, a late
 * one or one that nobody asked for, leaves nothing behind.
 *
 * Asked from the main thread and filled from the socket's, so one at a time.
 * Files that are not wanted go [later], off the main thread.
 */
class Incoming(private val later: (() -> Unit) -> Unit = { it() }, private val folder: () -> File) {
    private var wanted: String? = null
    private var clip: Clip? = null

    /** All of it is here, and nobody has taken it yet. */
    private var whole: Pair<Answer, Clip>? = null

    /** The id of what was just asked. Whatever was asked before is not wanted any more. */
    @Synchronized
    fun ask(id: String) {
        forget()
        wanted = id
    }

    /** Nothing is wanted. What is half there goes, with its files. */
    @Synchronized
    fun forget() {
        wanted = null
        clip?.drop()
        clip = null
        whole?.second?.drop()
        whole = null
    }

    /** The connection is gone, and what was half there with it. What is whole can still be taken. */
    @Synchronized
    fun cut() {
        wanted = null
        clip?.drop()
        clip = null
    }

    /** The computer will not answer what was asked last. False when nothing was. */
    @Synchronized
    fun refused(): Boolean = (wanted != null && clip == null).also { if (it) wanted = null }

    @Synchronized
    fun begin(id: String, items: JSONArray) {
        clip?.drop()
        clip = if (id == wanted) Clip(items) else null
    }

    @Synchronized
    fun bytes(piece: ByteArray) {
        clip?.bytes(piece)
    }

    @Synchronized
    fun itemEnd(id: String, index: Int, sha256: String) {
        if (id == wanted) clip?.itemEnd(index, sha256)
    }

    /** False when nobody wants it. Otherwise there is something to [take]. */
    @Synchronized
    fun end(id: String): Boolean {
        val done = clip?.takeIf { id == wanted } ?: return false
        wanted = null
        clip = null
        whole = Answer(id, if (done.isWhole) done.items() else null) to done
        if (!done.isWhole) done.drop()
        return true
    }

    /** What has come in, once. Null when something else was asked for in the meantime. */
    @Synchronized
    fun take(): Answer? = whole?.first.also { whole = null }

    private inner class Clip(items: JSONArray) {
        private val all = List(items.length()) { items.optJSONObject(it) ?: JSONObject() }
        private val got = arrayOfNulls<Got>(all.size)
        private var place: File? = null
        private var broken = false

        // The file that is coming in now.
        private var at = -1
        private var file: File? = null
        private var out: OutputStream? = null
        private var hash = MessageDigest.getInstance("SHA-256")
        private var size = 0L

        init {
            // Text and links are complete as they are.
            all.forEachIndexed { i, item ->
                when (item.optString("kind")) {
                    "text" -> got[i] = Got.Words(item.optString("text"))
                    // Anything but a web address could make this phone do something. As text it only stands there.
                    "url" -> got[i] = item.optString("url").let { if (isWeb(it)) Got.Link(it) else Got.Words(it) }
                }
            }
            next()
        }

        private fun isFile(item: JSONObject) = item.optString("kind").let { it == "image" || it == "file" }

        /** They come in the order of the list. */
        private fun next() {
            file = null
            out = null
            at = (at + 1 until all.size).firstOrNull { isFile(all[it]) } ?: all.size
            if (at == all.size || broken) return
            size = 0
            hash.reset()
            attempt {
                val into = place ?: folder().also { it.mkdirs(); place = it }
                file = uniqueFile(into, safeName(all[at].optString("name", "file")))
                out = file!!.outputStream().buffered(Protocol.CHUNK_SIZE)
            }
        }

        fun bytes(piece: ByteArray) {
            val into = out ?: return
            size += piece.size
            // More than was announced is wrong already. The disk need not fill up with it.
            if (size > all[at].optLong("size", -1)) broken = true
            if (broken) return
            attempt { into.write(piece) }
            hash.update(piece)
        }

        fun itemEnd(index: Int, sha256: String) {
            val done = file
            attempt { out?.close() }
            val item = all.getOrNull(at)
            if (done == null || item == null || index != at || size != item.optLong("size", -1) || !hash.digest().toHex().equals(sha256, ignoreCase = true)) {
                broken = true
            } else {
                got[at] = Got.Blob(done, item.optString("mime", "application/octet-stream"))
            }
            next()
        }

        /** Every file that was announced has had its end. */
        val isWhole: Boolean get() = !broken && all.indices.all { got[it] != null || !isFile(all[it]) }

        fun items(): List<Got> = got.filterNotNull()

        /** Nothing is written to it any more by then. */
        fun drop() {
            val (open, all) = out to place
            if (all != null) later {
                runCatching { open?.close() }
                all.deleteRecursively()
            }
        }

        /** The phone may be full. */
        private fun attempt(work: () -> Unit) {
            try { work() } catch (e: IOException) { broken = true }
        }
    }
}

private val WEB = Regex("^https?://\\S+$", RegexOption.IGNORE_CASE)

fun isWeb(address: String): Boolean = WEB.matches(address)

/** A file name with nothing that could leave the folder. */
internal fun safeName(raw: String): String {
    val base = raw.substringAfterLast('/').substringAfterLast('\\')
    val cleaned = base.map { if (it.isISOControl() || it in "<>:\"/\\|?*") '_' else it }.joinToString("").trim()
    return cleaned.take(120).takeUnless { it.isEmpty() || it == "." || it == ".." } ?: "file"
}

/** name, or name (2), name (3)... if several pulled files share a name. */
internal fun uniqueFile(folder: File, name: String): File {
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
