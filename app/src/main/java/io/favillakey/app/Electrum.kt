// Electrum.kt - the wallet's line to an Electrum server: JSON-RPC, one request
// per line, over TLS (as Sparrow connects). The server sees which addresses the
// wallet asks about. Twin of favilla-ios App/Bitcoin/Electrum.swift.
//
// Certificates, as on iPhone: a server whose certificate the phone trusts (and
// that names the server) is accepted. Many Electrum servers (the owner's own
// node among them) sign their own: like Sparrow, the app remembers such a
// certificate the first time and refuses the server if it ever shows a
// different one. Until firmware issue #166 every certificate was remembered,
// so a public server that renewed its certificate was refused for ever.
//
// "tcp://" is a plain line with no TLS (an own server on the home network);
// until #166 the flag was read and never used, and such a server was dialled
// with TLS. Every address of a server is tried (Dial), not only the first.
package io.favillakey.app

import android.content.Context
import io.favillakey.protocol.ElectrumFailure
import io.favillakey.protocol.ElectrumTransport
import io.favillakey.protocol.WalletSync
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

data class ElectrumServer(val host: String, val port: Int, val tls: Boolean = true) {
    val text: String get() = "$host:$port"

    companion object {
        /** The public servers Sparrow lists (its PublicElectrumServer). A public server sees the wallet's addresses. */
        val publicServers = listOf(
            ElectrumServer("electrum.blockstream.info", 50002), ElectrumServer("electrum.emzy.de", 50002),
            ElectrumServer("bitcoin.lu.ke", 50002), ElectrumServer("electrum.bitaroo.net", 50002),
            ElectrumServer("fulcrum.sethforprivacy.com", 50002), ElectrumServer("electrum.diynodes.com", 50022),
        )

        /** "host", "host:50002", "ssl://host:50002", "tcp://host:50001". */
        fun parse(text: String): ElectrumServer? {
            var s = text.trim()
            var tls = true
            if (s.startsWith("ssl://")) s = s.substring(6)
            else if (s.startsWith("tcp://")) { s = s.substring(6); tls = false }
            val parts = s.split(":")
            if (parts.isEmpty() || parts[0].isBlank() || parts.size > 2) return null
            val port = if (parts.size == 2) parts[1].toIntOrNull() ?: return null else if (tls) 50002 else 50001
            if (port !in 1..65535) return null
            return ElectrumServer(parts[0], port, tls)
        }
    }
}

class ElectrumConnection(val server: ElectrumServer, private val ctx: Context) : ElectrumTransport {
    private var socket: java.net.Socket? = null
    private var out: OutputStream? = null
    private var reader: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var nextId = 1
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<Any?>>()
    @Volatile private var closedWhy: String? = null
    /** Set to receive subscription pushes (scripthash status, new headers); the reader calls it off the IO thread. */
    @Volatile var onNotification: ((method: String, params: List<Any?>) -> Unit)? = null
    val closed: Boolean get() = closedWhy != null
    /** True when the server's certificate is its own (remembered), rather than one in the system trust store. */
    var pinned = false
        private set

    suspend fun open(timeoutMs: Int = 10000) {
        try {
            withContext(Dispatchers.IO) {
                val plain = io.favillakey.protocol.Dial.connect(server.host, server.port, eachMs = 4000)
                val s: java.net.Socket = if (!server.tls) plain else try {
                    val sslCtx = SSLContext.getInstance("TLS")
                    sslCtx.init(null, arrayOf(PinningTrust()), SecureRandom())
                    val t = sslCtx.socketFactory.createSocket(plain, server.host, server.port, true) as SSLSocket
                    t.soTimeout = timeoutMs
                    try { val p: SSLParameters = t.sslParameters; p.serverNames = listOf(SNIHostName(server.host)); t.sslParameters = p } catch (_: Exception) {}
                    t.startHandshake()                  // the trust manager checks or pins the certificate here
                    t
                } catch (e: Exception) { runCatching { plain.close() }; throw e }
                s.soTimeout = 0
                socket = s; out = s.outputStream
                startReader(s)
            }
            WalletSync.handshake(this)
        } catch (e: ElectrumFailure) { throw e
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) {
            // In plain words, and with no address in it.
            throw ElectrumFailure(changed ?: io.favillakey.protocol.Dial.reason(e))
        }
    }
    /** Set when the server showed a different certificate of its own than the one remembered. */
    @Volatile private var changed: String? = null

