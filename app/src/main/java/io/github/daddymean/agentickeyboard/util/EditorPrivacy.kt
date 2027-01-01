package io.github.daddymean.agentickeyboard.util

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
object EditorPrivacy {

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
            hasPaymentSurfaceHint(hints) ||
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

    /**
     * Removes invisible format characters that can disguise a sensitive label:
     * zero-width space/non-joiner/joiner (U+200B..U+200D), BOM (U+FEFF), soft
     * hyphen (U+00AD), bidi embeddings/overrides (U+202A..U+202E) and bidi
     * isolates (U+2066..U+2069). "Pass\u200bword" then reads as "password".
     */
    fun stripInvisibleFormatChars(raw: String): String {
        if (raw.none { it in INVISIBLE_FORMAT_CHARS }) return raw
        return raw.filterNot { it in INVISIBLE_FORMAT_CHARS }
    }

    private val INVISIBLE_FORMAT_CHARS: Set<Char> = buildSet {
        add('\u200B'); add('\u200C'); add('\u200D')
        add('\uFEFF'); add('\u00AD')
        for (c in '\u202A'..'\u202E') add(c)
        for (c in '\u2066'..'\u2069') add(c)
    }

    /**
     * Payment / charge surfaces named by editor metadata (hint text, label, field
     * name): a payment action such as "Pay Now", "Confirm Payment", "Place Order"
     * or the Chinese equivalents, including spaced-out ("P a y   N o w") and
     * invisible-character disguises; or a charge-bearing form, where one hint
     * names both a charge ("total due", "amount due", ...) and a currency amount.
     * Treated as sensitive: no learning, no capture. Fail-closed and always on.
     * The phrase lists follow Alterego's SensitiveActionGuard.
     */
    fun hasPaymentSurfaceHint(hints: List<String?>): Boolean {
        for (hint in hints) {
            if (hint.isNullOrBlank()) continue
            val cleaned = stripInvisibleFormatChars(hint).lowercase()
            val spaced = cleaned.trim().replace(WHITESPACE_REGEX, " ")
            val collapsed = spaced.replace(" ", "")
            if (PAYMENT_ACTION_PHRASES_SPACED.any { spaced.contains(it) }) return true
            if (PAYMENT_ACTION_PHRASES_COLLAPSED.any { collapsed.contains(it) }) return true
            val hasAmount = CURRENCY_AMOUNT_REGEX.containsMatchIn(spaced)
            val hasChargeTerm = CHARGE_CONTEXT_TERMS.any { spaced.contains(it) || collapsed.contains(it) }
            if (hasAmount && hasChargeTerm) return true
        }
        return false
    }

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val CURRENCY_AMOUNT_REGEX =
        Regex("(\\$|\u20ac|\u00a3|\u00a5|usd|eur|gbp|cny|rmb)\\s*\\d+|\\d+(?:\\.\\d{1,2})?\\s*(\u5143|usd|dollars)")
    private val CHARGE_CONTEXT_TERMS = listOf(
        "total due", "amount due", "order total", "charge", "payment",
        "\u4ed8\u6b3e", "\u5e94\u4ed8\u6b3e", "\u5b9e\u4ed8\u6b3e", "\u5408\u8ba1", "\u652f\u4ed8"
    )
    private val PAYMENT_ACTION_PHRASES_SPACED = listOf(
        "pay now", "confirm payment", "authorize payment", "place order",
        "complete purchase", "buy now", "one-click buy", "send money",
        "wire transfer", "confirm transfer", "submit payment", "apple pay", "google pay"
    )
    private val PAYMENT_ACTION_PHRASES_COLLAPSED = listOf(
        "paynow", "confirmpayment", "authorizepayment", "placeorder",
        "completepurchase", "buynow", "sendmoney", "wiretransfer", "submitpayment",
        "\u7acb\u5373\u4ed8\u6b3e", "\u786e\u8ba4\u652f\u4ed8", "\u7acb\u5373\u652f\u4ed8", "\u53bb\u4ed8\u6b3e",
        "\u514d\u5bc6\u652f\u4ed8", "\u786e\u8ba4\u8f6c\u8d26", "\u7acb\u5373\u8d2d\u4e70"
    )

    /** Splits camelCase, snake_case, kebab-case and spaces into lower-case words. */
    fun words(raw: String): List<String> =
        stripInvisibleFormatChars(raw)
            .replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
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
