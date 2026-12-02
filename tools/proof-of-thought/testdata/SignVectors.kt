// Developer-only: signs the Proof of Thought golden vectors with the app's own Kotlin code.
// Not part of the Gradle build. From the repo root, after `make_testdata.py chains KEYS_DIR`:
//
//   P=app/src/main/java/io/github/daddymean/agentickeyboard/provenance
//   kotlinc $P/OriginLedger.kt $P/CompositionStats.kt $P/ReceiptFormat.kt $P/ReceiptIssuer.kt \
//     tools/proof-of-thought/testdata/SignVectors.kt -include-runtime -d sign.jar
//   java -jar sign.jar KEYS_DIR        # writes KEYS_DIR/signed.json
//
// then `make_testdata.py assemble KEYS_DIR`.

import io.github.daddymean.agentickeyboard.provenance.Origin
import io.github.daddymean.agentickeyboard.provenance.OriginLedger
import io.github.daddymean.agentickeyboard.provenance.ReceiptFormat
import io.github.daddymean.agentickeyboard.provenance.ReceiptIssuer
import io.github.daddymean.agentickeyboard.provenance.ReceiptSigner
import java.io.File
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

private class FixedKeySigner(private val key: PrivateKey, private val publicKey: ByteArray) : ReceiptSigner {
    override fun publicKey(app: String) = publicKey
    override fun sign(app: String, data: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run { initSign(key); update(data); sign() }
    override fun attestationChain(app: String) = emptyList<ByteArray>()
    override fun rotateAll() = Unit
}

private fun publicKeyOf(card: String, keysJson: String): Pair<PrivateKey, ByteArray> {
    val b64 = Regex("\"$card\":\\s*\"([^\"]+)\"").find(keysJson)!!.groupValues[1]
    val priv = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(b64))) as ECPrivateKey
    val cardsJson = File("tools/proof-of-thought/testdata/keycards.json").readText()
    val block = cardsJson.substringAfter("\"$card\": {").substringBefore("}")
    val pub = Base64.getDecoder().decode(Regex("\"pub\":\\s*\"([^\"]+)\"").find(block)!!.groupValues[1])
    return priv to pub
}

private fun ledgerOf(parts: List<Pair<Origin, String>>): Pair<OriginLedger, String> {
    val ledger = OriginLedger().apply { begin(0, 0, 0L) }
    var t = 0L
    for ((origin, text) in parts) {
        if (origin == Origin.TYPED) text.forEach { c -> t += 180; ledger.commit(c.toString(), Origin.TYPED, 1, t) }
        else ledger.commit(text, origin, 1, t)
    }
    return ledger to parts.joinToString("") { it.second }
}

fun main(args: Array<String>) {
    val keysJson = File(args[0], "leaf-keys.json").readText()
    data class V(val id: String, val card: String, val parts: List<Pair<Origin, String>>, val received: (String, String) -> String, val expect: String)
    val appended: (String, String) -> String = { field, token -> "$field $token" }
    val vectors = listOf(
        V("typed_valid", "valid", listOf(Origin.TYPED to "see you at 6"), appended, "valid"),
        V("mixed_strongbox", "strongbox", listOf(Origin.TYPED to "Sounds good. ", Origin.AI to "I'll bring the slides."),
            { field, token -> "$field  \r\n\r\n$token\r\n" }, "valid"),
        V("nfc_equivalent", "valid", listOf(Origin.TYPED to "café at 9"), { _, token -> "café at 9 $token" }, "valid"),
        V("tampered_text", "valid", listOf(Origin.TYPED to "meet at 6"), { _, token -> "meet at 7 $token" }, "invalid"),
        V("debug_build", "debug_build", listOf(Origin.TYPED to "hello"), appended, "invalid"),
        V("software_key", "software_key", listOf(Origin.TYPED to "hello"), appended, "invalid"),
        V("other_app", "other_app", listOf(Origin.TYPED to "hello"), appended, "invalid"),
        V("unverified_boot", "unverified_boot", listOf(Origin.TYPED to "hello"), appended, "valid-with-warnings"),
        V("broken_chain", "broken_chain", listOf(Origin.TYPED to "hello"), appended, "invalid"),
        V("unknown_root", "unknown_root", listOf(Origin.TYPED to "hello"), appended, "invalid"),
    )
    val out = vectors.map { v ->
        val (priv, pub) = publicKeyOf(v.card, keysJson)
        val (ledger, field) = ledgerOf(v.parts)
        val r = ReceiptIssuer(FixedKeySigner(priv, pub)) { 1_796_169_600_000L } // 2026-12-02
            .issue(ledger, field, "com.example.chat") as ReceiptIssuer.Result.Issued
        mapOf("id" to v.id, "card" to v.card, "text" to v.received(field, r.token), "token" to r.token, "expect" to v.expect,
            "payload" to r.payload)
    }
    File(args[0], "signed.json").writeText(ReceiptFormat.canonicalJson(out))
    println("signed ${out.size} vectors")
}
