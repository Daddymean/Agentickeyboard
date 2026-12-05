package io.github.daddymean.agentickeyboard.provenance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * The golden vectors in tools/proof-of-thought/testdata were signed by this module's
 * ReceiptIssuer and are checked by the Python and browser verifiers. This test keeps the
 * Kotlin side honest in the other direction: every vector's hash and signature must still
 * check out under today's ReceiptFormat, so a format change can't slip past the verifiers.
 */
class ReceiptVectorTest {

    private val dir = listOf(File("../tools/proof-of-thought/testdata"), File("tools/proof-of-thought/testdata")).first { it.isDirectory }

    /** Minimal JSON string-literal decoder: enough for the vector file's escapes. */
    private fun unescape(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '\\') { out.append(c); i++; continue }
            when (val e = s[i + 1]) {
                'n' -> out.append('\n'); 'r' -> out.append('\r'); 't' -> out.append('\t')
                'b' -> out.append('\b'); 'f' -> out.append('\u000c'); '/' -> out.append('/')
                '"' -> out.append('"'); '\\' -> out.append('\\')
                'u' -> { out.append(s.substring(i + 2, i + 6).toInt(16).toChar()); i += 4 }
                else -> error("bad escape $e")
            }
            i += 2
        }
        return out.toString()
    }

    private val string = """"((?:[^"\\]|\\.)*)""""

    private data class Vector(val id: String, val card: String, val text: String, val token: String, val expect: String)

    private fun vectors(): List<Vector> {
        val json = File(dir, "vectors.json").readText()
        return Regex("""\{\s*"card":\s*$string,\s*"expect":\s*$string,\s*"id":\s*$string,\s*"payload":\s*$string,\s*"text":\s*$string,\s*"token":\s*$string\s*}""")
            .findAll(json)
            .map { m -> val g = m.groupValues; Vector(unescape(g[3]), unescape(g[1]), unescape(g[5]), unescape(g[6]), unescape(g[2])) }
            .toList()
    }

    private fun publicKey(card: String): ByteArray {
        val block = File(dir, "keycards.json").readText().substringAfter("\"$card\": {").substringBefore("}")
        return Base64.getDecoder().decode(Regex(""""pub":\s*"([^"]+)"""").find(block)!!.groupValues[1])
    }

    @Test
    fun everyVectorStillHashesAndVerifiesUnderTodaysFormat() {
        val all = vectors()
        assertEquals(10, all.size)
        for (v in all) {
            val (payloadB64, sigB64) = v.token.removePrefix(ReceiptFormat.TOKEN_PREFIX).removeSuffix(ReceiptFormat.TOKEN_SUFFIX).split('.')
            val payload = Base64.getUrlDecoder().decode(payloadB64)
            val json = String(payload, Charsets.UTF_8)
            val nonce = Base64.getUrlDecoder().decode(Regex(""""n":"([^"]+)"""").find(json)!!.groupValues[1])
            val th = Regex(""""th":"([^"]+)"""").find(json)!!.groupValues[1]
            assertEquals(v.id, v.id != "tampered_text", ReceiptFormat.textHash(nonce, v.text) == th)
            val pub = publicKey(v.card)
            assertTrue(v.id, json.contains("\"kid\":\"${ReceiptFormat.keyId(pub)}\""))
            assertTrue(v.id, Signature.getInstance("SHA256withECDSA").run {
                initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(pub)))
                update(payload)
                verify(ReceiptFormat.rawToDer(Base64.getUrlDecoder().decode(sigB64)))
            })
        }
    }
}
