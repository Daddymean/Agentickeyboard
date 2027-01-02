package io.github.daddymean.agentickeyboard.util

import android.text.InputType
import android.view.inputmethod.EditorInfo
import java.text.Normalizer
import java.util.Locale

/**
 * Decides whether an editor must be handled as sensitive: no learning, no
 * history, no clipboard capture and no AI. Password-type fields are always
 * sensitive. So is any editor that sets [EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING],
 * the flag browsers' incognito tabs and privacy-conscious apps use to ask the
 * keyboard not to learn from or remember what is typed (KEYBOARD-004). Some
 * apps still only send the pre-Oreo Gboard-era string in
 * [EditorInfo.privateImeOptions] (a comma-separated token ending in
 * noPersonalizedLearning); that is treated the same way.
 *
 * Metadata matching normalizes first (NFKC, invisible/format characters,
 * Unicode whitespace, Locale.ROOT lower-case) and every scan is linear in the
 * length of the metadata. Metadata longer than [MAX_METADATA_CHARS] is treated
 * as sensitive without scanning (fail closed).
 *
 * The private-options form and the idea of FLAG_SECURE on the IME window in
 * a sensitive field are adapted from wasi-master/wmkeyboard (MIT); see NOTICE.
 */
object EditorPrivacy {

    /**
     * Editor metadata (hint, label, field name, private IME options) longer than
     * this is classified sensitive without scanning. Real labels are far shorter;
     * the cap bounds work done on the main thread in onStartInput.
     */
    const val MAX_METADATA_CHARS = 512

    /** Constant stand-in for oversized metadata; every classifier treats it as sensitive. */
    internal val OVERSIZED_METADATA: String = "x".repeat(MAX_METADATA_CHARS + 1)

    /** Copies field metadata only after checking its length, so oversized input is never copied. */
    fun boundedMetadata(value: CharSequence?): String? {
        if (value == null) return null
        if (value.length > MAX_METADATA_CHARS) return OVERSIZED_METADATA
        val text = value.toString()
        return if (text.length > MAX_METADATA_CHARS) OVERSIZED_METADATA else text
    }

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
            hasOversizedMetadata(hints, privateImeOptions) ||
            hasSensitiveHint(hints) ||
            hasPaymentSurfaceHint(hints) ||
            isOneTimeCode(inputType, hints) ||
            privateImeOptionsRequestNoPersonalizedLearning(privateImeOptions) ||
            hints.any { privateImeOptionsRequestNoPersonalizedLearning(it) } ||
            isTerminalEditor(inputType, packageName)

