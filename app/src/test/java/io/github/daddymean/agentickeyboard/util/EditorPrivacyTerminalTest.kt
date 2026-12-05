package io.github.daddymean.agentickeyboard.util

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Terminal editors (TYPE_NULL, Termux and similar) must be handled as sensitive: shell input is never learned. */
class EditorPrivacyTerminalTest {

    private val plainText = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT

    @Test
    fun `TYPE_NULL is a terminal whatever the package`() {
        assertTrue(EditorPrivacy.isTerminalEditor(InputType.TYPE_NULL, null))
        assertTrue(EditorPrivacy.isTerminalEditor(InputType.TYPE_NULL, "com.example.app"))
        // Variation and flag bits do not turn a TYPE_NULL class into text.
        assertTrue(EditorPrivacy.isTerminalEditor(InputType.TYPE_NULL or InputType.TYPE_TEXT_FLAG_MULTI_LINE, null))
    }

    @Test
    fun `Termux is a terminal even when it reports a text input type`() {
        assertTrue(EditorPrivacy.isTerminalEditor(InputType.TYPE_CLASS_TEXT, "com.termux"))
        assertTrue(EditorPrivacy.isTerminalEditor(plainText, "com.termux"))
    }

    @Test
    fun `every listed terminal package is a terminal`() {
        assertTrue("com.termux" in EditorPrivacy.TERMINAL_PACKAGES)
        EditorPrivacy.TERMINAL_PACKAGES.forEach {
            assertTrue(it, EditorPrivacy.isTerminalEditor(plainText, it))
        }
    }

    @Test
    fun `an ordinary text field is not a terminal`() {
        assertFalse(EditorPrivacy.isTerminalEditor(plainText, "com.example.chat"))
        assertFalse(EditorPrivacy.isTerminalEditor(plainText, null))
        assertFalse(EditorPrivacy.isTerminalEditor(InputType.TYPE_CLASS_NUMBER, "com.example.bank"))
        // A look-alike package is not on the list.
        assertFalse(EditorPrivacy.isTerminalEditor(plainText, "com.termux.fake"))
        assertFalse(EditorPrivacy.isTerminalEditor(plainText, "evil.com.termux"))
    }

    @Test
    fun `a terminal is a sensitive editor so nothing typed there is learned`() {
        assertTrue(EditorPrivacy.isSensitiveEditor(InputType.TYPE_NULL, 0, emptyList(), packageName = "com.example.app"))
        assertTrue(EditorPrivacy.isSensitiveEditor(plainText, 0, emptyList(), packageName = "com.termux"))
        assertTrue(EditorPrivacy.isSensitiveEditor(plainText, 0, emptyList(), packageName = "org.connectbot"))
    }

    @Test
    fun `ordinary editors stay non-sensitive and existing sensitive cases still hold`() {
        assertFalse(EditorPrivacy.isSensitiveEditor(plainText, 0, emptyList(), packageName = "com.example.chat"))
        assertFalse(EditorPrivacy.isSensitiveEditor(plainText, 0, emptyList()))
        assertTrue(
            EditorPrivacy.isSensitiveEditor(
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, 0, emptyList(), packageName = "com.example.chat"
            )
        )
        assertTrue(
            EditorPrivacy.isSensitiveEditor(plainText, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, emptyList(), packageName = "com.example.chat")
        )
    }

    @Test
    fun `the two-argument overload is unchanged`() {
        // It never sees a package, and callers pass inputType 0 for "unknown".
        assertFalse(EditorPrivacy.isSensitiveEditor(InputType.TYPE_NULL, 0))
    }
}
