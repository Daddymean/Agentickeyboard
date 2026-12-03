package io.github.daddymean.agentickeyboard.util

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FLAG_SECURE is applied to the IME window exactly when the editor is sensitive,
 * so the keys stay out of screenshots, recordings and Recents. The decision is
 * pure so it can be tested without a window.
 */
class ImeWindowSecurityTest {

    private val text = InputType.TYPE_CLASS_TEXT

    @Test
    fun `ordinary text editor does not secure the IME window`() {
        assertFalse(EditorPrivacy.shouldSecureImeWindow(text, 0))
        assertFalse(EditorPrivacy.shouldSecureImeWindow(text, EditorInfo.IME_ACTION_SEND, listOf("Type a message")))
        assertFalse(EditorPrivacy.shouldSecureImeWindow(text, 0, privateImeOptions = null))
        assertFalse(EditorPrivacy.shouldSecureImeWindow(text, 0, privateImeOptions = ""))
    }

    @Test
    fun `password and one-time-code editors secure the IME window`() {
        assertTrue(
            EditorPrivacy.shouldSecureImeWindow(
                text or InputType.TYPE_TEXT_VARIATION_PASSWORD, 0
            )
        )
        assertTrue(
            EditorPrivacy.shouldSecureImeWindow(
                text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, 0
            )
        )
        assertTrue(
            EditorPrivacy.shouldSecureImeWindow(
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, 0
            )
        )
        assertTrue(
            EditorPrivacy.shouldSecureImeWindow(
                InputType.TYPE_CLASS_NUMBER, 0, listOf("Enter the code we texted you")
            )
        )
        assertTrue(EditorPrivacy.shouldSecureImeWindow(text, 0, listOf("Card number")))
    }

    @Test
    fun `the incognito IME flag secures the IME window`() {
        assertTrue(
            EditorPrivacy.shouldSecureImeWindow(
                text, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            )
        )
    }

    @Test
    fun `the privateImeOptions noPersonalizedLearning token secures the IME window`() {
        assertTrue(EditorPrivacy.shouldSecureImeWindow(text, 0, privateImeOptions = "noPersonalizedLearning"))
        assertTrue(
            EditorPrivacy.shouldSecureImeWindow(
                text, 0, privateImeOptions = "com.google.android.inputmethod.latin.noPersonalizedLearning"
            )
        )
        assertTrue(
            EditorPrivacy.shouldSecureImeWindow(
                text, 0, privateImeOptions = "nm,com.example.noPersonalizedLearning"
            )
        )
        assertTrue(
            EditorPrivacy.shouldSecureImeWindow(
                text, 0, hints = listOf("Search", "nm,noPersonalizedLearning")
            )
        )
    }

    @Test
    fun `the no-microphone token nm does not secure the IME window`() {
        assertFalse(EditorPrivacy.shouldSecureImeWindow(text, 0, privateImeOptions = "nm"))
        assertFalse(EditorPrivacy.shouldSecureImeWindow(text, 0, privateImeOptions = "NM"))
        assertFalse(
            EditorPrivacy.shouldSecureImeWindow(
                text, 0, privateImeOptions = "nm,com.google.android.inputmethod.latin.noMicrophoneKey"
            )
        )
        assertFalse(EditorPrivacy.shouldSecureImeWindow(text, 0, privateImeOptions = "noMicrophoneKey"))
    }
}
