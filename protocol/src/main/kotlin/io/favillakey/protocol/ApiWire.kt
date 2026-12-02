// ApiWire.kt - one call from the Nostr client to the KEY's /api, as it crosses
// the app channel (API 0x3A, answer 0xB8 encrypted), and the rule for where a
// Wi-Fi call may go. Protocol doc, "NOSTR over Bluetooth".
// The twin of ApiWire and WifiTransport.target in the iPhone app's App/KeyApi.swift.
//
// The client seals its own requests end to end (X-Favilla-Session, sealed
// bodies), so the transport only carries bytes; it adds nothing and reads nothing.
package io.favillakey.protocol

class ApiRequest(val method: String, val host: String, val path: String, val headers: Map<String, String>, val body: ByteArray, val timeoutMs: Long)
class ApiResponse(val status: Int, val contentType: String, val body: ByteArray)

object ApiWire {
    const val BODY_MAX = 32_768
    const val PATH_MAX = 2048
    /** The headers the KEY's API reads; any other header is not sent. */
    val headerIds = listOf(0x01 to "X-Favilla-Session", 0x02 to "X-Favilla-Auth", 0x03 to "X-Favilla-Ctr")

    private fun u16(v: Int) = bytesOf(v and 0xFF, (v shr 8) and 0xFF)

    /** [method 1: 0x01 GET, 0x02 POST][path len u16 LE][path][header count 1]
     *  then per header [id 1][len u16 LE][value], then [body len u16 LE][body].
     *  null: not something the KEY takes. */
    fun encode(r: ApiRequest): ByteArray? {
        val m = when (r.method.uppercase()) { "GET" -> 0x01; "POST" -> 0x02; else -> return null }
        val path = r.path.toByteArray()
        if (!r.path.startsWith("/api/") || path.size > PATH_MAX || r.body.size > BODY_MAX) return null
        var d = bytesOf(m) + u16(path.size) + path
        val hs = ArrayList<Pair<Int, ByteArray>>()
        for ((id, name) in headerIds) {
            val v = r.headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value ?: continue
            val b = v.toByteArray()
            if (b.size > 1024) return null
            hs.add(id to b)
        }
        d += bytesOf(hs.size)
        for ((id, b) in hs) d += bytesOf(id) + u16(b.size) + b
        return d + u16(r.body.size) + r.body
    }

    /** [status u16 LE][content type 1: 0x00 none, 0x01 JSON, 0x02 text][body len u16 LE][body]. */
    fun decodeAnswer(b: ByteArray): ApiResponse? {
        if (b.size < 5) return null
        val status = b.u8(0) or (b.u8(1) shl 8)
        val ct = when (b.u8(2)) { 0x00 -> ""; 0x01 -> "application/json"; 0x02 -> "text/plain"; else -> return null }
        val n = b.u8(3) or (b.u8(4) shl 8)
        if (status !in 100..599 || b.size != 5 + n) return null
        return ApiResponse(status, ct, b.copyOfRange(5, b.size))
    }

    /** Only the local network: an IP in a private range, or a .local name. The page
     *  is ours, but this keeps the bridge from being a way out to the internet. */
    fun isLocal(hostPort: String): Boolean {
        var h = hostPort.lowercase()
        val c = h.lastIndexOf(':')
        if (c >= 0 && !h.contains("]")) h = h.substring(0, c)
        if (h.endsWith(".local")) return true
        val p = h.split('.').map { it.toIntOrNull() ?: return false }
        if (p.size != 4 || p.any { it !in 0..255 }) return false
        return p[0] == 10 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31) || (p[0] == 169 && p[1] == 254)
    }

    /** Where a Wi-Fi call goes: the host the page names when it is local, else the
     *  saved KEY address, never the internet. null: no address yet. */
    fun wifiTarget(pageHost: String, saved: String): String? {
        val h = pageHost.lowercase()
        if (h.isNotEmpty() && h != "localhost" && !h.startsWith("localhost:") && isLocal(h)) return pageHost
        return saved.ifEmpty { null }
    }
}
