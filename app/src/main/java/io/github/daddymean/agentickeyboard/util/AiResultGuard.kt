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
     * quote, or with "Here is the plan:") is never trimmed away.
     */
    fun clean(input: String, raw: String?): String? {
        var text = raw ?: return null
        text = stripThinking(text) ?: return null
        text = text.trim()
        text = stripFence(text)
        text = stripPreamble(input, text)
        text = stripWrappingQuotes(input, text)
        return text.trim().takeIf { it.isNotEmpty() }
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

    private val PREAMBLE_LINE = Regex(
        "^(?:(?:sure|okay|ok|certainly|of course|absolutely)[,!.]?\\s+)?" +
            "(?:here(?:'s| is| are)|below is|i(?:'ve| have)\\s+(?:corrected|fixed|proofread|rewritten|revised))" +
            "[^\\n]{0,100}:\\s*$",
        RegexOption.IGNORE_CASE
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
        val lines = out.lines()
        val first = lines.first().trim()
        if (first.isNotEmpty() && PREAMBLE_LINE.matches(first) && !inputFirst.equals(first, ignoreCase = true)) {
            out = lines.drop(1).joinToString("\n").trim()
        }

        // A label glued to the front of the answer ("Corrected text: ...").
        val label = LABEL_PREFIX.find(out)
        if (label != null && !LABEL_PREFIX.containsMatchIn(input.trimStart())) {
            out = out.substring(label.range.last + 1).trim()
        }
        return out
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
