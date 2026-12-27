// Dial.kt - opening a connection to a named server so that one dead address
// does not sink it (firmware issue #166), and saying in plain words why a
// connection failed.
//
// A name often has several addresses, IPv6 and IPv4. `Socket.connect` with a
// name tries the first one only: on a phone whose IPv6 path is dead (or whose
// IPv4 is), every server then fails, though the other address would answer.
// The iPhone's connections try both kinds. Here: every address in turn, the
// two kinds alternating, each with a short limit.
package io.favillakey.protocol

import java.net.ConnectException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException

object Dial {
    /** Why a server could not be reached, in words for the owner. Never holds an address. */
    class Failure(val text: String) : Exception(text)

    const val MAX_ADDRESSES = 4

    /** The order to try: the kinds alternate, starting with the kind the phone listed first; four at most. */
    fun order(all: List<InetAddress>): List<InetAddress> {
        if (all.isEmpty()) return all
        val firstIsSix = all[0] is Inet6Address
        val a = all.filter { (it is Inet6Address) == firstIsSix }
        val b = all.filter { (it is Inet6Address) != firstIsSix }
        val out = ArrayList<InetAddress>()
        for (i in 0 until maxOf(a.size, b.size)) { if (i < a.size) out.add(a[i]); if (i < b.size) out.add(b[i]) }
        return out.take(MAX_ADDRESSES)
    }

    private fun kind(a: InetAddress) = if (a is Inet6Address) "IPv6" else "IPv4"

    /** One failure in plain words. The text never holds an address or a name. */
    fun reason(e: Throwable): String {
        val m = (e.message ?: "").lowercase()
        return when {
            e is Failure -> e.text
            e is UnknownHostException -> "the phone could not look up the server's name"
            e is SecurityException || "eperm" in m || "operation not permitted" in m || "eacces" in m || "permission denied" in m ->
                "Android stopped Favilla from using the network"
            e is SocketTimeoutException || "timed out" in m || "etimedout" in m -> "no answer in time"
            "econnrefused" in m || "connection refused" in m -> "the server refused the connection"
            e is NoRouteToHostException || "enetunreach" in m || "ehostunreach" in m || "unreachable" in m || "no route" in m -> "no way to it from this network"
            e is javax.net.ssl.SSLPeerUnverifiedException || e is java.security.cert.CertificateException || e.cause is java.security.cert.CertificateException ->
                "its certificate was not trusted"
            e is javax.net.ssl.SSLException -> "the secure connection could not be set up"
            "econnreset" in m || "connection reset" in m || "broken pipe" in m -> "the connection was cut"
            e is ConnectException -> "the connection failed"
            else -> "the connection failed (${e.javaClass.simpleName})"
        }
    }

    /** Several addresses' failures as one line: "IPv6: no answer in time; IPv4: the server refused the connection". */
    fun summary(tried: List<Pair<InetAddress, Throwable>>): String {
        val parts = tried.map { kind(it.first) + ": " + reason(it.second) }.distinct()
        val reasons = tried.map { reason(it.second) }.distinct()
        return if (reasons.size == 1) reasons[0] else parts.joinToString("; ")
    }

    /**
     * A connected socket to the first address that answers. `lookup` and `make` are for the tests.
     * Throws [Failure] with the reason for each kind of address tried.
     */
    fun connect(host: String, port: Int, eachMs: Int = 4000,
                lookup: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
                make: () -> Socket = { Socket() }): Socket {
        val all = try { order(lookup(host)) } catch (e: Exception) { throw Failure(reason(e)) }
        if (all.isEmpty()) throw Failure("the phone could not look up the server's name")
        val tried = ArrayList<Pair<InetAddress, Throwable>>()
        for (a in all) {
            val s = make()
            try { s.connect(InetSocketAddress(a, port), eachMs); return s }
            catch (e: Exception) { runCatching { s.close() }; tried.add(a to e) }
        }
        throw Failure(summary(tried))
    }
}
