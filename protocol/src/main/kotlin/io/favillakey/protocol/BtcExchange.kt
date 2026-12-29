// BtcExchange.kt - what crosses between the wallet and a signer as QR codes:
//  - from the KEY: its key as UR crypto-account (BCR-2020-015), a Coldcard-style
//    JSON, or a text descriptor (the KEY's Export pages show all three)
//  - to the KEY: a multisig wallet to register, as the Coldcard text config in
//    ur:bytes (what Sparrow's "Keystone Multisig" export shows)
//  - both ways: a PSBT as ur:crypto-psbt
// Twin of favilla-ios BitcoinCore/Sources/FavillaBitcoin/Exchange.swift.
package io.favillakey.protocol

object Exchange {
    // MARK: PSBT

    /** An animated QR of a PSBT. 150 bytes a frame makes a version-10 code in upper case, the size the KEY itself
     *  shows and its camera reads well; the KEY's reader takes up to 32 frames. */
    fun psbtEncoder(p: PSBT, maxFragment: Int = 150): UREncoder =
        UREncoder("crypto-psbt", URCBOR.Bytes(p.serialized()).encoded(), maxFragment)

    /** The PSBT in a finished UR of type crypto-psbt (or psbt, the newer name for the same thing). */
    fun psbt(type: String, cbor: ByteArray): PSBT? {
        if (type != "crypto-psbt" && type != "psbt") return null
        val d = URCBOR.decode(cbor)?.data ?: return null
        return PSBT.parse(d)
    }

    // MARK: Keys from a signer

    /** One key a signer offers, and the script type it is offered for. */
    data class OfferedKey(val key: DescriptorKey, val multisig: Boolean)   // wsh (a cosigner key) or wpkh (a single-sig account)

    /** Reads whatever a signer's export QR holds: a finished UR (crypto-account, or bytes holding text) or plain text
     *  (a descriptor, a Coldcard-style JSON, or "[fp/path]xpub"). */
    fun keys(type: String?, payload: ByteArray): List<OfferedKey> {
        if (type == "crypto-account") { URCBOR.decode(payload)?.let { return account(it) } }
        if (type == "crypto-hdkey") {
            val c = URCBOR.decode(payload)
            val k = c?.let { hdkey(it, null) }
            if (k != null) return listOf(OfferedKey(k, k.path.firstOrNull() == (48L or BIP32Path.HARDENED)))
        }
        if (type == "bytes") { URCBOR.decode(payload)?.data?.let { return keys(String(it, Charsets.UTF_8)) } }
        return if (type == null) keys(String(payload, Charsets.UTF_8)) else emptyList()
    }

    fun keys(text: String): List<OfferedKey> {
        val t = text.trim()
        Descriptor.parse(t)?.let { d -> return d.keys.map { OfferedKey(it, d.isMultisig) } }
        if (t.startsWith("{")) { MiniJson.obj(t)?.let { return json(it) } }
        DescriptorKey.parse(t)?.let { k ->
            if (!k.fingerprint.contentEquals(bytesOf(0, 0, 0, 0)))
                return listOf(OfferedKey(k, k.path.firstOrNull() == (48L or BIP32Path.HARDENED)))
        }
        return emptyList()
    }

    /** The Coldcard-style JSON the KEY shows on page 2 of an export:
     *  {"xfp","p2wsh_deriv","p2wsh"} for a cosigner key, {"xfp","bip84":{"deriv","xpub"}} for single-sig. */
    @Suppress("UNCHECKED_CAST")
    internal fun json(o: Map<String, Any?>): List<OfferedKey> {
        val fp = (o["xfp"] as? String)?.let { runCatching { it.unhex() }.getOrNull() }
        if (fp == null || fp.size != 4) return emptyList()
        val out = ArrayList<OfferedKey>()
        val x = o["p2wsh"] as? String; val dStr = o["p2wsh_deriv"] as? String
        if (x != null && dStr != null) {
            val d = BIP32Path.parse(dStr); val k = HDKey.fromBase58(x)
            if (d != null && k != null) out.add(OfferedKey(DescriptorKey(fp, d, k), true))
        }
        val b = o["bip84"] as? Map<String, Any?>
        if (b != null) {
            val bx = (b["xpub"] as? String) ?: (b["_pub"] as? String)
            val d = (b["deriv"] as? String)?.let { BIP32Path.parse(it) }
            val k = bx?.let { HDKey.fromBase58(it) }
            if (bx != null && d != null && k != null) out.add(OfferedKey(DescriptorKey(fp, d, k), false))
        }
        return out
    }

