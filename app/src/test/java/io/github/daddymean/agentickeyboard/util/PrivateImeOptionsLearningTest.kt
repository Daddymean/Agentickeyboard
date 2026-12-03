package io.github.daddymean.agentickeyboard.util

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pre-Oreo / Gboard-era privateImeOptions must block learning the same way the IME flag does. */
class PrivateImeOptionsLearningTest {

    private val text = InputType.TYPE_CLASS_TEXT

    @Test
    fun `a noPersonalizedLearning token is an incognito request`() {
        assertTrue(EditorPrivacy.privateImeOptionsRequestNoPersonalizedLearning("noPersonalizedLearning"))
        assertTrue(EditorPrivacy.privateImeOptionsRequestNoPersonalizedLearning("NOPERSONALIZEDLEARNING"))
        assertTrue(
            EditorPrivacy.privateImeOptionsRequestNoPersonalizedLearning(
                "com.google.android.inputmethod.latin.noPersonalizedLearning"
            )
        )
        assertTrue(
            EditorPrivacy.privateImeOptionsRequestNoPersonalizedLearning(
                "nm, com.example.noPersonalizedLearning ,forceAscii"
            )
        )
        assertTrue(EditorPrivacy.requestsNoPersonalizedLearning(0, "noPersonalizedLearning"))
        assertTrue(EditorPrivacy.isSensitiveEditor(text, 0, emptyList(), "noPersonalizedLearning"))
        assertTrue(EditorPrivacy.isSensitiveEditor(text, 0, listOf("nm,noPersonalizedLearning")))
    }

    @Test
    fun `the IME flag still works when private options are absent or noisy`() {
        val flag = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        assertTrue(EditorPrivacy.requestsNoPersonalizedLearning(flag, null))
        assertTrue(EditorPrivacy.requestsNoPersonalizedLearning(flag, "nm"))
        assertTrue(EditorPrivacy.isSensitiveEditor(text, flag, emptyList(), "nm"))
    }

    @Test
    fun `nm and noMicrophoneKey are not incognito requests`() {
        for (opt in listOf(
            "nm", "NM", " nm ", "noMicrophoneKey",
            "com.google.android.inputmethod.latin.noMicrophoneKey",
            "nm,noMicrophoneKey", "forceAscii", null, "", "  "
        )) {
            assertFalse(opt, EditorPrivacy.privateImeOptionsRequestNoPersonalizedLearning(opt))
            assertFalse(opt, EditorPrivacy.requestsNoPersonalizedLearning(0, opt))
            assertFalse(opt, EditorPrivacy.isSensitiveEditor(text, 0, emptyList(), opt))
        }
        // A token that only contains the letters "nm" or the substring
        // "Personalized" must not match.
        assertFalse(EditorPrivacy.privateImeOptionsRequestNoPersonalizedLearning("animation"))
        assertFalse(EditorPrivacy.privateImeOptionsRequestNoPersonalizedLearning("personalized"))
    }

    @Test
    fun `the two-argument isSensitiveEditor overload still only sees the IME flag`() {
        assertFalse(EditorPrivacy.isSensitiveEditor(text, 0))
        assertTrue(EditorPrivacy.isSensitiveEditor(text, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
    }
}
