package dev.fling.app.share

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One thing that was caught, the way it is written down. */
data class Noted(
    val from: String,
    val at: Long,
    /** What it says, for text and links. */
    val words: String? = null,
    val link: Boolean = false,
    /** Where its bytes are, below [CatchBook.files]. */
    val path: String? = null,
    val name: String = "",
    val mime: String = "",
    val size: Long = 0,
    val lent: Boolean = false,
)

/**
 * A small list on disk of what was caught and not saved or put down yet, for
 * when Android ends the app meanwhile. The bytes are in [files]. Each file goes
 * [DAYS] after it came at the latest.
 */
class CatchBook(val files: File, private val list: File) {

    /** What is still there and not too old, the latest first. */
    fun read(now: Long): List<Noted> = runCatching {
        val all = JSONArray(list.readText())
        List(all.length()) { all.getJSONObject(it) }.map {
            Noted(
                it.getString("from"), it.getLong("at"), it.optString("words").takeIf { _ -> it.has("words") }, it.optBoolean("link"),
                it.optString("path").takeIf { _ -> it.has("path") }, it.optString("name"), it.optString("mime"), it.optLong("size"), it.optBoolean("lent"),
            )
        }.filter { fresh(it.at, now) && (it.path == null || File(files, it.path).length() == it.size) }.sortedByDescending { it.at }
    }.getOrDefault(emptyList())

    @Synchronized
    fun write(all: List<Noted>) {
        val lines = JSONArray()
        for (one in all) lines.put(
            JSONObject().put("from", one.from).put("at", one.at).put("words", one.words).put("link", one.link)
                .put("path", one.path).put("name", one.name).put("mime", one.mime).put("size", one.size).put("lent", one.lent),
        )
        // Written beside it first, or an end in the middle of it would lose the list.
        val next = File(list.path + ".new")
        runCatching {
            next.writeText(lines.toString())
            next.renameTo(list)
        }
    }

    fun delete(path: String) {
        val file = File(files, path)
        file.delete()
        // Only goes if nothing else is in it.
        file.parentFile?.takeIf { it != files }?.delete()
    }

    /** Takes away every file that is too old, also those that were given to other apps. */
    fun sweep(now: Long) {
        for (file in files.walkBottomUp()) if (file != files && !fresh(file.lastModified(), now)) {
            // A folder only goes if nothing is in it.
            file.delete()
            file.parentFile?.takeIf { it != files }?.delete()
        }
    }

    private fun fresh(at: Long, now: Long) = now - at < DAYS

    companion object {
        /** Three days. */
        const val DAYS = 3 * 24 * 60 * 60 * 1000L
    }
}
