package dev.fling.app.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

// Whether there is a newer Fling. While Fling is used it asks GitHub, at most
// about once a day, which full release is the latest. It says nothing about
// this phone and fetches nothing else: the browser gets the file when somebody
// presses "Download". The computer app does the same (update.rs).

/** The latest full release. Pre-releases and drafts are not what this names. */
private const val LATEST = "https://api.github.com/repos/AlenVelocity/fling/releases/latest"
private const val RELEASES = "https://github.com/AlenVelocity/fling/releases"

/** [link] is where this phone gets it. Null when there is no file for a phone. */
data class Release(val version: String, val link: String?)

/** "v0.10.0" as numbers, or 0.9.1 would be the newer one. */
private fun numbers(version: String): List<Int>? {
    val parts = version.removePrefix("v").split('.')
    val all = parts.mapNotNull { part -> part.takeIf { it.all { c -> c in '0'..'9' } }?.toIntOrNull() }
    return all.takeIf { parts.size == 3 && all.size == 3 }
}

fun isNewer(version: String, than: String): Boolean {
    val a = numbers(version) ?: return false
    val b = numbers(than) ?: return false
    return (a zip b).firstOrNull { (x, y) -> x != y }?.let { (x, y) -> x > y } ?: false
}

/**
 * What GitHub said, if it is a release. The link is put together here, so that
 * no answer can send anybody anywhere else.
 */
fun releaseIn(answer: String): Release? = runCatching {
    val said = JSONObject(answer)
    val tag = said.getString("tag_name")
    if (said.optBoolean("draft") || said.optBoolean("prerelease")) return null
    val version = numbers(tag)?.joinToString(".") ?: return null
    val assets = said.optJSONArray("assets")
    val files = (0 until (assets?.length() ?: 0)).mapNotNull { assets?.optJSONObject(it)?.optString("name") }
    val file = "Fling_$version.apk"
    val link = when {
        file in files -> "$RELEASES/download/$tag/$file"
        // It is called something else by now, and a person can tell which one it is.
        // Android would not install one with a test key over this one.
        files.any { it.endsWith(".apk") && "test" !in it } -> "$RELEASES/tag/$tag"
        else -> null
    }
    Release(version, link)
}.getOrNull()

/** What is known of it, as [Store] keeps it. */
data class Heard(
    val latest: Release? = null,
    /** The version "Later" was tapped for. It is quiet about that one. */
    val later: String? = null,
    /** GitHub is not asked again before this. */
    val notBefore: Long = 0,
) {
    /** Further away than it is ever put, it was written with the clock wrong. */
    fun isDue(now: Long) = now >= notBefore || notBefore - now > ANSWERED

    /** [answer] is null when nobody answered. Only a release takes the place of what was known. */
    fun hear(answer: String?, now: Long) = copy(
        latest = answer?.let(::releaseIn) ?: latest,
        notBefore = now + if (answer != null) ANSWERED else UNHEARD,
    )

    /** The release to tell somebody about who has [mine]. */
    fun newer(mine: String): Release? = latest?.takeIf { it.link != null && isNewer(it.version, mine) }

    companion object {
        /** How long GitHub is left alone after an answer of any kind, and after none. */
        const val ANSWERED = 24 * 60 * 60 * 1000L
        const val UNHEARD = 60 * 60 * 1000L
    }
}

/** What GitHub answers, whatever that is. Null without a connection. */
suspend fun askForLatest(): String? = withContext(Dispatchers.IO) {
    val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
    // It has to call itself something.
    val question = Request.Builder().url(LATEST).header("User-Agent", "Fling").header("Accept", "application/vnd.github+json").build()
    val answer = try {
        client.newCall(question).execute()
    } catch (_: IOException) {
        return@withContext null
    }
    // Whatever cannot be read is an answer too, and not a reason to ask again.
    answer.use { runCatching { it.peekBody(1L shl 20).string() }.getOrDefault("") }
}
