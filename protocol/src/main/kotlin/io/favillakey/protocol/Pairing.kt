// Pairing.kt - one pairing attempt with the KEY (needs PAIR A PHONE open on it).
// Protocol doc, "Pairing"; the twin of Pairing in the iPhone app's AppChannel.swift.
package io.favillakey.protocol

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import javax.crypto.KeyAgreement

object P256 {
    val params: ECParameterSpec by lazy {
        val p = AlgorithmParameters.getInstance("EC")
        p.init(ECGenParameterSpec("secp256r1"))
        p.getParameterSpec(ECParameterSpec::class.java)
    }

    private fun fixed32(v: BigInteger): ByteArray {
        val b = v.toByteArray()
        return when {
            b.size == 32 -> b
            b.size > 32 -> b.copyOfRange(b.size - 32, b.size)
            else -> ByteArray(32 - b.size) + b
        }
    }

    /** 0x04 || x || y, 65 bytes. */
    fun uncompressed(pub: PublicKey): ByteArray {
        val w = (pub as ECPublicKey).w
        return bytesOf(0x04) + fixed32(w.affineX) + fixed32(w.affineY)
    }

    fun publicKey(uncompressed: ByteArray): PublicKey {
        require(uncompressed.size == 65 && uncompressed.u8(0) == 0x04) { "not an uncompressed P-256 point" }
        val x = BigInteger(1, uncompressed.copyOfRange(1, 33))
        val y = BigInteger(1, uncompressed.copyOfRange(33, 65))
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), params))
    }

    fun privateKey(scalar: ByteArray): PrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, scalar), params))

    /** The ECDH x coordinate, 32 bytes. */
    fun shared(priv: PrivateKey, peer: PublicKey): ByteArray {
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(priv)
        ka.doPhase(peer, true)
        return ka.generateSecret()
    }

    fun generate(): Pair<PrivateKey, ByteArray> {
        val g = KeyPairGenerator.getInstance("EC")
        g.initialize(ECGenParameterSpec("secp256r1"))
        val kp = g.generateKeyPair()
        return kp.private to uncompressed(kp.public)
    }
}

class Pairing(private val priv: PrivateKey, val extPub: ByteArray, val nonce: ByteArray) {
    companion object {
        fun fresh(): Pairing {
            val (priv, pub) = P256.generate()
            val n = ByteArray(16)
            SecureRandom().nextBytes(n)
            return Pairing(priv, pub, n)
        }
    }

    /** [0x20][C], C = H("FAVILLA-COMMIT-1", extPub || nonce). */
    val commit: ByteArray get() = bytesOf(AppChannel.PAIR_COMMIT) + hmac("FAVILLA-COMMIT-1".toByteArray(), extPub + nonce)

    /** [0x22][extPub 65][nonce 16]. */
    val reveal: ByteArray get() = bytesOf(AppChannel.PAIR_REVEAL) + extPub + nonce

    class Derived(val creds: Credentials, val code: String)

    /** From the KEY's [0xA0][keyPub 65][clientId 8]: the channel key and the 6-digit code. */
    fun derive(a0: ByteArray): Derived {
        if (a0.size != 1 + 65 + 8 || a0.u8(0) != AppChannel.R_PAIR_KEY) throw AppChannel.Short()
        val keyPub = a0.copyOfRange(1, 66)
        val clientId = a0.copyOfRange(66, 74)
        val z = P256.shared(priv, P256.publicKey(keyPub))
        val prk = hmac("FAVILLA-CHAN-1".toByteArray(), z)
        val k = hmac(prk, "key".toByteArray() + extPub + keyPub + bytesOf(1))
        val t = hmac(prk, "code".toByteArray() + extPub + keyPub + bytesOf(1))
        val n = ((t.u8(0).toLong() shl 24) or (t.u8(1).toLong() shl 16) or (t.u8(2).toLong() shl 8) or t.u8(3).toLong()) % 1_000_000
        return Derived(Credentials(k, clientId), "%06d".format(n))
    }

    /** The KEY's [0xA1][clientId 8][ctr 0][status][mac16]: the status, once the mac has passed. */
    fun done(a1: ByteArray, creds: Credentials): Int {
        val a = AppChannel.open(a1, creds)
        if (a.rsp != AppChannel.R_PAIR_DONE || a.body.size != 1) throw AppChannel.Short()
        return a.body.u8(0)
    }
}