    /** crypto-account: {1: master fingerprint, 2: [404(303{...}) wpkh, 401(303{...}) wsh, ...]}. */
    internal fun account(c: URCBOR): List<OfferedKey> {
        val mfp = c[1uL]?.uintValue
        val out = ArrayList<OfferedKey>()
        for (item in c[2uL]?.list ?: emptyList()) {
            // Peel script-expression tags down to the hdkey: 404 wpkh, 401 wsh, 400 sh (wrapped segwit, not used here).
            val tags = ArrayList<ULong>(); var v = item
            while (v.tag != null && v.tag != 303uL) { tags.add(v.tag!!); v = v.untagged }
            val k = hdkey(v, mfp) ?: continue
            if (tags == listOf(404uL)) out.add(OfferedKey(k, false))
            else if (tags == listOf(401uL)) out.add(OfferedKey(k, true))
        }
        return out
    }

    /** crypto-hdkey (tag 303): {3: key, 4: chain code, 6: 304({1:[index,hardened,...],2:master fp,3:depth}), 8: parent fp}. */
    internal fun hdkey(c: URCBOR, masterFp: ULong?): DescriptorKey? {
        val m = c.untagged
        val pub = m[3uL]?.data; val cc = m[4uL]?.data
        if (pub == null || pub.size != 33 || cc == null || cc.size != 32 || !Secp256k1.isValidPublicKey(pub)) return null
        val path = ArrayList<Long>()
        val origin = m[6uL]?.untagged
        val comps = origin?.get(1uL)?.list ?: emptyList()
        var i = 0
        while (i + 1 < comps.size) {
            val idx = comps[i].uintValue ?: return null
            if (idx >= BIP32Path.HARDENED.toULong()) return null
            path.add(idx.toLong() or (if ((comps[i + 1] as? URCBOR.Bool_)?.b == true) BIP32Path.HARDENED else 0L))
            i += 2
        }
        val fpv = origin?.get(2uL)?.uintValue ?: masterFp ?: return null
        fun be(v: ULong): ByteArray = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        val net = if (m[5uL]?.untagged?.get(2uL)?.uintValue == 1uL) BitcoinNetwork.TESTNET else BitcoinNetwork.MAINNET
        val key = HDKey(
            depth = (origin?.get(3uL)?.uintValue ?: path.size.toULong()).toInt() and 0xFF,
            parentFingerprint = be(m[8uL]?.uintValue ?: 0uL),
            childNumber = path.lastOrNull() ?: 0L,
            chainCode = cc, publicKey = pub, network = net,
        )
        return DescriptorKey(be(fpv), path, key)
    }

    // MARK: A multisig wallet for a signer to register

    /** The Coldcard text config: the KEY registers a wallet from this (see KeyMenu.addTheWallet). */
    fun multisigConfig(name: String, d: Descriptor): String? {
        val m = (d.kind as? Descriptor.Kind.WshSortedMulti)?.m ?: return null
        val clean = name.filter { it.code in 0x20..0x7E }.take(20)
        val sb = StringBuilder("Name: ${if (clean.isEmpty()) "Multisig" else clean}\nPolicy: $m of ${d.keys.size}\nFormat: P2WSH\n")
        for (k in d.keys) {
            sb.append("\nDerivation: m/" + k.path.joinToString("/") { if (it >= BIP32Path.HARDENED) "${it - BIP32Path.HARDENED}'" else "$it" })
            sb.append("\n${k.fingerprint.hex().uppercase()}: ${k.key.base58}\n")
        }
        return sb.toString()
    }

    fun multisigConfigEncoder(name: String, d: Descriptor, maxFragment: Int = 150): UREncoder? =
        multisigConfig(name, d)?.let { UREncoder("bytes", URCBOR.Bytes(it.toByteArray(Charsets.UTF_8)).encoded(), maxFragment) }

