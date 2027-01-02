package io.github.daddymean.agentickeyboard.util.mainref

import android.text.InputType
import android.view.inputmethod.EditorInfo

/**
 * Decides whether an editor must be handled as sensitive: no learning, no
 * history, no clipboard capture and no AI. Password-type fields are always
 * sensitive. So is any editor that sets [EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING],
 * the flag browsers' incognito tabs and privacy-conscious apps use to ask the
 * keyboard not to learn from or remember what is typed (KEYBOARD-004). Some
 * apps still only send the pre-Oreo Gboard-era string in
 * [EditorInfo.privateImeOptions] (a comma-separated token ending in
 * `noPersonalizedLearning`); that is treated the same way.
 *
 * Pure integer logic so it can be unit-tested without an Android runtime.
 * The private-options form and the idea of FLAG_SECURE on the IME window in
 * a sensitive field are adapted from wasi-master/wmkeyboard (MIT); see NOTICE.
 */
object MainEditorPrivacy {

    fun isSensitiveEditor(inputType: Int, imeOptions: Int): Boolean =
        isPasswordInputType(inputType) || requestsNoPersonalizedLearning(imeOptions)

    /**
     * The keyboard AI / learning path's full check: password or incognito (the
     * IME flag or the privateImeOptions token), or field metadata ([hints]:
     * autofill hints, hint text, label, field name, private IME options) that
     * names a password, PIN, one-time code, card or ID number. Shared with the
     * twin's [io.github.daddymean.agentickeyboard.twin.TwinPrivacyFilter] so both
     * use one word list. Always on; there is no setting that weakens it.
     *
     * [privateImeOptions] is accepted on its own as well as inside [hints],
     * because the service already folds the string into the hint list.
     */
    fun isSensitiveEditor(
        inputType: Int,
        imeOptions: Int,
        hints: List<String?>,
        privateImeOptions: String? = null,
        packageName: String? = null
    ): Boolean =
        isSensitiveEditor(inputType, imeOptions) ||
            hasSensitiveHint(hints) ||
            isOneTimeCode(inputType, hints) ||
            privateImeOptionsRequestNoPersonalizedLearning(privateImeOptions) ||
            hints.any { privateImeOptionsRequestNoPersonalizedLearning(it) } ||
            isTerminalEditor(inputType, packageName)

    /**
     * Whether the IME window should carry [android.view.WindowManager.LayoutParams.FLAG_SECURE]
     * for this editor, so the keys stay out of screenshots, screen recordings
     * and Recents. Same decision as [isSensitiveEditor]: always on, no setting
     * weakens it.
     */
    fun shouldSecureImeWindow(
        inputType: Int,
        imeOptions: Int,
        hints: List<String?> = emptyList(),
        privateImeOptions: String? = null,
        packageName: String? = null
    ): Boolean = isSensitiveEditor(inputType, imeOptions, hints, privateImeOptions, packageName)

    /**
     * A terminal emulator: what is typed there is shell input (commands, paths,
     * tokens pasted into a prompt), never prose. The editor reports
     * [InputType.TYPE_NULL] (Termux and the framework's fallback connection do),
     * or its package is a known terminal app. Treated like a sensitive field:
     * no learning, no twin or prosody capture, no autocorrect or suggestions.
     * Always on; the terminal key row's setting does not affect it.
     *
     * The TYPE_NULL test and the idea of a terminal-aware keyboard are adapted
     * from wasi-master/wmkeyboard (MIT); see the NOTICE file.
     */
    fun isTerminalEditor(inputType: Int, packageName: String?): Boolean =
        (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_NULL ||
            (packageName != null && packageName in TERMINAL_PACKAGES)

    /** Terminal apps recognised by package name even when they report a text input type. */
    val TERMINAL_PACKAGES: Set<String> = setOf(
        "com.termux",
        "org.connectbot",
        "com.sonelli.juicessh",
        "jackpal.androidterm",
        "com.server.auditor.ssh.client"
    )

    /** Any hint names a password, PIN, one-time code, card or ID number. */
    fun hasSensitiveHint(hints: List<String?>): Boolean {
        val w = hintWords(hints)
        return w.any { it in SENSITIVE_WORDS } || SENSITIVE_PHRASES.any { p -> w.windowed(p.size).any { it == p } }
    }

    /** A number field whose hint mentions a code (SMS / authenticator codes). */
    fun isOneTimeCode(inputType: Int, hints: List<String?>): Boolean =
        (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER &&
            hintWords(hints).any { it == "code" || it == "codes" }

    private fun hintWords(hints: List<String?>): List<String> = hints.filterNotNull().flatMap(::words)

    /** Splits camelCase, snake_case, kebab-case and spaces into lower-case words. */
    fun words(raw: String): List<String> =
        raw.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
            .replace(Regex("([A-Z]+)([A-Z][a-z])"), "$1 $2")
            .lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.isNotEmpty() }

    private val SENSITIVE_WORDS = setOf(
        "password", "passwd", "passcode", "passphrase", "pin", "otp", "totp", "cvv", "cvc", "csc",
        "ssn", "iban", "creditcard", "cardnumber", "onetimecode", "mfa", "2fa"
    )

    private val SENSITIVE_PHRASES = listOf(
        listOf("credit", "card"), listOf("card", "number"), listOf("cc", "number"), listOf("cc", "csc"),
        listOf("security", "code"), listOf("verification", "code"), listOf("one", "time"),
        listOf("expiration", "date"), listOf("social", "security"), listOf("routing", "number"),
        listOf("account", "number"), listOf("sms", "otp")
    )

    fun requestsNoPersonalizedLearning(imeOptions: Int): Boolean =
        (imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0

    fun requestsNoPersonalizedLearning(imeOptions: Int, privateImeOptions: String?): Boolean =
        requestsNoPersonalizedLearning(imeOptions) ||
            privateImeOptionsRequestNoPersonalizedLearning(privateImeOptions)

    /**
     * Pre-Oreo / Gboard-era incognito request: a comma-separated
     * [EditorInfo.privateImeOptions] token that ends with
     * `noPersonalizedLearning` (optionally package-prefixed), case-insensitive.
     *
     * The bare token `nm` is *not* this. In LatinIME/Gboard, `nm` means
     * "no microphone" (also `noMicrophoneKey`). Treating it as a learning
     * block would mark ordinary search fields sensitive and would put
     * FLAG_SECURE on the keyboard there.
     */
    fun privateImeOptionsRequestNoPersonalizedLearning(privateImeOptions: String?): Boolean {
        if (privateImeOptions.isNullOrBlank()) return false
        return privateImeOptions.split(',').any { token ->
            token.trim().endsWith("noPersonalizedLearning", ignoreCase = true)
        }
    }

    fun isPasswordInputType(inputType: Int): Boolean {
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT ->
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            InputType.TYPE_CLASS_NUMBER ->
                variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }
}
