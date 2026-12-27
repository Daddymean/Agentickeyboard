package io.github.daddymean.agentickeyboard.util

/**
 * Checks on text that a language model hands back before the keyboard shows or
 * applies it. Pure Kotlin so every rule has a JVM unit test.
 *
 * Small on-device models fail in a few predictable ways: they think out loud,
 * they open with a sentence of chat before the answer, they wrap the answer in
 * fences or quotes, and they sometimes stop early and return only the first part
 * of the text. [vet] turns raw model output into either the clean answer or null.
 *
 * Nothing here logs, stores or keeps text.
 */
object AiResultGuard {

    /**
     * A result shorter than this share of the input is treated as cut off. Set
     * for proofreading, where the answer should be about as long as the input.
     */
    const val MIN_LENGTH_SHARE = 0.7

    /** Inputs shorter than this skip the length rule; a share of a few characters means little. */
    const val MIN_INPUT_FOR_LENGTH_RULE = 8

    /** How a request relates to length, so a deliberate shortening is not rejected. */
    enum class LengthExpectation {
        /** Proofread, grammar fix, tone changes that keep the size: the result must not shrink much. */
        KEEP,

        /** The caller asked for something shorter: only an empty result is rejected. */
        MAY_SHRINK
    }

    /**
     * What size to expect from a rewrite with [instruction]. Tones that keep the
     * size (formal, warmer, longer) must not shrink; shortening, and any free-form
     * instruction that maps to no preset tone, may.
     */
    fun expectationForRewrite(instruction: String): LengthExpectation =
        when (OnDeviceAi.toneFor(instruction)) {
            null, OnDeviceTone.SHORTEN -> LengthExpectation.MAY_SHRINK
            else -> LengthExpectation.KEEP
        }

    /**
     * Returns the cleaned [raw] model output for [input], or null when it should
     * be dropped (blank, only thinking text, or cut off).
     */
    fun vet(
        input: String,
        raw: String?,
        expectation: LengthExpectation = LengthExpectation.KEEP
    ): String? {
        val cleaned = clean(input, raw) ?: return null
        if (expectation == LengthExpectation.KEEP && isCutOff(input, cleaned)) return null
        return cleaned
    }

    /** True when [result] is clearly shorter than the [input] it was made from. */
    fun isCutOff(input: String, result: String): Boolean {
        val inLen = input.trim().length
        if (inLen < MIN_INPUT_FOR_LENGTH_RULE) return false
        return result.trim().length < inLen * MIN_LENGTH_SHARE
    }

    /**
     * Strips thinking blocks, a leading chat preamble, a code fence and wrapping
     * quotes from [raw]. Returns null when nothing usable is left. [input] is
     * consulted so that text the user really wrote (a draft that starts with a
     * quote, or with "Here is the plan:") is never trimmed away, including when
     * proofreading has lightly corrected that line.
     *
     * A preamble, a fence and wrapping quotes can hide one another
     * ("Here is the corrected text:\n```text\n...\n```"). Cloud grammar and
     * rewrite vet once, so this repeats until nothing more comes off.
     */
    fun clean(input: String, raw: String?): String? {
        var text = raw ?: return null
        text = stripThinking(text) ?: return null
        text = text.trim()
        repeat(4) {
            val before = text
            text = stripFence(text)
            text = stripPreamble(input, text)
            text = stripWrappingQuotes(input, text)
            text = text.trim()
            if (text.isEmpty() || text == before) return text.takeIf { it.isNotEmpty() }
        }
        return text.takeIf { it.isNotEmpty() }
    }

    // --- thinking ----------------------------------------------------------------

    private val THINK_TAGS = listOf("think", "thinking", "thought", "reasoning", "reflection")

