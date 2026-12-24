package dev.fling.app

import dev.fling.app.net.addressOf
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What somebody may type for the address of a computer. */
class AddressTest {
    private fun at(typed: String) = addressOf(typed)?.let { "${it.hosts.single()}:${it.port}" }

    @Test
    fun `an address with or without its port is one`() {
        assertEquals("192.168.1.24:47800", at("192.168.1.24"))
        assertEquals("192.168.1.24:5000", at(" 192.168.1.24:5000 "))
        assertEquals("alen-pc.local:47800", at("Alen-PC.local"))
        assertEquals("10.0.0.2:47800", at("ws://10.0.0.2:47800/"))
        assertEquals("10.0.0.2:47800", at("http://10.0.0.2:47800"))
    }

    @Test
    fun `what is no address is none`() {
        for (typed in listOf(
            "", " ", "[", "]", "[:47800", "a b", "192.168.1.24:", "192.168.1.24:0", "192.168.1.24:70000", "192.168.1.24:port", ":47800",
            "192.168.1.24/fling", "me@192.168.1.24", "192.168.1.24?x", "192.168.1.24#x", "[::1]:47800", "::1", "fe80::1", "a%zz", "<b>", "wss://x:1", "\u0000",
        )) assertNull(typed, at(typed))
    }

    @Test
    fun `whatever is let through can be connected to`() {
        // This is what is done with it on every start, and it throws for what is no address.
        val odd = (0..0xffff step 7).map { "a${it.toChar()}b" } + (32..126).flatMap { listOf("${it.toChar()}", "1.2.3.4${it.toChar()}", "${it.toChar()}x:80") }
        val let = odd.mapNotNull(::addressOf)
        assertTrue(let.isNotEmpty())
        for (pc in let) Request.Builder().url("ws://${pc.hosts.single()}:${pc.port}/").build()
    }
}
