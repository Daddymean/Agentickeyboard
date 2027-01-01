package io.github.daddymean.agentickeyboard.util

import android.text.InputType
import java.io.File
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Runs EditorPrivacy against the shared privacy golden vectors
 * (src/test/resources/privacy-golden/privacy_golden_vectors.json), which Alterego's
 * SensitiveActionGuard test suite carries byte-for-byte identically.
 *
 * Tests only: no production behavior changes. A vector whose "knownFailing" entry
 * names EditorPrivacy records a current disagreement with the suite's intended
 * outcome. Such a case asserts that the disagreement still exists, so a later fix
 * makes this test fail and the record can be removed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PrivacyGoldenVectorsTest {

    private data class Known(val observedSensitive: Boolean, val issue: String)

    private data class Vector(
        val id: String,
        val category: String,
        val kind: String,
        val label: String?,
        val context: String?,
        val inputType: String?,
        val packageName: String?,
        val privateImeOptions: String?,
        val contextDeliveredToIme: Boolean,
        val expectedSensitive: Boolean,
        val known: Known?,
    )

    private fun vectorFile(): File {
        val candidates = listOf(
            File("src/test/resources/privacy-golden/privacy_golden_vectors.json"),
            File("app/src/test/resources/privacy-golden/privacy_golden_vectors.json"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("privacy_golden_vectors.json not found from " + File(".").absolutePath)
    }

    private fun load(): Pair<ByteArray, List<Vector>> {
        val bytes = vectorFile().readBytes()
        val root = JSONObject(String(bytes, Charsets.UTF_8))
        assertEquals("privacy-golden-vectors/v1", root.getString("schema"))
        val arr = root.getJSONArray("vectors")
        val out = ArrayList<Vector>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val kf = o.optJSONObject("knownFailing")?.optJSONObject("EditorPrivacy")
            out += Vector(
                id = o.getString("id"),
                category = o.getString("category"),
                kind = o.getString("kind"),
                label = if (o.has("label")) o.getString("label") else null,
                context = if (o.has("context")) o.getString("context") else null,
                inputType = if (o.has("inputType")) o.getString("inputType") else null,
                packageName = if (o.has("packageName")) o.getString("packageName") else null,
                privateImeOptions = if (o.has("privateImeOptions")) o.getString("privateImeOptions") else null,
                contextDeliveredToIme = if (o.has("contextDeliveredToIme")) o.getBoolean("contextDeliveredToIme") else true,
                expectedSensitive = o.getJSONObject("expected").getBoolean("sensitive"),
                known = kf?.let { Known(it.getBoolean("observedSensitive"), it.getString("issue")) },
            )
        }
        return bytes to out
    }

    private fun inputTypeOf(name: String?): Int = when (name) {
        null, "text" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        "text_password" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        "text_visible_password" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        "text_web_password" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        "number_password" -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        "null" -> InputType.TYPE_NULL
        else -> error("unknown inputType " + name)
    }

    /** Observed EditorPrivacy decision for one vector. */
    private fun observe(v: Vector): Boolean {
        // Only metadata the IME actually receives is evaluated. A charge-form
        // "context" shown elsewhere on screen is not delivered to the keyboard.
        val hints: List<String?> =
            if (v.contextDeliveredToIme) listOfNotNull(v.label, v.context) else listOfNotNull(v.label)
        return EditorPrivacy.isSensitiveEditor(
            inputType = inputTypeOf(v.inputType),
            imeOptions = 0,
            hints = hints,
            privateImeOptions = v.privateImeOptions,
            packageName = v.packageName ?: "com.example.chat",
        )
    }

    @Test
    fun vectorFileMatchesPinnedChecksum() {
        val (bytes, vectors) = load()
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("shared vector file changed; copy it to Alterego and update both pins", PINNED_SHA256, sha)
        assertTrue(vectors.isNotEmpty())
        val categories = vectors.map { it.category }.toSet()
        assertEquals(
            setOf("zero_width_bidi", "charge_payment_form", "password_field", "terminal_package"),
            categories,
        )
    }

    @Test
    fun editorPrivacyAgainstGoldenVectors() {
        val (_, vectors) = load()
        val unexpected = ArrayList<String>()
        var knownStillFailing = 0
        for (v in vectors) {
            val observed = observe(v)
            val known = v.known
            if (known == null) {
                if (observed != v.expectedSensitive) {
                    unexpected += v.id + " [" + v.category + "/" + v.kind + "] expected sensitive=" +
                        v.expectedSensitive + " observed=" + observed
                }
            } else {
                if (observed == v.expectedSensitive) {
                    unexpected += v.id + " is recorded as known-failing but now matches expected; remove its knownFailing entry"
                } else if (observed != known.observedSensitive) {
                    unexpected += v.id + " known-failing observation changed: recorded=" +
                        known.observedSensitive + " observed=" + observed
                } else {
                    knownStillFailing++
                    println("KNOWN-FAILING " + v.id + ": " + known.issue)
                }
            }
        }
        println("vectors=" + vectors.size + " knownFailing=" + knownStillFailing)
        assertTrue(unexpected.joinToString("\n"), unexpected.isEmpty())
    }

    companion object {
        const val PINNED_SHA256 = "1ccaaada54b9d08494b54390182d08f56b3e63dc829ead121ef9a1785fef37e4"
    }
}
