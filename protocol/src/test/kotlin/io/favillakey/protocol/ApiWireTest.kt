package io.favillakey.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiWireTest {
    @Test fun theDocsVector() {   // docs/BLE_PASSKEY_PROTOCOL.md, "NOSTR over Bluetooth"; also in the iPhone app's tests
        val r = ApiRequest("POST", "key.bluetooth", "/api/sign", mapOf("x-favilla-session" to "ab", "X-Favilla-Ctr" to "7", "Accept" to "*/*"), "{}".toByteArray(), 30_000)
        assertEquals("0209002f6170692f7369676e0201020061620301003702007b7d", ApiWire.encode(r)!!.hex())
        val a = ApiWire.decodeAnswer("c800010200 7b7d".unhex())!!
        assertEquals(200, a.status); assertEquals("application/json", a.contentType); assertEquals("{}", String(a.body))
        assertNull(ApiWire.decodeAnswer("c800010300 7b7d".unhex()))
        assertNull(ApiWire.encode(ApiRequest("PUT", "", "/api/x", emptyMap(), ByteArray(0), 1)))
        assertNull(ApiWire.encode(ApiRequest("GET", "", "/other", emptyMap(), ByteArray(0), 1)))
        assertNull(ApiWire.encode(ApiRequest("POST", "", "/api/x", emptyMap(), ByteArray(ApiWire.BODY_MAX + 1), 1)))
    }

    @Test fun wifiStaysOnTheLocalNetwork() {
        assertTrue(ApiWire.isLocal("192.168.1.9") && ApiWire.isLocal("10.0.0.2:80") && ApiWire.isLocal("favilla.local") && ApiWire.isLocal("172.20.1.1"))
        assertTrue(!ApiWire.isLocal("example.com") && !ApiWire.isLocal("8.8.8.8") && !ApiWire.isLocal("172.32.0.1") && !ApiWire.isLocal("key.bluetooth"))
        assertEquals("192.168.1.9", ApiWire.wifiTarget("192.168.1.9", ""))
        assertNull(ApiWire.wifiTarget("example.com", ""))
        // A non-local page host goes to the saved KEY address, never the internet.
        assertEquals("192.168.20.24", ApiWire.wifiTarget("key.bluetooth", "192.168.20.24"))
        assertEquals("192.168.20.24", ApiWire.wifiTarget("relay.example.com", "192.168.20.24"))
        assertEquals("192.168.20.24", ApiWire.wifiTarget("localhost:8080", "192.168.20.24"))
    }

    @Test fun anApiCallThroughThePretendKey() = kotlinx.coroutines.runBlocking {
        // A 20 KB answer crosses hundreds of reports and keystream blocks.
        val key = FakeKey()
        val p = KeyPairing(key); key.notify = { p.onNotify(it) }
        val creds = p.run {}
        val ch = KeyChannel(key, creds, MemoryCounter())
        key.notify = { ch.onNotify(it) }
        key.apiBody = ByteArray(20_000) { (it * 31).toByte() }
        val a = ch.request(AppChannel.C_API, ApiWire.encode(ApiRequest("GET", "", "/api/status", emptyMap(), ByteArray(0), 5000))!!)
        assertEquals(AppChannel.R_API, a.rsp)
        val r = ApiWire.decodeAnswer(a.body)!!
        assertEquals(200, r.status); assertTrue(r.body.contentEquals(key.apiBody))
        assertEquals("/api/status", key.apiPaths.single())
    }
}
