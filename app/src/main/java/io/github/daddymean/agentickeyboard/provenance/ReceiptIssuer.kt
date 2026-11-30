package io.github.daddymean.agentickeyboard.provenance

import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Signs receipts with one key per destination app (spec §7). */
interface ReceiptSigner {
    /** X.509 SubjectPublicKeyInfo of [app]'s key, creating the key on first use. */
    fun publicKey(app: String): ByteArray

    /** DER ECDSA (SHA-256, P-256) signature over [data] with [app]'s key. */
    fun sign(app: String, data: ByteArray): ByteArray

    /** [app]'s attestation certificate chain, leaf first (DER). Empty when the device gives none. */
    fun attestationChain(app: String): List<ByteArray>

    /** "New identity": deletes every receipt key, so later receipts are not linked to earlier ones. */
    fun rotateAll()
}

/**
 * Builds and signs a receipt for the field text (spec §6). Pure apart from [signer], so the
 * exact payload is testable with a software key.
 */
class ReceiptIssuer(
    private val signer: ReceiptSigner,
    private val random: SecureRandom = SecureRandom(),
    private val clock: () -> Long = System::currentTimeMillis
) {

    sealed interface Result {
        data class Issued(val token: String, val shares: Map<String, Int>, val payload: String) : Result
        data class Refused(val reason: String) : Result
    }

    /** What [prepare] read on the main thread; [sign] may run anywhere (Keystore can be slow). */
    sealed interface Prepared {
        data class Ready(
            val app: String,
            val shares: Map<String, Int>,
            val stats: Map<String, String>,
            val textHash: String,
            val atMillis: Long
        ) : Prepared
        data class Refused(val reason: String) : Prepared
    }

    /**
     * Main thread, with the ledger: [fieldText] is a fresh, complete read of the field and
     * [ledger] is reconciled against it, so text the keyboard did not write is unwitnessed.
     */
    fun prepare(ledger: OriginLedger, fieldText: CharSequence?, app: String?): Prepared {
        if (ledger.overflowed) return Prepared.Refused(TOO_LONG)
        if (!ledger.active) return Prepared.Refused("Proof of Thought isn't recording in this field.")
        if (fieldText == null) return Prepared.Refused("Couldn't read the whole field.")
        if (app.isNullOrBlank()) return Prepared.Refused("Unknown app; no receipt.")
        if (ReceiptFormat.normalize(fieldText).isEmpty()) return Prepared.Refused("Nothing to sign yet.")
        ledger.reconcile(fieldText)
        if (!ledger.active) return Prepared.Refused(TOO_LONG)
        val now = clock()
        return Prepared.Ready(
            app = app,
            shares = ReceiptFormat.shares(ledger.counts()),
            stats = ReceiptFormat.stats(ledger.stats.snapshot(ledger.length, now)),
            textHash = ReceiptFormat.textHash(fieldText),
            atMillis = now
        )
    }

    /** Any thread: builds the canonical payload and signs it with the app's key. */
    fun sign(prepared: Prepared): Result {
        val ready = when (prepared) {
            is Prepared.Refused -> return Result.Refused(prepared.reason)
            is Prepared.Ready -> prepared
        }
        val nonce = ByteArray(12).also(random::nextBytes)
        val publicKey = signer.publicKey(ready.app)
        val payload = buildMap<String, Any> {
            putAll(ready.shares)
            put("kid", ReceiptFormat.keyId(publicKey))
            put("n", ReceiptFormat.b64url(nonce))
            put("st", ready.stats)
            put("stats_v", CompositionStats.STATS_VERSION)
            put("t", DAY.format(Instant.ofEpochMilli(ready.atMillis)))
            put("th", ready.textHash)
            put("v", ReceiptFormat.VERSION)
        }
        val json = ReceiptFormat.canonicalJson(payload)
        val bytes = json.toByteArray(Charsets.UTF_8)
        val raw = ReceiptFormat.derToRaw(signer.sign(ready.app, bytes))
        return Result.Issued(ReceiptFormat.token(bytes, raw), ready.shares, json)
    }

    /** [prepare] then [sign], on one thread (tests, and callers that don't mind). */
    fun issue(ledger: OriginLedger, fieldText: CharSequence?, app: String?): Result = sign(prepare(ledger, fieldText, app))

    /** The key card for [app]'s current key. */
    fun keyCard(app: String): String =
        ReceiptFormat.keyCard(signer.publicKey(app), signer.attestationChain(app))

    companion object {
        private val TOO_LONG = "Too long for a receipt (over ${OriginLedger.MAX_CHARS} characters)."

        /** Date only by default: exact times would show when someone was typing (spec §6.1). */
        private val DAY: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneOffset.UTC)

        /** One short line for the keyboard: the human headline (typed + swiped) first (DECISIONS 2026-11-30). */
        fun summary(shares: Map<String, Int>): String {
            val human = (shares["ty"] ?: 0) + (shares["sw"] ?: 0)
            val parts = mutableListOf("$human% human-input")
            listOf("as" to "assisted", "ai" to "AI", "pa" to "pasted", "in" to "inserted", "uw" to "unwitnessed")
                .forEach { (k, label) -> shares[k]?.takeIf { it > 0 }?.let { parts += "$it% $label" } }
            return parts.joinToString(" · ")
        }
    }
}
