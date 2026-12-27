package io.favillakey.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

/** Firmware issue #166: a name whose first address is dead must still connect by its next one. */
class DialTest {
    private val six = InetAddress.getByName("2001:db8::1")       // documentation range: never answers
    private val four = InetAddress.getByName("127.0.0.1")

    /** A socket that pretends the IPv6 path is dead (as on a phone with broken IPv6) without waiting for it. */
    private class DeadSix : Socket() {
        override fun connect(endpoint: java.net.SocketAddress, timeout: Int) {
            if ((endpoint as InetSocketAddress).address is java.net.Inet6Address) throw SocketTimeoutException("connect timed out")
            super.connect(endpoint, timeout)
        }
    }

    @Test fun theKindsAlternate() {
        val a6 = InetAddress.getByName("2001:db8::2"); val b4 = InetAddress.getByName("192.0.2.7")
        assertEquals(listOf(six, four, a6, b4), Dial.order(listOf(six, a6, four, b4)))
        assertEquals(listOf(four, six, b4, a6), Dial.order(listOf(four, b4, six, a6)))
        assertEquals(4, Dial.order(listOf(six, a6, four, b4, InetAddress.getByName("192.0.2.8"))).size)
    }

    /** The old way: only the first address is tried, so a dead IPv6 path fails the server. */
    @Test fun theOldWayFailsOnADeadFirstAddress() {
        ServerSocket(0, 5, four).use { server ->
            val s = DeadSix()
            try { s.connect(InetSocketAddress(listOf(six, four)[0], server.localPort), 500); fail("connected") }
            catch (e: SocketTimeoutException) { /* what the owner's Pixel would see, six times over */ }
        }
    }

    @Test fun aDeadFirstAddressDoesNotSinkTheServer() {
        ServerSocket(0, 5, four).use { server ->
            val s = Dial.connect("a.server", server.localPort, 500, lookup = { listOf(six, four) }, make = { DeadSix() })
            assertTrue(s.isConnected)
            assertEquals(four, s.inetAddress)
            s.close()
        }
    }

    @Test fun everyAddressDeadGivesTheReasonForEachKind() {
        val port = ServerSocket(0, 5, four).use { it.localPort }      // closed again: refused
        try { Dial.connect("a.server", port, 500, lookup = { listOf(six, four) }, make = { DeadSix() }); fail("connected") }
        catch (e: Dial.Failure) { assertEquals("IPv6: no answer in time; IPv4: the server refused the connection", e.text) }
    }

    @Test fun theReasonsArePlainAndHoldNoAddress() {
        assertEquals("the phone could not look up the server's name", Dial.reason(java.net.UnknownHostException("electrum.example.org")))
        assertEquals("Android stopped Favilla from using the network", Dial.reason(java.net.SocketException("socket failed: EPERM (Operation not permitted)")))
        assertEquals("no answer in time", Dial.reason(SocketTimeoutException("failed to connect to /2001:db8::1 (port 50002) after 4000ms")))
        assertEquals("the server refused the connection", Dial.reason(java.net.ConnectException("failed to connect to /192.0.2.7 (port 50002): connect failed: ECONNREFUSED (Connection refused)")))
        assertEquals("no way to it from this network", Dial.reason(java.net.ConnectException("connect failed: ENETUNREACH (Network is unreachable)")))
        assertEquals("its certificate was not trusted", Dial.reason(javax.net.ssl.SSLHandshakeException("x").apply { initCause(java.security.cert.CertificateException("y")) }))
        try { Dial.connect("no.such.name", 1, 100, lookup = { throw java.net.UnknownHostException(it) }); fail("connected") }
        catch (e: Dial.Failure) { assertEquals("the phone could not look up the server's name", e.text) }
    }
}
