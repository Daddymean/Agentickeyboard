package io.github.daddymean.agentickeyboard.util

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorPrivacyIdentifierRegressionTest {
    private fun sensitive(hint: String): Boolean =
        EditorPrivacy.isSensitiveEditor(
            InputType.TYPE_CLASS_TEXT, 0, listOf(hint), null, "com.example.chat"
        )

    @Test
    fun camelCaseAndConcatenatedPaymentLabelsAreSensitive() {
        for (label in listOf(
            "payNow", "PayNow", "paynow", "PAYNOW", "confirmPayment", "btnBuyNow",
            "placeOrder", "buyNow", "sendMoney", "CompletePurchase", "paymentAmount \$5",
            "chargeNow \$42", "pay_now", "pay-now", "payNow2", "2paynow", "totaldue \$10"
        )) assertTrue(label, sensitive(label))
    }

    @Test
    fun ordinarySubstringsRemainNormal() {
        for (label in listOf(
            "Replace order", "ReplaceOrder", "replaceorder", "Buy nowhere", "buyNowhere",
            "Recharge phone with \$10", "rechargePhone \$10", "prepaynow", "Greeting-card message"
        )) assertFalse(label, sensitive(label))
    }

    @Test
    fun mixedDigitSensitiveWordsArePreserved() {
        for (label in listOf("cardNumber", "ccNumber", "CVV2", "CVC2", "CVN2", "2fa")) {
            assertTrue(label, sensitive(label))
        }
    }

    @Test
    fun boundariesAreInsertedInOnePass() {
        // The case-joined reading adds the unsplit "paynow" token.
        assertEquals(listOf("pay", "now", "paynow"), EditorPrivacy.words("payNow"))
        assertEquals(listOf("pin", "code", "pincode"), EditorPrivacy.words("PINCode"))
        assertEquals(listOf("pay", "now"), EditorPrivacy.words("pay_now"))
        assertEquals(listOf("pay", "now"), EditorPrivacy.words("pay-now"))
        assertEquals(listOf("card", "1", "number"), EditorPrivacy.words("card1Number").take(3))
    }

    @Test
    fun oversizedCharSequenceIsNotCopied() {
        val huge = object : CharSequence {
            override val length: Int = 8000
            override fun get(index: Int): Char = error("must not read oversized metadata")
            override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
                error("must not copy oversized metadata")
            override fun toString(): String = error("must not copy oversized metadata")
        }
        val bounded = EditorPrivacy.boundedMetadata(huge)
        assertSame(EditorPrivacy.OVERSIZED_METADATA, bounded)
        assertTrue(EditorPrivacy.hasOversizedMetadata(listOf(bounded)))
        assertTrue(EditorPrivacy.isSensitiveEditor(InputType.TYPE_CLASS_TEXT, 0, listOf(bounded)))
        assertTrue(EditorPrivacy.privateImeOptionsRequestNoPersonalizedLearning(bounded))
        assertNull(EditorPrivacy.boundedMetadata(null))
        val max = "a".repeat(EditorPrivacy.MAX_METADATA_CHARS)
        assertEquals(max, EditorPrivacy.boundedMetadata(StringBuilder(max)))
        assertSame(
            EditorPrivacy.OVERSIZED_METADATA,
            EditorPrivacy.boundedMetadata("a".repeat(EditorPrivacy.MAX_METADATA_CHARS + 1))
        )
    }
}
