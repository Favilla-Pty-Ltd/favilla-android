// CBOR and CTAP2: the checks the iPhone app runs (favilla-ios Tests/main.swift).
package io.favillakey.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CtapTest {
    @Test fun cborVectors() {   // RFC 8949 Appendix A
        val v = listOf(
            Cbor.int(0) to "00", Cbor.int(23) to "17", Cbor.int(24) to "1818", Cbor.int(100) to "1864", Cbor.int(1000) to "1903e8",
            Cbor.int(1_000_000) to "1a000f4240", Cbor.int(-1) to "20", Cbor.int(-100) to "3863", Cbor.int(-1000) to "3903e7",
            Cbor.Text("IETF") to "6449455446", Cbor.Bytes("01020304".unhex()) to "4401020304",
            Cbor.Array(listOf(Cbor.int(1), Cbor.int(2), Cbor.int(3))) to "83010203",
            Cbor.map(Cbor.Text("a") to Cbor.int(1), Cbor.Text("b") to Cbor.Array(listOf(Cbor.int(2), Cbor.int(3)))) to "a26161016162820203",
            Cbor.Bool(false) to "f4", Cbor.Bool(true) to "f5", Cbor.Null to "f6",
        )
        for ((c, h) in v) {
            assertEquals(h, c.encoded().hex())
            assertEquals(c, Cbor.decode(h.unhex()))
        }
        assertEquals("a2626964026474797065" + "01", Cbor.map(Cbor.Text("type") to Cbor.int(1), Cbor.Text("id") to Cbor.int(2)).encoded().hex())
        assertEquals("a201000500", Cbor.map(Cbor.int(5) to Cbor.int(0), Cbor.int(1) to Cbor.int(0)).encoded().hex())
        for (bad in listOf("0000", "5f", "44010203")) {
            try { Cbor.decode(bad.unhex()); fail("decode should refuse $bad") } catch (e: Cbor.DecodeError) {}
        }
    }

    @Test fun framing() {
        assertEquals(listOf("83000104"), Ctap.frames(Ctap.CMD_MSG, Ctap.getInfo, 20).map { it.hex() })
        assertEquals(listOf("810003010203"), Ctap.frames(Ctap.CMD_PING, "010203".unhex(), 20).map { it.hex() })
        val big = ByteArray(50) { it.toByte() }
        val fs = Ctap.frames(Ctap.CMD_MSG, big, 20)
        assertEquals(3, fs.size)
        val r = Ctap.Reassembler()
        var got: Ctap.Event? = null
        for (f in fs) got = r.feed(f) ?: got
        assertArrayEquals(big, (got as Ctap.Event.Message).body)
        assertEquals(0x02, (Ctap.Reassembler().feed("82000102".unhex()) as Ctap.Event.Keepalive).state)
        assertEquals(0x06, (Ctap.Reassembler().feed("bf000106".unhex()) as Ctap.Event.Error).code)
        try { Ctap.Reassembler().feed("0001".unhex()); fail("a continuation with nothing open") } catch (e: Ctap.FramingFailure) {}
    }

    private val cdh = ByteArray(32) { (0xC0 + it).toByte() }

    @Test fun requests() {
        val ga = Ctap.getAssertion("example.com", cdh, emptyList(), true)
        assertEquals(0x02, ga.u8(0))
        val m = Cbor.decode(ga.copyOfRange(1, ga.size))
        assertEquals("example.com", m[1]?.string); assertArrayEquals(cdh, m[2]?.data); assertNull(m[3])
        assertEquals(Cbor.Bool(true), m[5]?.get("up")); assertEquals(Cbor.Bool(true), m[5]?.get("uv"))
        val ga2 = Cbor.decode(Ctap.getAssertion("example.com", cdh, listOf("0102".unhex()), false).drop(1).toByteArray())
        val allow = (ga2[3] as Cbor.Array).v
        assertEquals("public-key", allow[0]["type"]?.string); assertEquals("0102", allow[0]["id"]?.data?.hex())
        assertEquals(Cbor.Bool(false), ga2[5]?.get("uv"))
        val mc = Ctap.makeCredential("example.com", cdh, "75736572".unhex(), "you", listOf(-7, -8))
        assertEquals(0x01, mc.u8(0))
        val c = Cbor.decode(mc.copyOfRange(1, mc.size))
        assertEquals("example.com", c[2]?.get("id")?.string); assertEquals("you", c[3]?.get("name")?.string)
        val algs = (c[4] as Cbor.Array).v
        assertEquals(2, algs.size); assertEquals(Cbor.int(-7), algs[0]["alg"]); assertEquals(Cbor.Bool(true), c[7]?.get("rk"))
    }

    private val credId = ByteArray(34) { (0x40 + it).toByte() }
    private val x = ByteArray(32) { 0x51 }
    private val y = ByteArray(32) { 0x52 }
    private fun authReg(): ByteArray {
        val cose = Cbor.map(Cbor.int(1) to Cbor.int(2), Cbor.int(3) to Cbor.int(-7), Cbor.int(-1) to Cbor.int(1), Cbor.int(-2) to Cbor.Bytes(x), Cbor.int(-3) to Cbor.Bytes(y))
        return Ctap.sha256("webauthn.io".toByteArray()) + bytesOf(0x45) + bytesOf(0, 0, 0, 9) + ByteArray(16) { 0x0A } + bytesOf(0, credId.size) + credId + cose.encoded()
    }

    @Test fun registrationIsHandedOverAsNone() {
        val auth = authReg()
        assertArrayEquals(credId, Ctap.credentialId(auth))
        val noAt = auth.copyOf(); noAt[32] = 0x05
        assertNull(Ctap.credentialId(noAt))
        val att = Cbor.map(Cbor.Text("alg") to Cbor.int(-7), Cbor.Text("sig") to Cbor.Bytes("3045".unhex()))
        val resp = bytesOf(0x00) + Cbor.map(Cbor.int(1) to Cbor.Text("packed"), Cbor.int(2) to Cbor.Bytes(auth), Cbor.int(3) to att).encoded()
        val r = Ctap.parseRegistration(resp)
        assertEquals("packed", r.fmt); assertArrayEquals(credId, r.credentialId)
        val obj = Cbor.decode(r.attestationObject)
        assertEquals("none", obj["fmt"]?.string); assertArrayEquals(auth, obj["authData"]?.data); assertEquals(Cbor.Map(emptyList()), obj["attStmt"])
        // canonical order: "fmt" (3 letters), then "attStmt", then "authData"
        assertTrue(r.attestationObject.hex().startsWith("a363666d74646e6f6e656761747453746d74a0686175746844617461"))
        val p = Cbor.decode(Ctap.parseRegistration(resp, passAttestation = true).attestationObject)
        assertEquals("packed", p["fmt"]?.string); assertEquals(att, p["attStmt"])
        // the public key for the phone's JSON
        val key = Ctap.spki(Ctap.coseKey(auth)!!)!!
        assertEquals(-7, key.second); assertEquals(91, key.first.size)
        assertEquals("3059301306072a8648ce3d020106082a8648ce3d03010703420004" + x.hex() + y.hex(), key.first.hex())
        val json = WebAuthn.registrationJson(r, null)
        assertTrue(json.contains("\"publicKeyAlgorithm\":-7") && json.contains("\"attestationObject\":\"" + WebAuthn.b64url(r.attestationObject) + "\""))
        val c = Ctap.check(auth, "webauthn.io")!!
        assertTrue(c.rpHashMatches && c.up && c.uv && c.at); assertEquals(9L, c.signCount)
        assertTrue(c.problems(uvRequired = true, creating = true).isEmpty())
        assertEquals(1, Ctap.check(auth, "example.com")!!.problems(false, false).size)
    }

    @Test fun assertion() {
        val auth = Ctap.sha256("example.com".toByteArray()) + bytesOf(0x05, 0, 0, 0, 2)
        val resp = bytesOf(0x00) + Cbor.map(
            Cbor.int(1) to Cbor.map(Cbor.Text("id") to Cbor.Bytes(credId), Cbor.Text("type") to Cbor.Text("public-key")),
            Cbor.int(2) to Cbor.Bytes(auth), Cbor.int(3) to Cbor.Bytes("3046".unhex()),
        ).encoded()
        val a = Ctap.parseAssertion(resp)
        assertArrayEquals(credId, a.credentialId); assertEquals(0, a.userHandle.size)   // with an allow list the KEY sends no user
        val json = WebAuthn.assertionJson(a, "75736572".unhex(), null)
        assertTrue(json.contains("\"userHandle\":\"dXNlcg\"") && json.contains("\"signature\":\"MEY\""))
        try { Ctap.parseAssertion(bytesOf(0x2E)); fail() } catch (e: Ctap.Status) { assertEquals(0x2E, e.status) }
        assertNotNull(Ctap.statusText(0x2E, false))
    }

    @Test fun clientData() {
        val cd = String(WebAuthn.clientDataJson("webauthn.get", "AAEC", WebAuthn.appOrigin(ByteArray(32) { 0xFF.toByte() }), "com.example.app"))
        assertEquals("{\"type\":\"webauthn.get\",\"challenge\":\"AAEC\",\"origin\":\"android:apk-key-hash:__________________________________________8\",\"crossOrigin\":false,\"androidPackageName\":\"com.example.app\"}", cd)
        assertArrayEquals(bytesOf(0, 1, 2), WebAuthn.unb64url("AAEC"))
    }
}
