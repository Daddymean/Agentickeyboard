package io.github.daddymean.agentickeyboard.provenance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

class ReceiptTest {

    /** A software P-256 key per app: the same contract as the Keystore signer. */
    private class SoftwareSigner : ReceiptSigner {
        val keys = HashMap<String, KeyPair>()
        private fun key(app: String) = keys.getOrPut(app) {
            KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        }
        override fun publicKey(app: String) = key(app).public.encoded
        override fun sign(app: String, data: ByteArray): ByteArray =
            Signature.getInstance("SHA256withECDSA").run { initSign(key(app).private); update(data); sign() }
        override fun attestationChain(app: String) = listOf(byteArrayOf(1, 2, 3))
        override fun rotateAll() = keys.clear()
    }

    private fun typedLedger(text: String) = OriginLedger().apply {
        begin(0, 0, 0L)
        text.forEachIndexed { i, c -> commit(c.toString(), Origin.TYPED, 1, i * 150L) }
    }

    private val fixedRandom = object : SecureRandom() {
        override fun nextBytes(bytes: ByteArray) = bytes.fill(7)
    }

    @Test
    fun normalizationIgnoresLineEndingsTrailingSpaceAndTokens() {
        val a = "Hello  \r\nworld\r\n\r\n"
        val b = "\n\nHello\nworld ⟦pot1.abc_-.def⟧"
        assertEquals("Hello\nworld", ReceiptFormat.normalize(a))
        assertEquals(ReceiptFormat.normalize(a), ReceiptFormat.normalize(b))
        val n = ByteArray(12) { 7 }
        // NFC: a precomposed é and e + combining acute hash the same.
        assertEquals(ReceiptFormat.textHash(n, "café"), ReceiptFormat.textHash(n, "café"))
        // Smart quotes are a real change.
        assertFalse(ReceiptFormat.textHash(n, "\"hi\"") == ReceiptFormat.textHash(n, "“hi”"))
    }

    @Test
    fun canonicalJsonIsSortedAndCompact() {
        val json = ReceiptFormat.canonicalJson(mapOf("b" to 1, "a" to mapOf("z" to "q\"x", "y" to 2), "c" to listOf("s", 3)))
        assertEquals("""{"a":{"y":2,"z":"q\"x"},"b":1,"c":["s",3]}""", json)
    }

    @Test
    fun sharesSumTo100WithLargestRemainder() {
        val s = ReceiptFormat.shares(mapOf(Origin.TYPED to 1, Origin.AI to 1, Origin.PASTED to 1))
        assertEquals(100, s.values.sum())
        assertEquals(listOf(33, 33, 34).sorted(), listOf(s["ty"], s["ai"], s["pa"]).map { it!! }.sorted())
        assertEquals(0, ReceiptFormat.shares(emptyMap()).values.sum())
    }

