// WebAuthn.kt - the JSON the phone's credential system exchanges with a
// passkey provider (WebAuthn Level 3 JSON forms), built from the KEY's CTAP2
// replies. No JSON library here: the strings are small and fixed in shape.
package io.favillakey.protocol

import java.util.Base64

object WebAuthn {
    fun b64url(d: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(d)
    fun unb64url(s: String): ByteArray = Base64.getUrlDecoder().decode(s.trim().trimEnd('='))

    fun quote(s: String): String {
        val o = StringBuilder("\"")
        for (c in s) when {
            c == '"' -> o.append("\\\"")
            c == '\\' -> o.append("\\\\")
            c.code < 0x20 -> o.append("\\u%04x".format(c.code))
            else -> o.append(c)
        }
        return o.append('"').toString()
    }

    /** clientDataJSON as a client builds it (WebAuthn 5.8.1.1's order), for a
     *  caller that gave no hash of its own: an app, whose origin is
     *  "android:apk-key-hash:<base64url SHA-256 of its signing certificate>". */
    fun clientDataJson(type: String, challengeB64url: String, origin: String, androidPackage: String? = null): ByteArray {
        var s = "{\"type\":${quote(type)},\"challenge\":${quote(challengeB64url)},\"origin\":${quote(origin)},\"crossOrigin\":false"
        if (androidPackage != null) s += ",\"androidPackageName\":${quote(androidPackage)}"
        return (s + "}").toByteArray()
    }

    fun appOrigin(signingCertSha256: ByteArray): String = "android:apk-key-hash:" + b64url(signingCertSha256)

    /** The answer to a passkey sign-in. `clientDataJson` is the one made above, or
     *  null when the caller (a browser) gave its own hash and writes its own. */
    fun assertionJson(a: Ctap.Assertion, userHandle: ByteArray, clientDataJson: ByteArray?): String {
        val id = b64url(a.credentialId)
        val cd = b64url(clientDataJson ?: "{}".toByteArray())
        var r = "{\"clientDataJSON\":\"$cd\",\"authenticatorData\":\"${b64url(a.authenticatorData)}\",\"signature\":\"${b64url(a.signature)}\""
        if (userHandle.isNotEmpty()) r += ",\"userHandle\":\"${b64url(userHandle)}\""
        r += "}"
        return "{\"id\":\"$id\",\"rawId\":\"$id\",\"type\":\"public-key\",\"authenticatorAttachment\":\"cross-platform\",\"response\":$r,\"clientExtensionResults\":{}}"
    }

    /** The answer to a passkey registration: the attestation object is the "none" one. */
    fun registrationJson(reg: Ctap.Registration, clientDataJson: ByteArray?): String {
        val id = b64url(reg.credentialId)
        val cd = b64url(clientDataJson ?: "{}".toByteArray())
        var r = "{\"clientDataJSON\":\"$cd\",\"attestationObject\":\"${b64url(reg.attestationObject)}\",\"transports\":[\"ble\",\"usb\"]," +
            "\"authenticatorData\":\"${b64url(reg.authenticatorData)}\""
        val key = Ctap.coseKey(reg.authenticatorData)?.let { Ctap.spki(it) }
        if (key != null) r += ",\"publicKeyAlgorithm\":${key.second},\"publicKey\":\"${b64url(key.first)}\""
        r += "}"
        return "{\"id\":\"$id\",\"rawId\":\"$id\",\"type\":\"public-key\",\"authenticatorAttachment\":\"cross-platform\",\"response\":$r,\"clientExtensionResults\":{\"credProps\":{\"rk\":true}}}"
    }
}