    private val THINK_BLOCKS: List<Regex> = THINK_TAGS.map {
        Regex("<$it>.*?</$it>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    }
    private val THINK_OPEN: List<Regex> = THINK_TAGS.map { Regex("<$it>", RegexOption.IGNORE_CASE) }
    private val THINK_CLOSE: List<Regex> = THINK_TAGS.map { Regex("</$it>", RegexOption.IGNORE_CASE) }

    // Channel-style markers some local models use around their reasoning.
    private val CHANNEL_BLOCK =
        Regex("<\\|channel>.*?<channel\\|>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val CHANNEL_OPEN = Regex("<\\|channel>", RegexOption.IGNORE_CASE)
    private val CHANNEL_CLOSE = Regex("<channel\\|>", RegexOption.IGNORE_CASE)

    /**
     * Removes complete thinking blocks. A closing marker with no opener means the
     * model began mid-thought, so only what follows it is kept. An opener with no
     * closer means the output stopped inside the thinking, which leaves no answer
     * at all (null).
     */
    private fun stripThinking(raw: String): String? {
        var text = raw
        THINK_BLOCKS.forEach { text = it.replace(text, "") }
        text = CHANNEL_BLOCK.replace(text, "")
        THINK_CLOSE.forEach { close ->
            val last = close.findAll(text).lastOrNull()
            if (last != null) text = text.substring(last.range.last + 1)
        }
        CHANNEL_CLOSE.findAll(text).lastOrNull()?.let { text = text.substring(it.range.last + 1) }
        if (THINK_OPEN.any { it.containsMatchIn(text) } || CHANNEL_OPEN.containsMatchIn(text)) return null
        return text
    }

    // --- fences, preamble, quotes -------------------------------------------------

    private fun stripFence(text: String): String {
        if (!text.startsWith("```")) return text
        val afterOpen = text.removePrefix("```")
        // Drop an optional language tag on the opening line.
        val body = afterOpen.substringAfter('\n', afterOpen)
        return body.trim().removeSuffix("```").trim()
    }

    // Strip explicit model narration, not arbitrary "Here is …:" headings.
    // A rewrite can legitimately introduce a new heading unrelated to the first
    // line of the input; preserving ambiguous content avoids silent data loss.
    private val PREAMBLE_LINE = Regex(
        "^(?:(?:sure|okay|ok|certainly|of course|absolutely)[,!.]?\\s+)?" +
            "(?:(?:here(?:'s| is| are)|below is)\\s+(?:(?:the|a|an|your|my)\\s+)?" +
            "(?:(?:corrected|fixed|proofread|rewritten|revised|edited|improved|polished|shortened|condensed|shorter|longer|clearer|more concise|more formal|more professional)\\s+" +
            "(?:text|version|output|answer|rewrite|draft|message|sentence|paragraph)|(?:rewrite|proofread|correction))|" +
            "i(?:'ve| have)\\s+(?:corrected|fixed|proofread|rewritten|revised|edited|shortened|improved)\\s+" +
            "(?:(?:the|your)\\s+)?(?:text|draft|message|sentence|paragraph))\\s*:\\s*$",
        RegexOption.IGNORE_CASE
    )

    // Plural introductions can be genuine headings ("Here are the corrections:").
    // Require an extra chat cue rather than deleting a newly written heading.
    private val EXPLICIT_PLURAL_PREAMBLE_LINE = Regex(
        "^(?:sure|okay|ok|certainly|of course|absolutely)[,!.]?\\s+" +
            "(?:here(?:'s| is| are)|below (?:is|are))\\s+(?:(?:the|your|my)\\s+)?" +
            "(?:(?:corrected|fixed|proofread|rewritten|revised|edited|improved|polished|shortened|condensed|shorter|longer|clearer|more concise|more formal|more professional)\\s+" +
            "(?:texts|versions|outputs|answers|rewrites|drafts|messages|sentences|paragraphs)|(?:rewrites|corrections))\\s*:\\s*$",
        RegexOption.IGNORE_CASE
    )

    // Addressing the recipient's text is stronger evidence of model narration.
    private val EXPLICIT_RECIPIENT_PREAMBLE_LINE = Regex(
        "^(?:(?:sure|okay|ok|certainly|of course|absolutely)[,!.]?\\s+)?" +
            "i(?:'ve| have)\\s+(?:corrected|fixed|proofread|rewritten|revised|edited|shortened|improved|polished|condensed)\\s+" +
            "your\\s+(?:texts?|drafts?|messages?|sentences?|paragraphs?)\\s*:\\s*$",
        RegexOption.IGNORE_CASE
    )

    /** How many light word fixes still count as the user's own line, not chat. */
    private const val MAX_WORDING_EDITS = 2

    private val AGREEMENT = listOf(
        setOf("is", "are"),
        setOf("was", "were"),
        setOf("has", "have"),
        setOf("this", "these"),
        setOf("that", "those"),
        setOf("a", "an")
    )

    private val LABEL_PREFIX = Regex(
        "^\\**(?:corrected|proofread|fixed|revised|rewritten|improved|final)(?:\\s+(?:text|version|output))?\\**\\s*:\\s*\\**",
        RegexOption.IGNORE_CASE
    )

    private fun stripPreamble(input: String, text: String): String {
        val firstLineOf = { s: String -> s.trimStart().lineSequence().firstOrNull().orEmpty().trim() }
        val inputFirst = firstLineOf(input)
        var out = text

        // A whole line of chat before the answer.
        // Alone on its line with nothing after it, it is all the model said: no answer.
        // A line that is the user's own first line, including a light proofread of
        // it ("Here is the plans:" -> "Here are the plans:"), is not chat.
        val lines = out.lines()
        val first = lines.first().trim()
        if (first.isNotEmpty() &&
            (PREAMBLE_LINE.matches(first) || EXPLICIT_PLURAL_PREAMBLE_LINE.matches(first) ||
                EXPLICIT_RECIPIENT_PREAMBLE_LINE.matches(first)) &&
            !correspondsToUserLine(inputFirst, first)
        ) {
            out = lines.drop(1).joinToString("\n").trim()
        }

        // A label glued to the front of the answer ("Corrected text: ...").
        val label = LABEL_PREFIX.find(out)
        if (label != null && !LABEL_PREFIX.containsMatchIn(input.trimStart())) {
            out = out.substring(label.range.last + 1).trim()
        }
        return out
    }

    /**
     * True when [candidate] is the user's own first line, including a light
     * proofread of it. "Here is the plans:" corresponds to "Here are the plans:";
     * "Here is the plan:" does not correspond to "Here is the corrected text:".
     */
    private fun correspondsToUserLine(inputFirst: String, candidate: String): Boolean {
        if (inputFirst.equals(candidate, ignoreCase = true)) return true
        val user = wordingTokens(inputFirst)
        val model = wordingTokens(candidate)
        if (user.isEmpty() || model.isEmpty() || user.size != model.size) return false
        var edits = 0
        for (i in user.indices) {
            if (user[i] == model[i]) continue
            if (!lightWordingChange(user[i], model[i])) return false
            edits++
            if (edits > MAX_WORDING_EDITS) return false
        }
        return true
    }

    /** Lower case, punctuation dropped. "Here's" and "Heres" both become "here is". */
    private fun wordingTokens(line: String): List<String> =
        line.lowercase()
            .replace(Regex("[^a-z0-9']+"), " ")
            .replace("'", "")
            .trim()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .flatMap { if (it == "heres") listOf("here", "is") else listOf(it) }

    /** Agreement or plural fix, or a one- or two-character typo. Not a different word. */
    private fun lightWordingChange(a: String, b: String): Boolean {
        if (a == b) return true
        if (AGREEMENT.any { a in it && b in it }) return true
        if (a + "s" == b || b + "s" == a || a + "es" == b || b + "es" == a) return true
        val limit = if (minOf(a.length, b.length) <= 4) 1 else 2
        return levenshteinAtMost(a, b, limit)
    }

    private fun levenshteinAtMost(a: String, b: String, limit: Int): Boolean {
        if (kotlin.math.abs(a.length - b.length) > limit) return false
        val prev = IntArray(b.length + 1) { it }
        val cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            var rowMin = cur[0]
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (cur[j] < rowMin) rowMin = cur[j]
            }
            if (rowMin > limit) return false
            for (j in 0..b.length) prev[j] = cur[j]
        }
        return prev[b.length] <= limit
    }

    private val QUOTE_PAIRS = mapOf('"' to '"', '\u201C' to '\u201D', '\'' to '\'')

    private fun stripWrappingQuotes(input: String, text: String): String {
        if (text.length < 2) return text
        val close = QUOTE_PAIRS[text.first()] ?: return text
        if (text.last() != close) return text
        val inputTrim = input.trim()
        if (inputTrim.isNotEmpty() && inputTrim.first() == text.first()) return text
        val inner = text.substring(1, text.length - 1)
        // A quote character inside means the quotes are part of the content, not a wrapper.
        if (inner.contains(text.first()) && text.first() == close) return text
        return inner.trim()
    }
}