    private fun startReader(s: java.net.Socket) {
        reader = scope.launch {
            try {
                val br = BufferedReader(InputStreamReader(s.inputStream, Charsets.UTF_8))
                while (true) {
                    val line = br.readLine() ?: break
                    if (line.isBlank()) continue
                    val o = runCatching { JSONObject(line) }.getOrNull() ?: continue
                    val id = if (o.has("id") && !o.isNull("id")) o.optInt("id", -1) else -1
                    if (id < 0) {                     // a subscription notification (no id): method + params
                        val method = o.optString("method", "")
                        if (method.isNotBlank()) {
                            val arr = o.optJSONArray("params")
                            val params = if (arr == null) emptyList() else (jsonToKotlin(arr) as? List<Any?> ?: emptyList())
                            runCatching { onNotification?.invoke(method, params) }
                        }
                        continue
                    }
                    val k = waiting.remove(id) ?: continue
                    val err = o.opt("error")
                    if (err != null && err != JSONObject.NULL) {
                        val msg = (err as? JSONObject)?.optString("message") ?: err.toString()
                        k.completeExceptionally(ElectrumFailure(if (msg.isNullOrBlank()) "The server returned an error." else msg))
                    } else {
                        k.complete(jsonToKotlin(o.opt("result")))
                    }
                }
            } catch (_: Exception) {
            } finally {
                fail(closedWhy ?: "${server.host} closed the connection.")
            }
        }
    }

    private fun fail(why: String) {
        if (closedWhy == null) closedWhy = why
        val pending = waiting.values.toList(); waiting.clear()
        for (k in pending) k.completeExceptionally(ElectrumFailure(why))
    }

    fun close() {
        closedWhy = closedWhy ?: "closed"
        runCatching { socket?.close() }
        reader?.cancel(); scope.cancel()
        fail("closed")
    }

    override suspend fun call(method: String, params: List<Any?>): Any? {
        val o = socket
        if (o == null || closedWhy != null) throw ElectrumFailure(closedWhy ?: "Not connected.")
        val id = synchronized(this) { nextId++ }
        val def = CompletableDeferred<Any?>()
        waiting[id] = def
        val req = JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", toJsonArray(params))
        val line = (req.toString() + "\n").toByteArray(Charsets.UTF_8)
        try {
            withContext(Dispatchers.IO) { out?.write(line); out?.flush() }
        } catch (e: Exception) {
            waiting.remove(id); fail("Couldn't send to ${server.host}."); throw ElectrumFailure("Couldn't send to ${server.host}.")
        }
        return try {
            withTimeout(30_000) { def.await() }
        } catch (e: TimeoutCancellationException) {
            waiting.remove(id); throw ElectrumFailure("${server.host} didn't answer in time.")
        }
    }

    // ---- JSON <-> Kotlin, so the :protocol sync sees plain Map/List/Int/Double/String

    private fun toJsonArray(params: List<Any?>): JSONArray {
        val a = JSONArray()
        for (p in params) a.put(
            when (p) {
                is List<*> -> JSONArray().also { for (x in p) it.put(x) }
                null -> JSONObject.NULL
                else -> p
            },
        )
        return a
    }

    private fun jsonToKotlin(v: Any?): Any? = when (v) {
        null, JSONObject.NULL -> null
        is JSONObject -> LinkedHashMap<String, Any?>().also { m -> for (k in v.keys()) m[k] = jsonToKotlin(v.opt(k)) }
        is JSONArray -> ArrayList<Any?>(v.length()).also { l -> for (i in 0 until v.length()) l.add(jsonToKotlin(v.opt(i))) }
        is Int, is Long, is Double, is Boolean, is String -> v
        is Number -> if (v.toDouble() == v.toLong().toDouble()) v.toLong() else v.toDouble()
        else -> v.toString()
    }

    /** A certificate the phone trusts for this server is accepted, as on iPhone. */
    private fun systemTrusts(chain: Array<out X509Certificate>, authType: String?): Boolean = try {
        val f = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm())
        f.init(null as java.security.KeyStore?)
        val tm = f.trustManagers.filterIsInstance<X509TrustManager>().first()
        tm.checkServerTrusted(chain, authType ?: "RSA")
        okhttp3.internal.tls.OkHostnameVerifier.verify(server.host, chain[0])
    } catch (e: Exception) { false }

    /** Else it is the server's own: remember its leaf certificate the first time, and refuse it if it ever changes. */
    private inner class PinningTrust : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("The server sent no certificate.")
            if (systemTrusts(chain, authType)) { pinned = false; return }
            val fp = MessageDigest.getInstance("SHA-256").digest(leaf.encoded).joinToString("") { "%02x".format(it) }
            val prefs = ctx.getSharedPreferences("favilla_btc", Context.MODE_PRIVATE)
            val key = "electrumPin.${server.text}"
            val have = prefs.getString(key, null)
            when {
                have == null -> { prefs.edit().putString(key, fp).apply(); pinned = true }
                have == fp -> pinned = true
                else -> { changed = "it showed a different certificate of its own than before, so it was not trusted"; throw CertificateException(changed) }
            }
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }
}
