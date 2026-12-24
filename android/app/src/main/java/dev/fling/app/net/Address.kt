package dev.fling.app.net

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Where to look for a computer whose address was typed, like
 * "192.168.1.24:47800" or "alen-pc.local". Null when nothing can be reached at
 * it: [PcLink] makes a URL of it, and what is no URL would end the app there.
 */
fun addressOf(typed: String): FoundPc? {
    val plain = typed.trim().removePrefix("ws://").removePrefix("http://").trimEnd('/')
    val host = plain.substringBeforeLast(':')
    val port = if (':' in plain) plain.substringAfterLast(':').toIntOrNull() ?: return null else Protocol.DEFAULT_PORT
    if (host.isEmpty() || port !in 1..65535) return null
    // No path, nothing to sign in with, and no IPv6, which Fling does not speak.
    if (!HOST.matches(host)) return null
    val clean = urlOf(host, port)?.host ?: return null
    // The name of an odd one is written in other letters, and has to be one as well.
    return if (urlOf(clean, port)?.host == clean) FoundPc(id = "", name = host, hosts = listOf(clean), port = port) else null
}

private val HOST = Regex("[\\p{L}\\p{Nd}._-]+")

private fun urlOf(host: String, port: Int) = "http://$host:$port/".toHttpUrlOrNull()
