package io.github.daddymean.agentickeyboard.provenance

import java.security.MessageDigest
import java.text.Normalizer
import java.util.Base64

/**
 * Proof of Thought receipt format v1 (spec §6). Pure Kotlin so the exact bytes can be
 * pinned by golden tests and reproduced by the off-device verifier.
 *
 * - Payload: canonical JSON (keys sorted, no whitespace, UTF-8, integers and strings only).
 * - Token: `⟦pot1.<b64url payload>.<b64url raw r‖s signature>⟧`, ES256 over the payload bytes.
 * - Text hash: SHA-256 of the receipt's nonce followed by the [normalize]d text (tokens removed
 *   first). Salting with the per-receipt nonce keeps identical messages from linking receipts
 *   across apps or a "new identity", and stops a short message being confirmed by guessing.
 */
object ReceiptFormat {

    const val VERSION = 1
    const val TOKEN_PREFIX = "⟦pot1."
    const val TOKEN_SUFFIX = "⟧"

    private val TOKEN = Regex("""\s*⟦pot1\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+⟧""")
    private val B64URL = Base64.getUrlEncoder().withoutPadding()

    /**
     * What the hash covers: receipt tokens removed, Unicode NFC, CRLF/CR to LF, trailing
     * whitespace stripped per line, leading and trailing blank lines removed. Smart quotes
     * and markdown are left alone on purpose: a rewrite there must show as "changed".
     */
    fun normalize(text: CharSequence): String {
        val noTokens = TOKEN.replace(text, "")
        val nfc = Normalizer.normalize(noTokens, Normalizer.Form.NFC)
        val lines = nfc.replace("\r\n", "\n").replace('\r', '\n').split('\n').map { it.trimEnd() }
        val first = lines.indexOfFirst { it.isNotEmpty() }
        if (first < 0) return ""
        val last = lines.indexOfLast { it.isNotEmpty() }
        return lines.subList(first, last + 1).joinToString("\n")
    }

    fun textHash(nonce: ByteArray, text: CharSequence): String =
        b64url(sha256(nonce + normalize(text).toByteArray(Charsets.UTF_8)))

    /** First 8 bytes of SHA-256 over the public key's X.509 SubjectPublicKeyInfo, as hex. */
    fun keyId(encodedPublicKey: ByteArray): String =
        sha256(encodedPublicKey).copyOf(8).joinToString("") { "%02x".format(it) }

    /**
     * Integer percentages of [counts] that sum to 100 (largest remainder), keyed by the
     * receipt's short names. All zero when the field is empty.
     */
    fun shares(counts: Map<Origin, Int>): Map<String, Int> {
        val total = counts.values.sum()
        val keys = Origin.entries
        if (total <= 0) return keys.associate { shortName(it) to 0 }
        val exact = keys.map { (counts[it] ?: 0) * 100.0 / total }
        val floors = exact.map { it.toInt() }.toMutableList()
        var left = 100 - floors.sum()
        exact.indices.sortedByDescending { exact[it] - floors[it] }.forEach { if (left > 0) { floors[it]++; left-- } }
        return keys.indices.associate { shortName(keys[it]) to floors[it] }
    }

    fun shortName(origin: Origin): String = when (origin) {
        Origin.TYPED -> "ty"
        Origin.SWIPED -> "sw"
        Origin.ASSISTED -> "as"
        Origin.AI -> "ai"
        Origin.PASTED -> "pa"
        Origin.INSERTED -> "in"
        Origin.UNWITNESSED -> "uw"
    }

    /** The bucketed stats as the receipt's `st` object; `rc` is omitted when unknown. */
    fun stats(snapshot: CompositionStats.Snapshot): Map<String, String> = buildMap {
        put("lp", level(snapshot.longPauses))
        put("nl", level(snapshot.nonlinear))
        snapshot.rhythm?.let { put("rc", level(it)) }
        put("rv", level(snapshot.revision))
        put("sm", level(snapshot.sessionLength))
    }