    /** Reads a Coldcard text config back into a descriptor (to import a wallet made in Sparrow or another coordinator). */
    fun descriptorFromMultisigConfig(text: String): Pair<String, Descriptor>? {
        var name = "Multisig"; var m = 0; var global: List<Long>? = null; var current: List<Long>? = null
        val keys = ArrayList<DescriptorKey>()
        for (raw in text.split(Regex("\\r?\\n"))) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val colon = line.indexOf(':'); if (colon < 0) continue
            val k = line.substring(0, colon).trim(); val v = line.substring(colon + 1).trim()
            when (k.lowercase()) {
                "name" -> name = v
                "policy" -> m = v.split(" ").firstOrNull()?.toIntOrNull() ?: 0
                "format" -> if (v.uppercase() != "P2WSH") return null
                "derivation" -> {
                    val p = BIP32Path.parse(v) ?: return null
                    if (keys.isEmpty() && global == null && current == null) global = p
                    current = p
                }
                else -> {
                    val fp = runCatching { k.unhex() }.getOrNull()
                    val x = HDKey.fromBase58(v)
                    val p = current ?: global
                    if (fp == null || fp.size != 4 || x == null || p == null) return null
                    keys.add(DescriptorKey(fp, p, x))
                }
            }
        }
        if (keys.size < 2 || m !in 1..keys.size || keys.map { it.key.publicKey.hex() }.toSet().size != keys.size) return null
        return name to Descriptor.multisig(m, keys)
    }
}

/** Just enough JSON to read a signer's Coldcard-style export object into a Map.
 *  A parse failure is the sentinel FAIL; JSON null is NULL (mapped to a Kotlin null in the result). */
internal object MiniJson {
    private val FAIL = Any()
    private val NULL = Any()

    /** The JSON's depth is bounded by the reader's recursion: a text nested deeper than this is refused. */
    const val MAX_DEPTH = 64

    fun obj(text: String): Map<String, Any?>? {
        if (tooDeep(text)) return null
        val p = P(text)
        p.ws()
        val v = p.value()
        p.ws()
        @Suppress("UNCHECKED_CAST")
        return if (p.done && v is Map<*, *>) v as Map<String, Any?> else null
    }

    /** Brackets outside strings never nest deeper than MAX_DEPTH (the text may come from another app). */
    private fun tooDeep(s: String): Boolean {
        var depth = 0; var inString = false; var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (inString) { if (ch == '\\') i++ else if (ch == '"') inString = false }
            else when (ch) {
                '"' -> inString = true
                '{', '[' -> { depth++; if (depth > MAX_DEPTH) return true }
                '}', ']' -> depth--
            }
            i++
        }
        return false
    }

    private class P(val s: String) {
        var i = 0
        val done: Boolean get() = i >= s.length
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }

        /** Returns a parsed value, NULL for JSON null, or FAIL on a parse error. */
        fun value(): Any {
            ws()
            if (i >= s.length) return FAIL
            return when (s[i]) {
                '{' -> objectValue()
                '[' -> arrayValue()
                '"' -> stringValue()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", NULL)
                else -> numberValue()
            }
        }

        private fun unwrap(v: Any): Any? = if (v === NULL) null else v

        private fun objectValue(): Any {
            i++ // {
            val m = LinkedHashMap<String, Any?>()
            ws(); if (i < s.length && s[i] == '}') { i++; return m }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') return FAIL
                val key = stringValue(); if (key === FAIL) return FAIL
                ws(); if (i >= s.length || s[i] != ':') return FAIL; i++
                val v = value(); if (v === FAIL) return FAIL
                m[key as String] = unwrap(v)
                ws()
                if (i >= s.length) return FAIL
                when (s[i]) { ',' -> { i++; continue }; '}' -> { i++; return m }; else -> return FAIL }
            }
        }

        private fun arrayValue(): Any {
            i++ // [
            val a = ArrayList<Any?>()
            ws(); if (i < s.length && s[i] == ']') { i++; return a }
            while (true) {
                val v = value(); if (v === FAIL) return FAIL
                a.add(unwrap(v))
                ws()
                if (i >= s.length) return FAIL
                when (s[i]) { ',' -> { i++; continue }; ']' -> { i++; return a }; else -> return FAIL }
            }
        }

        private fun stringValue(): Any {
            if (s[i] != '"') return FAIL
            i++
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) return FAIL
                        when (val e = s[i++]) {
                            '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                            'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                            'b' -> sb.append('\b'); 'f' -> sb.append('\u000C')
                            'u' -> { if (i + 4 > s.length) return FAIL; sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> sb.append(e)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            return FAIL
        }

        private fun literal(word: String, v: Any): Any {
            if (i + word.length > s.length || s.substring(i, i + word.length) != word) return FAIL
            i += word.length
            return v
        }

        private fun numberValue(): Any {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            return s.substring(start, i).toDoubleOrNull() ?: FAIL
        }
    }
}
