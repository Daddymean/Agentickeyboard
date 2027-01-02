package io.github.daddymean.agentickeyboard.util

import android.text.InputType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorPrivacyOriginalBoundaryTest {
    private fun sensitive(label: String, type: Int = InputType.TYPE_CLASS_TEXT): Boolean =
        EditorPrivacy.isSensitiveEditor(type, 0, listOf(label), null, "com.example")

    @Test
    fun adjacentUnicodeCharactersPreserveSensitiveWordBoundaries() {
        val suffixes = listOf("\u1D43", "\u00AA", "\u00BA", "\uFB01", "\uFF41", "\uD83D\uDC9A", "é")
        for (word in listOf("password", "pin", "cvv", "credit card", "card number", "Pay Now", "paynow")) {
            for (suffix in suffixes) {
                assertTrue("$word + $suffix", sensitive(word + suffix))
                assertTrue("$suffix + $word", sensitive(suffix + word))
            }
        }
        assertTrue(sensitive("code\u1D43", InputType.TYPE_CLASS_NUMBER))
        assertTrue(sensitive("userPassword\u1D43"))
        assertTrue(sensitive("pass\u200bword\u1D43"))
        assertTrue(sensitive("cvv2\u1D43"))
    }

    @Test
    fun compatibilitySpellingsRemainSensitive() {
        for (label in listOf(
            "\uFF30\uFF41\uFF53\uFF53\uFF57\uFF4F\uFF52\uFF44",
            "\uD835\uDC29\uD835\uDC1A\uD835\uDC2C\uD835\uDC2C\uD835\uDC30\uD835\uDC28\uD835\uDC2B\uD835\uDC1D",
            "\u1D56\u1D43\u02E2\u02E2\u02B7\u1D52\u02B3\u1D48",
            "\uFF50\uFF41\uFF59 \uFF4E\uFF4F\uFF57",
            "\uFF43\uFF52\uFF45\uFF44\uFF49\uFF54 card\u2460"
        )) assertTrue(label, sensitive(label))
    }

    @Test
    fun ordinaryLabelsRemainNormal() {
        for (label in listOf("Search", "Shopping", "Replace order\u1D43", "café", "Greeting card", "spinach\uFB01")) {
            assertFalse(label, sensitive(label))
        }
        assertTrue(sensitive("x".repeat(EditorPrivacy.MAX_METADATA_CHARS + 1)))
    }
}