    private fun level(l: CompositionStats.Level) = when (l) {
        CompositionStats.Level.LOW -> "low"
        CompositionStats.Level.MID -> "mid"
        CompositionStats.Level.HIGH -> "high"
        CompositionStats.Level.VERY_HIGH -> "very_high"
    }

    /** Canonical JSON: object keys sorted, no whitespace; values are Int, String or Map. */
    fun canonicalJson(value: Any): String = StringBuilder().also { writeJson(value, it) }.toString()

    private fun writeJson(value: Any, out: StringBuilder) {
        when (value) {
            is Int -> out.append(value)
            is String -> writeString(value, out)
            is Map<*, *> -> {
                out.append('{')
                value.entries.map { it.key as String to it.value!! }.sortedBy { it.first }.forEachIndexed { i, (k, v) ->
                    if (i > 0) out.append(',')
                    writeString(k, out)
                    out.append(':')
                    writeJson(v, out)
                }
                out.append('}')
            }
            is List<*> -> {
                out.append('[')
                value.forEachIndexed { i, v -> if (i > 0) out.append(','); writeJson(v!!, out) }
                out.append(']')
            }
            else -> throw IllegalArgumentException("unsupported JSON value ${value::class.java.simpleName}")
        }
    }

    private fun writeString(s: String, out: StringBuilder) {
        out.append('"')
        for (c in s) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c < ' ' -> out.append("\\u%04x".format(c.code))
                else -> out.append(c)
            }
        }
        out.append('"')
    }

    fun token(payload: ByteArray, rawSignature: ByteArray): String =
        TOKEN_PREFIX + b64url(payload) + "." + b64url(rawSignature) + TOKEN_SUFFIX

    /**
     * An ASN.1 DER ECDSA signature (what java.security and Android Keystore return) as the
     * fixed-width r‖s form JOSE/WebCrypto use, [size] bytes per half (32 for P-256).
     */
    fun derToRaw(der: ByteArray, size: Int = 32): ByteArray {
        require(der.size >= 8 && der[0] == 0x30.toByte()) { "not a DER ECDSA signature" }
        var i = 2
        if (der[1].toInt() and 0x80 != 0) i = 2 + (der[1].toInt() and 0x7f)
        fun readInt(): ByteArray {
            require(der[i] == 0x02.toByte()) { "not a DER INTEGER" }
            val len = der[i + 1].toInt() and 0xff
            val bytes = der.copyOfRange(i + 2, i + 2 + len)
            i += 2 + len
            val trimmed = bytes.dropWhile { it == 0.toByte() }.toByteArray()
            require(trimmed.size <= size) { "integer too long" }
            return ByteArray(size - trimmed.size) + trimmed
        }
        return readInt() + readInt()
    }

    /** The reverse of [derToRaw], for verifying a token's signature with java.security. */
    fun rawToDer(raw: ByteArray): ByteArray {
        val half = raw.size / 2
        fun int(bytes: ByteArray): ByteArray {
            var b = bytes.dropWhile { it == 0.toByte() }.toByteArray()
            if (b.isEmpty()) b = byteArrayOf(0)
            if (b[0].toInt() and 0x80 != 0) b = byteArrayOf(0) + b
            return byteArrayOf(0x02, b.size.toByte()) + b
        }
        val body = int(raw.copyOfRange(0, half)) + int(raw.copyOfRange(half, raw.size))
        return byteArrayOf(0x30, body.size.toByte()) + body
    }

    /**
     * The key card a recipient's verifier needs once per key (spec §6.4): the public key and
     * the attestation chain, leaf first. Carries no text and no device identifiers beyond
     * what the attestation certificate itself states.
     */
    fun keyCard(encodedPublicKey: ByteArray, chain: List<ByteArray>): String = canonicalJson(
        mapOf(
            "chain" to chain.map { b64(it) },
            "kid" to keyId(encodedPublicKey),
            "pub" to b64(encodedPublicKey),
            "type" to "pot-keycard",
            "v" to VERSION
        )
    )

    fun b64url(bytes: ByteArray): String = B64URL.encodeToString(bytes)
    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
}
