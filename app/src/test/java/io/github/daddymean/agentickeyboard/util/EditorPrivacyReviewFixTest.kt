package io.github.daddymean.agentickeyboard.util

import android.text.InputType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression tests for the EditorPrivacy review fixes on #278: linear currency
 * scan, fail-closed metadata cap, and the normalization/whole-word fixes.
 * Each adversarial input must classify in under [LIMIT_MS] (Robolectric, SDK 35).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditorPrivacyReviewFixTest {

    private val plainText = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT

    private fun sensitive(vararg hints: String?, privateImeOptions: String? = null): Boolean =
        EditorPrivacy.isSensitiveEditor(plainText, 0, hints.toList(), privateImeOptions, "com.example.chat")

    private fun timed(name: String, block: () -> Unit): Long {
        block() // warm-up (class loading, NFKC tables)
        var best = Long.MAX_VALUE
        repeat(3) {
            val t0 = System.nanoTime()
            block()
            best = minOf(best, (System.nanoTime() - t0) / 1_000_000)
        }
        println("PERF " + name + " best=" + best + "ms")
        return best
    }

    @Test
    fun adversarialMetadataClassifiesUnderLimit() {
        val digits8k = "1".repeat(8000)
        val cases = linkedMapOf(
            "8000 digits" to digits8k,
            "8000 digits with charge term" to ("total due " + digits8k),
            "currency symbol then 8000 spaces" to ("$" + " ".repeat(8000)),
            "usd then 8000 spaces" to ("usd" + " ".repeat(8000)),
            "8000 x '1.'" to "1.".repeat(4000),
            "8000 x '$ '" to "$ ".repeat(4000),
            "8000 single letters spaced" to "a ".repeat(4000),
            "8000 zero-width chars" to "\u200b".repeat(8000),
            "8000 NBSP" to "\u00a0".repeat(8000),
            "512 digits (at cap)" to "1".repeat(512),
            "513 chars ordinary" to "a".repeat(513),
        )
        val slow = ArrayList<String>()
        for ((name, input) in cases) {
            val ms = timed(name) { sensitive(input) }
            if (ms >= LIMIT_MS) slow += name + "=" + ms + "ms"
        }
        // privateImeOptions path and the separate privateImeOptions argument.
        val ms = timed("8000 digits privateImeOptions") { sensitive(null, privateImeOptions = digits8k) }
        if (ms >= LIMIT_MS) slow += "privateImeOptions=" + ms + "ms"
        assertTrue("too slow: " + slow, slow.isEmpty())
    }

    @Test
    fun oversizedMetadataFailsClosed() {
        assertTrue(sensitive("a".repeat(513)))
        assertTrue(sensitive(null, "b".repeat(513)))
        assertTrue(sensitive(null, privateImeOptions = "c".repeat(513)))
        assertFalse(sensitive("a".repeat(512)))
        assertFalse(sensitive("Type a message"))
    }

    @Test
    fun currencyScanMatchesPreviousForms() {
        for (s in listOf("Total due $42.00", "Amount due €19.99", "payment £5", "charge ¥300",
            "total due USD 12", "order total eur 9", "charge 42元", "payment 15 dollars", "amount due 7 usd")) {
            assertTrue(s, sensitive(s))
        }
        assertFalse(EditorPrivacy.containsCurrencyAmount("1234"))
        assertFalse(EditorPrivacy.containsCurrencyAmount("usdabc 5"))
        assertTrue(EditorPrivacy.containsCurrencyAmount("$ 5"))
    }

    @Test
    fun wholeWordPaymentMatching() {
        assertFalse(sensitive("Replace order"))
        assertFalse(sensitive("Buy nowhere"))
        assertFalse(sensitive("Recharge phone with $10"))
        assertFalse(sensitive("Prepay nowadays"))
        assertTrue(sensitive("Place order"))
        assertTrue(sensitive("Buy now"))
        assertTrue(sensitive("Pay now"))
        assertTrue(sensitive("P a y   N o w"))
        assertTrue(sensitive("立即付款"))
        assertTrue(sensitive("Total due $42.00"))
    }

    @Test
    fun normalizationAndSeparators() {
        assertTrue(sensitive("pay_now"))
        assertTrue(sensitive("pay-now"))
        assertTrue(sensitive("place_order"))
        assertTrue(sensitive("Pay\u00a0Now"))
        assertTrue(sensitive("Pay\u2003Now"))
        assertTrue(sensitive("Pay\u3000Now"))
        assertTrue(sensitive("Total\u202fdue\u00a0$42"))
        assertTrue(sensitive("Ｐａｓｓｗｏｒｄ"))
        assertTrue(sensitive("Pass\u200eword"))
        assertTrue(sensitive("Pass\u2060word"))
        assertTrue(sensitive("Pass\u061cword"))
        assertTrue(sensitive("Pass\u180eword"))
        assertTrue(sensitive("Pass\ufe0fword"))
        assertTrue(sensitive("Pass\udb40\udd00word"))
        assertTrue(sensitive("Enter\u200bpassword"))
        assertTrue(sensitive("security\u200ccode"))
        assertTrue(EditorPrivacy.privateImeOptionsRequestNoPersonalizedLearning("com.example.noPersonalizedLearning\u200b"))
        assertFalse(EditorPrivacy.privateImeOptionsRequestNoPersonalizedLearning("nm"))
    }

    @Test
    fun cardFieldLabels() {
        for (s in listOf("cc-num", "CVV2", "CVC2", "Expiry date", "MM/YY", "MM / YY", "Billing ZIP")) {
            assertTrue(s, sensitive(s))
        }
        assertFalse(sensitive("Experience"))
        assertFalse(sensitive("Greeting-card message"))
    }

    companion object {
        const val LIMIT_MS = 50L
    }
}