    /** Any metadata string is longer than [MAX_METADATA_CHARS]: sensitive, not scanned. */
    fun hasOversizedMetadata(hints: List<String?>, privateImeOptions: String? = null): Boolean =
        (privateImeOptions != null && privateImeOptions.length > MAX_METADATA_CHARS) ||
            hints.any { it != null && it.length > MAX_METADATA_CHARS }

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
        if (hasOversizedMetadata(hints)) return true
        val w = hintWords(hints)
        if (w.any { it in SENSITIVE_WORDS }) return true
        // Single tokens are checked against the union of all readings, but a
        // phrase must match one coherent reading path through the metadata
        // fields. Concatenating alternative readings of the same field would
        // both miss phrases split across fields ("creditᵃ", "ᵃcard")
        // and invent phrases ("cardᵃ unrelated credit").
        // The union prefilter keeps ordinary hints on the cheap path.
        val candidates = SENSITIVE_PHRASES.filter { phrase -> phrase.all { it in w } }
        if (candidates.isNotEmpty() && hasSensitivePhrase(hints.filterNotNull(), candidates)) return true
        return hints.any { it != null && it.length <= MAX_METADATA_CHARS && isExpiryFieldLabel(it) }
    }

    private fun hasSensitivePhrase(hints: List<String>, candidates: List<List<String>>): Boolean {
        // Walk the metadata fields in order. For each field, every reading is a
        // separate alternative; only a phrase prefix carried over from earlier
        // fields is combined with it. Carried state is limited to the proper
        // prefixes of the candidate phrases (all current phrases are two
        // words), so the work is linear in the metadata size and the number of
        // fields, and empty fields simply carry the prefix across.
        val prefixes = candidates.flatMap { phrase ->
            (1 until phrase.size).map { phrase.take(it) }
        }.toSet()
        val tailSize = candidates.maxOf { it.size } - 1
        fun containsPhrase(tokens: List<String>): Boolean =
            candidates.any { phrase -> tokens.windowed(phrase.size).any { it == phrase } }

        var tails: Set<List<String>> = setOf(emptyList())
        for (hint in hints) {
            val nextTails = mutableSetOf<List<String>>()
            for (rawReading in phraseReadings(hint)) {
                // A bare number between phrase words ("card2Number") does not
                // break the phrase.
                val reading = rawReading.filterNot { t -> t.all(::digit) }
                if (containsPhrase(reading)) return true
                for (tail in tails) {
                    if (tail.isNotEmpty() && containsPhrase(tail + reading.take(tailSize))) return true
                    val tokens = tail + reading
                    val suffix = prefixes.filter { tokens.size >= it.size && tokens.takeLast(it.size) == it }
                        .maxByOrNull { it.size }
                    nextTails += suffix ?: emptyList()
                }
            }
            tails = nextTails
        }
        return false
    }

    /** Every tokenization of one metadata string that [words] would produce, kept separate. */
    private fun phraseReadings(raw: String): Set<List<String>> = buildSet {
        add(phraseWords(raw, asSpace = false))
        val invisible = hasInvisible(raw)
        val nonAscii = hasNonAscii(raw)
        if (invisible || nonAscii) add(phraseWords(raw, asSpace = true))
        if (hasCompatibilitySymbol(raw)) add(phraseWords(raw, asSpace = false, separateSymbols = false))
        // Always include the original reading (see words()).
        add(originalAsciiWords(raw))
        if (invisible) add(originalAsciiWords(removeInvisible(raw)))
        for (extra in extraReadings(raw)) add(tokenTexts(insertWordBoundaries(extra)))
    }

    private fun phraseWords(raw: String, asSpace: Boolean, separateSymbols: Boolean = true): List<String> =
        tokenTexts(insertWordBoundaries(cleanCopy(raw, asSpace, separateSymbols)))

    /** A number field whose hint mentions a code (SMS / authenticator codes). */
    fun isOneTimeCode(inputType: Int, hints: List<String?>): Boolean =
        (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER &&
            !hasOversizedMetadata(hints) &&
            hintWords(hints).any { it == "code" || it == "codes" }

    private fun hintWords(hints: List<String?>): List<String> =
        hints.filterNotNull().filter { it.length <= MAX_METADATA_CHARS }.flatMap(::words)

    // ---------------------------------------------------------------------
    // Normalization
    // ---------------------------------------------------------------------

    /**
     * Invisible or default-ignorable characters that can disguise a label:
     * zero-width space/non-joiner/joiner and LRM/RLM (U+200B..U+200F), word
     * joiner and invisible operators (U+2060..U+2064), BOM (U+FEFF), soft hyphen
     * (U+00AD), bidi embeddings/overrides (U+202A..U+202E), isolates
     * (U+2066..U+2069), Arabic letter mark (U+061C), Mongolian selectors and
     * vowel separator (U+180B..U+180E), combining grapheme joiner (U+034F),
     * Hangul fillers, variation selectors (U+FE00..U+FE0F, U+E0100..U+E01EF),
     * and tag characters (U+E0000..U+E007F). Checked by code point.
     */
    internal fun isInvisibleCodePoint(cp: Int): Boolean =
        cp in 0x200B..0x200F ||
            cp in 0x2060..0x2064 ||
            cp in 0x2066..0x206F ||
            cp == 0x0000 ||
            cp in 0x1D173..0x1D17A ||
            cp in 0x202A..0x202E ||
            cp == 0xFEFF || cp == 0x00AD || cp == 0x061C || cp == 0x034F ||
            cp in 0x180B..0x180E ||
            cp == 0x115F || cp == 0x1160 || cp == 0x3164 || cp == 0xFFA0 ||
            cp in 0xFE00..0xFE0F ||
            cp in 0xE0100..0xE01EF ||
            cp in 0xE0000..0xE007F ||
            // Less common blanks and invisible format characters.
            cp == 0x2800 || cp == 0x17B4 || cp == 0x17B5 || cp in 0xFFF9..0xFFFB

    /** Unicode spaces treated as ordinary whitespace (plus Character whitespace/space chars). */
    private fun isUnicodeSpace(cp: Int): Boolean =
        cp == 0xA0 || cp in 0x2000..0x200A || cp == 0x202F || cp == 0x205F || cp == 0x3000 ||
            Character.isWhitespace(cp) || Character.isSpaceChar(cp)

    /** Compatibility symbols such as ①, ¹ and ™, which NFKC turns into letters or digits. */
    private fun isCompatibilitySymbol(cp: Int): Boolean {
        if (cp < 0x80) return false
        return when (Character.getType(cp).toByte()) {
            Character.OTHER_NUMBER, Character.LETTER_NUMBER,
            Character.OTHER_SYMBOL, Character.MATH_SYMBOL,
            Character.MODIFIER_SYMBOL, Character.CURRENCY_SYMBOL -> true
            else -> false
        }
    }

    private fun hasCompatibilitySymbol(raw: String): Boolean {
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            i += Character.charCount(cp)
            if (isCompatibilitySymbol(cp)) return true
        }
        return false
    }

    /**
     * Surrounds compatibility symbols with spaces before NFKC, so "password①"
     * becomes "password 1" and "Pay now™" becomes "Pay now TM" instead of
     * joining the expansion to the adjacent word. Linear.
     */
    private fun separateCompatibilitySymbols(raw: String): String {
        if (!hasCompatibilitySymbol(raw)) return raw
        val sb = StringBuilder(raw.length + 8)
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            i += Character.charCount(cp)
            if (isCompatibilitySymbol(cp)) {
                val symbol = String(Character.toChars(cp))
                val expanded = Normalizer.normalize(symbol, Normalizer.Form.NFKC)
                if (expanded != symbol) {
                    sb.append(' ').append(expanded).append(' ')
                } else {
                    sb.appendCodePoint(cp)
                }
            } else {
                sb.appendCodePoint(cp)
            }
        }
        return sb.toString()
    }

    private fun cleanCopy(raw: String, invisibleAsSpace: Boolean, separateSymbols: Boolean = true): String {
        val source = if (separateSymbols) separateCompatibilitySymbols(raw) else raw
        val nfkc = Normalizer.normalize(source, Normalizer.Form.NFKC)
        val sb = StringBuilder(nfkc.length)
        var i = 0
        while (i < nfkc.length) {
            val cp = nfkc.codePointAt(i)
            i += Character.charCount(cp)
            when {
                isInvisibleCodePoint(cp) -> if (invisibleAsSpace) sb.append(' ')
                isUnicodeSpace(cp) -> sb.append(' ')
                else -> sb.appendCodePoint(cp)
            }
        }
        return sb.toString()
    }

    /**
     * Removes invisible format characters so "Pass\u200bword" reads as
     * "password". Kept for callers; matching uses [normalizeMetadata].
     */
    fun stripInvisibleFormatChars(raw: String): String = cleanCopy(raw, invisibleAsSpace = false)

    /**
     * Canonical form used for matching: NFKC, invisible characters removed (or
     * turned into spaces when [invisibleAsSpace]), Unicode spaces turned into
     * ' ', Locale.ROOT lower-case, dotless i mapped to i.
     */
    internal fun normalizeMetadata(raw: String, invisibleAsSpace: Boolean): String =
        cleanCopy(raw, invisibleAsSpace).lowercase(Locale.ROOT).replace('\u0131', 'i')

    private fun lower(c: Char) = c in 'a'..'z'
    private fun upper(c: Char) = c in 'A'..'Z'
    private fun digit(c: Char) = c in '0'..'9'

    /**
     * Linear scan that inserts a space at camelCase, acronym and letter/digit
     * boundaries, before lower-casing: payNow -> pay Now, PINCode -> PIN Code,
     * payNow2 -> pay Now 2.
     */
    internal fun insertWordBoundaries(text: CharSequence): String {
        val sb = StringBuilder(text.length + 8)
        for (i in text.indices) {
            val c = text[i]
            if (i > 0) {
                val prev = text[i - 1]
                val camel = upper(c) && (lower(prev) || digit(prev))
                val acronym = upper(c) && upper(prev) && i + 1 < text.length && lower(text[i + 1])
                val alphanumeric = (digit(prev) && (lower(c) || upper(c))) ||
                    (digit(c) && (lower(prev) || upper(prev)))
                if (camel || acronym || alphanumeric) sb.append(' ')
            }
            // Underscores and hyphens, like other punctuation, separate words.
            sb.append(if (c == '_' || c == '-') ' ' else c)
        }
        return sb.toString()
    }

    /** Lower-cased ASCII letter/digit runs plus their offsets. Linear, no regex. */
    private fun tokenize(text: String): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (lower(c) || digit(c)) {
                val start = i
                while (i < text.length && (lower(text[i]) || digit(text[i]))) i++
                out += Token(text.substring(start, i), start, i)
            } else {
                i++
            }
        }
        return out
    }

    private class Token(val text: String, val start: Int, val end: Int)

    private fun lowerCopy(text: String): String =
        text.lowercase(Locale.ROOT).replace('\u0131', 'i')

    private fun tokenTexts(text: String): List<String> = tokenize(lowerCopy(text)).map { it.text }

    /**
     * Splits camelCase, snake_case, kebab-case and spaces into lower-case words.
     * Invisible characters are evaluated both removed ("Pass\u200bword" ->
     * password) and as separators ("Enter\u200bpassword" -> enter, password), so
     * stripping a disguise never hides a match the un-stripped text had.
     */
    fun words(raw: String): List<String> {
        if (raw.length > MAX_METADATA_CHARS) return emptyList()
        val removed = wordsWithInvisible(raw, asSpace = false)
        val separated = wordsWithInvisible(raw, asSpace = true)
        var result = if (removed == separated) removed else removed + separated
        // Also keep symbols joined as NFKC produced them, so words written entirely
        // in circled or other compatibility letters are still recognised.
        if (hasCompatibilitySymbol(raw)) {
            val joined = wordsWithInvisible(raw, asSpace = false, separateSymbols = false)
            if (joined != removed) result = result + joined
        }
        // NFKC can join an adjacent non-ASCII character to a word. Retain the
        // original ASCII-token reading as an additional check, so normalization
        // does not lose labels that the unnormalized matcher recognised.
        // Always keep the original reading, also for plain ASCII: the
        // letter/digit split turns "2faCode" into [2, fa, code], while main's
        // camelCase-only split kept the sensitive token "2fa".
        val original = originalAsciiWords(raw)
        if (original.isNotEmpty() && original != removed && original != result) result = result + original
        if (hasInvisible(raw)) {
            val withoutInvisible = originalAsciiWords(removeInvisible(raw))
            if (withoutInvisible.isNotEmpty() && withoutInvisible != original &&
                withoutInvisible != removed) result = result + withoutInvisible
        }
        for (extra in extraReadings(raw)) {
            val w = tokenTexts(insertWordBoundaries(extra))
            if (w.isNotEmpty() && w != removed) result = result + w
        }
        return result
    }

    /**
     * Additional linear readings, each checked alongside the others:
     * - combining marks removed (NFD, drop marks, NFKC), so "pass" + U+0301 + "word"
     *   reads as password;
     * - compatibility letters NFKC-mapped one code point at a time while
     *   modifier letters, ordinals and ligatures become separators, so a
     *   fullwidth "password" followed by a modifier letter keeps its boundary;
     * - the original text with case boundaries not split, so mixed-case
     *   spellings such as PassWord or PASSword read as one word.
     */
    private fun extraReadings(raw: String): List<String> {
        val out = ArrayList<String>(3)
        stripCombiningMarks(raw)?.let { out += it }
        separateAnnotationLetters(raw)?.let { out += it }
        out += caseJoinedText(raw)
        return out
    }

    private fun isCombiningMark(cp: Int): Boolean = when (Character.getType(cp).toByte()) {
        Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
        else -> false
    }

    private fun stripCombiningMarks(raw: String): String? {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        var found = false
        var i = 0
        while (i < decomposed.length) {
            val cp = decomposed.codePointAt(i)
            i += Character.charCount(cp)
            if (isCombiningMark(cp)) { found = true; break }
        }
        if (!found) return null
        val sb = StringBuilder(decomposed.length)
        i = 0
        while (i < decomposed.length) {
            val cp = decomposed.codePointAt(i)
            i += Character.charCount(cp)
            if (!isCombiningMark(cp)) sb.appendCodePoint(cp)
        }
        return Normalizer.normalize(sb.toString(), Normalizer.Form.NFKC)
    }

    /** Modifier letters, feminine/masculine ordinals and Latin ligatures that NFKC turns into letters. */
    private fun isAnnotationLetter(cp: Int): Boolean {
        if (cp < 0x80) return false
        if (cp == 0x00AA || cp == 0x00BA || cp in 0xFB00..0xFB06) return true
        return Character.getType(cp) == Character.MODIFIER_LETTER.toInt()
    }

    private fun separateAnnotationLetters(raw: String): String? {
        var found = false
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            i += Character.charCount(cp)
            if (isAnnotationLetter(cp)) { found = true; break }
        }
        if (!found) return null
        val sb = StringBuilder(raw.length + 8)
        i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            i += Character.charCount(cp)
            if (isAnnotationLetter(cp)) {
                sb.append(' ')
            } else {
                sb.append(Normalizer.normalize(String(Character.toChars(cp)), Normalizer.Form.NFKC))
            }
        }
        return sb.toString()
    }

    /** Like [originalAsciiText] but without splitting camelCase, so PassWord -> password. */
    private fun caseJoinedText(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (c in raw) {
            when {
                lower(c) || digit(c) -> sb.append(c)
                upper(c) -> sb.append((c.code + ('a'.code - 'A'.code)).toChar())
                c == 'K' -> sb.append('k')
                else -> sb.append(' ')
            }
        }
        return sb.toString()
    }

    private fun hasNonAscii(raw: String): Boolean = raw.any { it.code >= 0x80 }

    private fun hasInvisible(raw: String): Boolean {
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            i += Character.charCount(cp)
            if (isInvisibleCodePoint(cp)) return true
        }
        return false
    }

    private fun removeInvisible(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            i += Character.charCount(cp)
            if (!isInvisibleCodePoint(cp)) sb.appendCodePoint(cp)
        }
        return sb.toString()
    }

    /** Linear tokenize of the original text, before compatibility normalization. */
    private fun originalAsciiText(raw: String): String {
        val sb = StringBuilder(raw.length + 8)
        for (i in raw.indices) {
            val c = raw[i]
            if (i > 0 && upper(c)) {
                val prev = raw[i - 1]
                if (lower(prev) || digit(prev) ||
                    (upper(prev) && i + 1 < raw.length && lower(raw[i + 1]))) sb.append(' ')
            }
            when {
                lower(c) || digit(c) -> sb.append(c)
                upper(c) -> sb.append((c.code + ('a'.code - 'A'.code)).toChar())
                c == '\u212A' -> sb.append('k')
                // U+0130 lower-cases to "i" plus a combining dot, which splits the token.
                c == '\u0130' -> sb.append(" i ")
                else -> sb.append(' ')
            }
        }
        return sb.toString()
    }

    private fun originalAsciiWords(raw: String): List<String> =
        tokenTexts(originalAsciiText(raw))

    private fun wordsWithInvisible(raw: String, asSpace: Boolean, separateSymbols: Boolean = true): List<String> {
        val cleaned = cleanCopy(raw, asSpace, separateSymbols)
        val split = tokenTexts(insertWordBoundaries(cleaned))
        // Preserve mixed letter/digit tokens such as cvv2, cvn2 and 2fa.
        val mixed = tokenTexts(cleaned).filter { t -> t.any(::digit) && t.any(::lower) }
        val base = if (mixed.isEmpty()) split else split + mixed
        // Adjacent acronyms are not split by the camelCase rules (HTTPCVVCode ->
        // httpcvv, code). Also expose a sensitive word found inside such a run.
        val embedded = acronymEmbeddedWords(cleaned)
        return if (embedded.isEmpty()) base else base + embedded
    }

    /**
     * Sensitive words embedded in a run of upper-case letters that the
     * camelCase rules leave joined, e.g. HTTPCVVCode -> cvv. Only runs of
     * upper-case letters and digits are searched. Linear: each run is compared
     * against a fixed, short word list.
     */
    private fun acronymEmbeddedWords(cleaned: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < cleaned.length) {
            if (!upper(cleaned[i])) { i++; continue }
            val start = i
            var letters = 0
            while (i < cleaned.length && (upper(cleaned[i]) || digit(cleaned[i]))) {
                if (upper(cleaned[i])) letters++
                i++
            }
            if (letters < 2) continue
            val run = cleaned.substring(start, i).lowercase(Locale.ROOT)
            for (w in ACRONYM_EMBEDDED_WORDS) {
                if (run.length > w.length && run.contains(w)) out += w
            }
        }
        return out
    }

    // Short words that occur inside ordinary upper-case words are left out:
    // PIN (CHOPIN), SSN (CROSSNUMBER), IBAN (IBANEZ), OTP, TOTP and MFA.
    private val ACRONYM_EMBEDDED_WORDS = listOf(
        "password", "passwd", "passcode", "passphrase", "cvv", "cvc", "csc"
    )

    private val SENSITIVE_WORDS = setOf(
        "password", "passwd", "passcode", "passphrase", "pin", "otp", "totp", "cvv", "cvc", "csc",
        "ssn", "iban", "creditcard", "cardnumber", "onetimecode", "mfa", "2fa",
        "cvv2", "cvc2", "cvn2", "expiry"
    )

    private val SENSITIVE_PHRASES = listOf(
        listOf("credit", "card"), listOf("card", "number"), listOf("cc", "number"), listOf("cc", "csc"),
        listOf("security", "code"), listOf("verification", "code"), listOf("one", "time"),
        listOf("expiration", "date"), listOf("social", "security"), listOf("routing", "number"),
        listOf("account", "number"), listOf("sms", "otp"),
        listOf("cc", "num"), listOf("cc", "exp"), listOf("expiry", "date"), listOf("exp", "date"),
        listOf("expiration", "month"), listOf("expiration", "year"),
        listOf("billing", "zip"), listOf("billing", "postal"), listOf("billing", "postcode")
    )

    /**
     * A field whose whole label is an expiry format such as "MM/YY", "MM / YYYY"
     * or "MM/YY/CVV". Only the whole label counts, so prose mentioning it is not
     * matched.
     */
    private fun isExpiryFieldLabel(raw: String): Boolean {
        val s = normalizeMetadata(raw, invisibleAsSpace = false).replace(" ", "")
        if (s.length > 16) return false
        val m = EXPIRY_LABEL.matchEntire(s) ?: return false
        return m.groupValues[1] != m.groupValues[2]
    }

    private val EXPIRY_LABEL = Regex("(mm|m)[/\\-.](yy|yyyy|y)(?:[/\\-.]?(?:cvv|cvc|cvv2|cvc2))?")

    // ---------------------------------------------------------------------
    // Payment / charge surfaces
    // ---------------------------------------------------------------------

    /**
     * Payment / charge surfaces named by editor metadata (hint text, label, field
     * name, private IME options): a payment action such as "Pay Now",
     * "Confirm Payment", "Place Order" (also pay_now / place_order) or the
     * Chinese equivalents, including spaced-out ("P a y   N o w") and
     * invisible-character disguises; or a charge-bearing label, where one piece
     * of metadata the IME receives names both a charge ("total due", "amount
     * due", ...) and a currency amount. Latin phrases match whole words only.
     * Treated as sensitive: no learning, no capture. Fail-closed and always on.
     * The phrase lists follow Alterego's SensitiveActionGuard.
     */
    fun hasPaymentSurfaceHint(hints: List<String?>): Boolean {
        for (hint in hints) {
            if (hint == null) continue
            if (hint.length > MAX_METADATA_CHARS) return true
            if (hint.isBlank()) continue
            if (paymentIn(hint, invisibleAsSpace = false)) return true
            if (paymentIn(hint, invisibleAsSpace = true)) return true
            if (hasCompatibilitySymbol(hint) &&
                paymentIn(hint, invisibleAsSpace = false, separateSymbols = false)
            ) return true
            if (hasNonAscii(hint)) {
                val original = originalAsciiText(hint)
                if (paymentIn(original, invisibleAsSpace = false)) return true
                if (hasInvisible(hint) &&
                    paymentIn(originalAsciiText(removeInvisible(hint)), invisibleAsSpace = false)
                ) return true
            }
        }
        return false
    }

    private fun paymentIn(hint: String, invisibleAsSpace: Boolean, separateSymbols: Boolean = true): Boolean {
        val cleaned = cleanCopy(hint, invisibleAsSpace, separateSymbols)
        val text = lowerCopy(cleaned)
        val segmented = lowerCopy(insertWordBoundaries(cleaned))
        val tokens = tokenize(segmented)
        if (PAYMENT_ACTION_PHRASES.any { containsPhrase(tokens, it) }) return true
        // Exact run-together phrases only: "paynow" matches, "prepaynow" does not.
        if (tokens.any { it.text in PAYMENT_ACTION_PHRASES_COMPACT }) return true
        val originalTokens = tokenize(text)
        if (containsSpacedLettersPhrase(originalTokens, text)) return true
        // Chinese phrases are not space-delimited: substring match on the text without spaces.
        val compact = text.replace(" ", "")
        if (CHINESE_PAYMENT_PHRASES.any { compact.contains(it) }) return true
        val hasChargeTerm = CHARGE_CONTEXT_PHRASES.any { containsPhrase(tokens, it) } ||
            tokens.any { it.text in CHARGE_CONTEXT_COMPACT } ||
            CHINESE_CHARGE_TERMS.any { compact.contains(it) }
        return hasChargeTerm && containsCurrencyAmount(text)
    }

    private fun containsPhrase(tokens: List<Token>, phrase: List<String>): Boolean {
        if (phrase.isEmpty() || tokens.size < phrase.size) return false
        for (i in 0..tokens.size - phrase.size) {
            var ok = true
            for (j in phrase.indices) {
                if (tokens[i + j].text != phrase[j]) { ok = false; break }
            }
            if (ok) return true
        }
        return false
    }

    /**
     * Spaced-out disguise such as "P a y   N o w": single-letter tokens separated
     * by single spaces are joined, and the joined run must contain a phrase with
     * its spaces removed. Ordinary text is not joined.
     */
    private fun containsSpacedLettersPhrase(tokens: List<Token>, text: String): Boolean {
        var i = 0
        while (i < tokens.size) {
            if (tokens[i].text.length != 1) { i++; continue }
            val sb = StringBuilder()
            var j = i
            while (j < tokens.size && tokens[j].text.length == 1 &&
                (j == i || onlySpacesBetween(text, tokens[j - 1].end, tokens[j].start))
            ) {
                sb.append(tokens[j].text)
                j++
            }
            val run = sb.toString()
            if (run.length >= 4 && PAYMENT_ACTION_PHRASES_COMPACT.any { run.contains(it) }) return true
            i = if (j > i) j else i + 1
        }
        return false
    }

    private fun onlySpacesBetween(text: String, from: Int, to: Int): Boolean {
        if (to <= from) return false
        for (k in from until to) if (text[k] != ' ') return false
        return true
    }

    private fun isAsciiDigit(c: Char) = c in '0'..'9'
    private fun isAsciiLetter(c: Char) = c in 'a'..'z'

    /**
     * Linear currency-amount scan (no regex): a currency symbol ($, €, £, ¥) or
     * whole-word code (usd, eur, gbp, cny, rmb) followed by optional spaces and a
     * digit; or a digit run (optional .dd) followed by optional spaces and 元,
     * dollars, or a whole-word usd. Each character is visited a constant number
     * of times.
     */
    internal fun containsCurrencyAmount(text: String): Boolean {
        val n = text.length
        var i = 0
        while (i < n) {
            val c = text[i]
            if (c == '$' || c == '\u20ac' || c == '\u00a3' || c == '\u00a5') {
                var k = i + 1
                while (k < n && text[k] == ' ') k++
                if (k < n && isAsciiDigit(text[k])) return true
            } else if (isAsciiLetter(c) && (i == 0 || !isAsciiLetter(text[i - 1]))) {
                var e = i
                while (e < n && isAsciiLetter(text[e])) e++
                val word = text.substring(i, e)
                if (word in CURRENCY_CODES) {
                    var k = e
                    while (k < n && text[k] == ' ') k++
                    if (k < n && isAsciiDigit(text[k])) return true
                }
                i = e
                continue
            }
            if (isAsciiDigit(c) && (i == 0 || !isAsciiDigit(text[i - 1]))) {
                var e = i
                while (e < n && isAsciiDigit(text[e])) e++
                if (e + 1 < n && text[e] == '.' && isAsciiDigit(text[e + 1])) {
                    e++
                    while (e < n && isAsciiDigit(text[e])) e++
                }
                var k = e
                while (k < n && text[k] == ' ') k++
                if (k < n) {
                    if (text[k] == '\u5143') return true
                    if (text.startsWith("dollars", k) && (k + 7 == n || !isAsciiLetter(text[k + 7]))) return true
                    if (text.startsWith("usd", k) && (k + 3 == n || !isAsciiLetter(text[k + 3]))) return true
                }
                i = maxOf(e, i + 1)
                continue
            }
            i++
        }
        return false
    }

    private val CURRENCY_CODES = setOf("usd", "eur", "gbp", "cny", "rmb")

    private val CHARGE_CONTEXT_PHRASES = listOf(
        "total due", "amount due", "order total", "charge", "charged", "charges", "payment"
    ).map { it.split(' ') }
    private val CHARGE_CONTEXT_COMPACT = CHARGE_CONTEXT_PHRASES.map { it.joinToString("") }.toSet()
    private val CHINESE_CHARGE_TERMS = listOf(
        "\u4ed8\u6b3e", "\u5e94\u4ed8\u6b3e", "\u5b9e\u4ed8\u6b3e", "\u5408\u8ba1", "\u652f\u4ed8"
    )
    private val PAYMENT_ACTION_PHRASES = listOf(
        "pay now", "confirm payment", "authorize payment", "place order",
        "complete purchase", "buy now", "one click buy", "send money",
        "wire transfer", "confirm transfer", "submit payment", "apple pay", "google pay"
    ).map { tokenTexts(it) }
    private val PAYMENT_ACTION_PHRASES_COMPACT = PAYMENT_ACTION_PHRASES.map { it.joinToString("") }.toSet()
    private val CHINESE_PAYMENT_PHRASES = listOf(
        "\u7acb\u5373\u4ed8\u6b3e", "\u786e\u8ba4\u652f\u4ed8", "\u7acb\u5373\u652f\u4ed8", "\u53bb\u4ed8\u6b3e",
        "\u514d\u5bc6\u652f\u4ed8", "\u786e\u8ba4\u8f6c\u8d26", "\u7acb\u5373\u8d2d\u4e70"
    )

    fun requestsNoPersonalizedLearning(imeOptions: Int): Boolean =
        (imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0

    fun requestsNoPersonalizedLearning(imeOptions: Int, privateImeOptions: String?): Boolean =
        requestsNoPersonalizedLearning(imeOptions) ||
            privateImeOptionsRequestNoPersonalizedLearning(privateImeOptions)

    /**
     * Pre-Oreo / Gboard-era incognito request: a comma-separated
     * [EditorInfo.privateImeOptions] token that ends with
     * noPersonalizedLearning (optionally package-prefixed), case-insensitive.
     * Invisible characters are stripped and the text is NFKC-normalized first;
     * an oversized string counts as a request (fail closed).
     *
     * The bare token nm is *not* this. In LatinIME/Gboard, nm means
     * "no microphone" (also noMicrophoneKey). Treating it as a learning
     * block would mark ordinary search fields sensitive and would put
     * FLAG_SECURE on the keyboard there.
     */
    fun privateImeOptionsRequestNoPersonalizedLearning(privateImeOptions: String?): Boolean {
        if (privateImeOptions.isNullOrBlank()) return false
        if (privateImeOptions.length > MAX_METADATA_CHARS) return true
        // Keep the original case-insensitive comparison as well: U+0130 and
        // U+0131 match "i" case-insensitively, but lower-casing turns U+0130
        // into "i" plus a combining dot, which the normalized check misses.
        if (privateImeOptions.split(',').any { token ->
                token.trim().endsWith("noPersonalizedLearning", ignoreCase = true)
            }) return true
        val cleaned = normalizeMetadata(privateImeOptions, invisibleAsSpace = false)
        return cleaned.split(',').any { token ->
            token.trim().endsWith("nopersonalizedlearning")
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
