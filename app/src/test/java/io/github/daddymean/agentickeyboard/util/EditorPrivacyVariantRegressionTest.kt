package io.github.daddymean.agentickeyboard.util

import android.text.InputType
import io.github.daddymean.agentickeyboard.twin.TwinPrivacyFilter
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorPrivacyVariantRegressionTest {
    private val text = InputType.TYPE_CLASS_TEXT
    private val number = InputType.TYPE_CLASS_NUMBER

    private fun sensitive(hints: List<String?>, options: String? = null, type: Int = text): Boolean =
        EditorPrivacy.isSensitiveEditor(type, 0, hints, options, "com.example")

    private fun twin(hints: List<String?>, options: String? = null, type: Int = text): Boolean =
        TwinPrivacyFilter.blocksCapture(
            TwinPrivacyFilter.Field(type, 0, hints, "com.example", privateImeOptions = options)
        )

    @Test
    fun rawIncognitoSuffixSurvivesCompatibilityNormalization() {
        for (options in listOf(
            "com.example.noPersonalizedLearn\u0130ng",
            "nm, com.example.noPersonalizedLearn\u0130ng ",
            "com.example.noPersonalizedLearn\u0131ng",
            "com.example.noPersonalizedLearn\u200bing"
        )) {
            assertTrue(options, EditorPrivacy.privateImeOptionsRequestNoPersonalizedLearning(options))
            assertTrue(options, sensitive(emptyList(), options))
            assertTrue(options, twin(emptyList(), options))
            assertTrue(options, sensitive(listOf(options)))
            assertTrue(options, twin(listOf(options)))
        }

        for (options in listOf("nm", "noMicrophoneKey", "noPersonalizedLearningExtra", "otherOption")) {
            assertFalse(options, EditorPrivacy.privateImeOptionsRequestNoPersonalizedLearning(options))
            assertFalse(options, sensitive(emptyList(), options))
            assertFalse(options, twin(emptyList(), options))
        }
    }

    @Test
    fun originalPhrasesCanSpanMetadataFields() {
        for (hints in listOf(
            listOf("credit\u1d43", "\u1d43card"),
            listOf("social\u1d43", "\u1d43security"),
            listOf("verifi\u200bcation\u1d43", "\u1d43code"),
            listOf("credit", "card"),
            listOf("credit\u1d43", "\uff43\uff41\uff52\uff44"),
            listOf("credit\u1d43", null, "", "\u0301", "\u1d43card")
        )) {
            assertTrue(hints.toString(), EditorPrivacy.hasSensitiveHint(hints))
            assertTrue(hints.toString(), sensitive(hints))
            assertTrue(hints.toString(), twin(hints))
        }
    }

    @Test
    fun independentReadingsDoNotCreateSyntheticPhrases() {
        for (hints in listOf(
            listOf("card\u1d43 unrelated credit"),
            listOf("security\u1d43 unrelated social"),
            listOf("shipping\u1d43", "\u1d43address"),
            listOf("ordinary note", "search")
        )) {
            assertFalse(hints.toString(), EditorPrivacy.hasSensitiveHint(hints))
            assertFalse(hints.toString(), sensitive(hints))
            assertFalse(hints.toString(), twin(hints))
        }
    }

    @Test
    fun originalWordAndNumericCodeControlsStillBlockTwinCapture() {
        for (label in listOf("password\u1d43", "password\u00aa", "password\ufb01", "pass\u200bword\u1d43", "\uff50\uff41\uff53\uff53\uff57\uff4f\uff52\uff44")) {
            assertTrue(label, sensitive(listOf(label)))
            assertTrue(label, twin(listOf(label)))
        }
        assertTrue(sensitive(listOf("code\u1d43"), type = number))
        assertTrue(twin(listOf("code\u1d43"), type = number))
        assertFalse(twin(listOf("spinach\ufb01")))
        assertFalse(twin(listOf("Quantity"), type = number))
    }
}
