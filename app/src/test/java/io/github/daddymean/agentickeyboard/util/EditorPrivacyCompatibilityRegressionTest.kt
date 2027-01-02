package io.github.daddymean.agentickeyboard.util

import android.text.InputType
import io.github.daddymean.agentickeyboard.twin.TwinPrivacyFilter
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Compatibility characters that NFKC joins onto a word (modifier letters,
 * feminine/masculine ordinals, ligatures), phrases across metadata fields,
 * the legacy incognito suffix with dotted/dotless I, and the identifier nits
 * HTTPCVVCode and card2Number.
 */
class EditorPrivacyCompatibilityRegressionTest {
    private val text = InputType.TYPE_CLASS_TEXT
    private val number = InputType.TYPE_CLASS_NUMBER

    private fun sensitive(hints: List<String?>, options: String? = null, type: Int = text): Boolean =
        EditorPrivacy.isSensitiveEditor(type, 0, hints, options, "com.example")

    private fun twin(hints: List<String?>, options: String? = null, type: Int = text): Boolean =
        TwinPrivacyFilter.blocksCapture(
            TwinPrivacyFilter.Field(type, 0, hints, "com.example", privateImeOptions = options)
        )

    private fun assertBothBlock(hints: List<String?>, type: Int = text) {
        assertTrue(hints.toString(), sensitive(hints, type = type))
        assertTrue(hints.toString(), twin(hints, type = type))
    }

    private fun assertBothAllow(hints: List<String?>, type: Int = text) {
        assertFalse(hints.toString(), sensitive(hints, type = type))
        assertFalse(hints.toString(), twin(hints, type = type))
    }

    @Test
    fun compatibilitySuffixesAndPrefixesKeepSensitiveWords() {
        val marks = listOf("\u1D43", "\u1D47", "\u00AA", "\u00BA", "\uFB01", "\uFB02")
        for (word in listOf("password", "pin", "cvv", "passcode", "credit card", "card number", "security code")) {
            for (m in marks) {
                assertBothBlock(listOf(word + m))
                assertBothBlock(listOf(m + word))
            }
        }
        for (label in listOf("password\u1D43", "password\uFB01", "pin\u1D43", "cvv\u1D47", "password\u00AA", "password\u00BA")) {
            assertBothBlock(listOf(label))
        }
        assertBothBlock(listOf("code\u1D43"), number)
        assertBothBlock(listOf("password\u0130"))
        assertBothBlock(listOf("password\u0131"))
    }

    @Test
    fun phrasesSplitAcrossMetadataFieldsAreFound() {
        for (hints in listOf(
            listOf("credit\u1D43", "\u1D43card"),
            listOf("social\u1D43", "\u1D43security"),
            listOf("credit\u1D43", null, "", "\u1D43card"),
            listOf("card", "number"),
            listOf("card", "2", "number"),
            listOf("credit\u00AA", "card\uFB01")
        )) assertBothBlock(hints)
    }

    @Test
    fun alternativeReadingsDoNotInventPhrases() {
        for (hints in listOf(
            listOf("card\u1D43 unrelated credit"),
            listOf("security\u1D43 unrelated social"),
            listOf("shipping\u1D43", "\u1D43address"),
            listOf("number\u1D43", "\u1D43card")
        )) assertBothAllow(hints)
    }

    @Test
    fun legacyIncognitoSuffixWithDottedOrDotlessI() {
        for (options in listOf(
            "com.example.noPersonalizedLearn\u0130ng",
            "nm, com.example.noPersonalizedLearn\u0130ng ",
            "com.example.noPersonalizedLearn\u0131ng",
            "com.example.noPersonalizedLearning"
        )) {
            assertTrue(options, EditorPrivacy.privateImeOptionsRequestNoPersonalizedLearning(options))
            assertTrue(options, sensitive(emptyList(), options))
            assertTrue(options, twin(emptyList(), options))
        }
        for (options in listOf("nm", "noMicrophoneKey", "noPersonalizedLearningExtra")) {
            assertFalse(options, EditorPrivacy.privateImeOptionsRequestNoPersonalizedLearning(options))
            assertFalse(options, sensitive(emptyList(), options))
        }
    }

    @Test
    fun acronymAndDigitInterruptedIdentifiersBlock() {
        for (label in listOf(
            "HTTPCVVCode", "HTTPCVCCode", "APIPASSWORDField", "card2Number", "Card2Number",
            "card_2_number", "card2number", "credit2card"
        )) assertBothBlock(listOf(label))
    }

    @Test
    fun ordinaryLabelsStayNormal() {
        for (label in listOf(
            "name", "Name", "Full name", "Display name", "nickname", "email", "Email address",
            "search", "Search", "Search messages", "message", "Message", "username", "Username",
            "user name", "CHOPIN", "Chopin", "SPIN", "SPINCLASS", "PINBOARD", "SHOPPING", "CSSN",
            "CROSSNUMBER", "IBANEZ", "BUSINESS", "Business", "Greeting card", "Discard", "COVID19",
            "MP3 player", "caf\u00E9", "spinach\uFB01", "Replace order\u1D43", "Quantity"
        )) assertBothAllow(listOf(label))
        assertBothAllow(listOf("Quantity"), number)
        assertBothAllow(listOf("username", "email"))
        assertTrue(sensitive(listOf("x".repeat(EditorPrivacy.MAX_METADATA_CHARS + 1))))
        assertFalse(sensitive(listOf("x".repeat(EditorPrivacy.MAX_METADATA_CHARS))))
    }
}