    @Test
    fun derAndRawSignaturesRoundTrip() {
        val signer = SoftwareSigner()
        repeat(50) {
            val der = signer.sign("app", "m$it".toByteArray())
            val raw = ReceiptFormat.derToRaw(der)
            assertEquals(64, raw.size)
            assertTrue(Signature.getInstance("SHA256withECDSA").run {
                initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(signer.publicKey("app"))))
                update("m$it".toByteArray())
                verify(ReceiptFormat.rawToDer(raw))
            })
        }
    }

    @Test
    fun anIssuedReceiptVerifiesAndMatchesOnlyItsText() {
        val signer = SoftwareSigner()
        val issuer = ReceiptIssuer(signer, fixedRandom) { 1_795_900_000_000L } // 2026-11-28
        val text = "see you at 6"
        val result = issuer.issue(typedLedger(text), text, "com.whatsapp") as ReceiptIssuer.Result.Issued

        val token = result.token
        assertTrue(token.startsWith(ReceiptFormat.TOKEN_PREFIX) && token.endsWith(ReceiptFormat.TOKEN_SUFFIX))
        val (payloadB64, sigB64) = token.removePrefix(ReceiptFormat.TOKEN_PREFIX).removeSuffix(ReceiptFormat.TOKEN_SUFFIX).split('.')
        val payload = Base64.getUrlDecoder().decode(payloadB64)
        assertEquals(result.payload, String(payload, Charsets.UTF_8))
        assertTrue(Signature.getInstance("SHA256withECDSA").run {
            initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(signer.publicKey("com.whatsapp"))))
            update(payload)
            verify(ReceiptFormat.rawToDer(Base64.getUrlDecoder().decode(sigB64)))
        })
        val nonce = ByteArray(12) { 7 } // fixedRandom
        assertTrue(result.payload.contains("\"th\":\"${ReceiptFormat.textHash(nonce, text)}\""))
        assertTrue(result.payload.contains("\"ty\":100"))
        assertTrue(result.payload.contains("\"t\":\"2026-11-28\""))
        assertTrue(result.payload.contains("\"kid\":\"${ReceiptFormat.keyId(signer.publicKey("com.whatsapp"))}\""))
        // The receipt appended to its own message still matches; an edit does not.
        assertEquals(ReceiptFormat.textHash(nonce, text), ReceiptFormat.textHash(nonce, "$text $token"))
        assertFalse(ReceiptFormat.textHash(nonce, text) == ReceiptFormat.textHash(nonce, "see you at 7"))
        // No text in the payload.
        assertFalse(result.payload.contains("see you"))
    }

    @Test
    fun theSameTextInTwoReceiptsDoesNotLinkThem() {
        val issuer = ReceiptIssuer(SoftwareSigner()) // real randomness
        val a = issuer.issue(typedLedger("ok"), "ok", "com.a") as ReceiptIssuer.Result.Issued
        val b = issuer.issue(typedLedger("ok"), "ok", "com.b") as ReceiptIssuer.Result.Issued
        fun th(p: String) = p.substringAfter("\"th\":\"").substringBefore('"')
        assertFalse(th(a.payload) == th(b.payload))
    }

    @Test
    fun aKeyResetMidSigningIsRefusedNotMislabelled() {
        val inner = SoftwareSigner()
        var calls = 0
        val signer = object : ReceiptSigner {
            override fun publicKey(app: String) = inner.publicKey(app)
            override fun sign(app: String, data: ByteArray): ByteArray {
                if (calls++ == 0) inner.rotateAll() // "new identity" lands between publicKey() and sign()
                return inner.sign(app, data)
            }
            override fun attestationChain(app: String) = inner.attestationChain(app)
            override fun rotateAll() = inner.rotateAll()
        }
        val r = ReceiptIssuer(signer, fixedRandom).issue(typedLedger("hi"), "hi", "com.app")
        assertTrue(r is ReceiptIssuer.Result.Refused)
    }

    @Test
    fun textTheKeyboardDidNotWriteCountsAsUnwitnessed() {
        val signer = SoftwareSigner()
        val ledger = typedLedger("hello")
        val r = ReceiptIssuer(signer, fixedRandom).issue(ledger, "hello world", "com.app") as ReceiptIssuer.Result.Issued
        assertEquals(45, r.shares["ty"]) // 5 of 11
        assertEquals(55, r.shares["uw"])
        assertEquals("45% human-input · 55% unwitnessed", ReceiptIssuer.summary(r.shares))
    }

    @Test
    fun appsGetSeparateKeysAndRotationReplacesThem() {
        val signer = SoftwareSigner()
        val issuer = ReceiptIssuer(signer, fixedRandom)
        val a = ReceiptFormat.keyId(signer.publicKey("com.a"))
        val b = ReceiptFormat.keyId(signer.publicKey("com.b"))
        assertFalse(a == b)
        signer.rotateAll()
        assertFalse(a == ReceiptFormat.keyId(signer.publicKey("com.a")))
        val card = issuer.keyCard("com.a")
        assertTrue(card.startsWith("{\"chain\":[\"AQID\"],\"kid\":\""))
        assertTrue(card.contains("\"type\":\"pot-keycard\""))
    }

    @Test
    fun refusesWhatItCannotVouchFor() {
        val issuer = ReceiptIssuer(SoftwareSigner(), fixedRandom)
        assertTrue(issuer.issue(OriginLedger(), "text", "com.app") is ReceiptIssuer.Result.Refused) // not recording
        assertTrue(issuer.issue(typedLedger("x"), null, "com.app") is ReceiptIssuer.Result.Refused) // unread field
        assertTrue(issuer.issue(typedLedger("x"), "x", null) is ReceiptIssuer.Result.Refused)
        assertTrue(issuer.issue(typedLedger(""), "  \n", "com.app") is ReceiptIssuer.Result.Refused)
        val tiny = OriginLedger(maxChars = 3).apply { begin(0, 0, 0L) }
        "abcd".forEach { tiny.commit(it.toString(), Origin.TYPED, 1, 0L) }
        assertTrue(issuer.issue(tiny, "abcd", "com.app") is ReceiptIssuer.Result.Refused) // overflowed
    }
}
