package io.github.daddymean.agentickeyboard.util

/**
 * Picks how much of the draft the as-you-type proofread has to send to the model.
 *
 * A local model's time grows with the text it is given (Gemma 4 E2B on the box CPU:
 * about 0.35 s plus 9 ms per character, and a long input comes back cut off), so
 * re-checking the whole draft after every pause is the biggest cost of the check.
 * Once a draft has been checked and came back clean, only the sentences that changed
 * since then need another look.
 *
 * Pure Kotlin: no state, no logging, nothing leaves the call. The caller keeps the
 * last clean text in memory only, and drops it whenever any proofread gate closes.
 */
object ProofreadWindow {

    /** A window shorter than this (after trimming) is widened to the sentence before it. */
    const val MIN_WINDOW_CHARS = 20

    /** A window this share of the draft or more is not worth the difference: check it all. */
    private const val WHOLE_SHARE = 0.85

    /** The part of a draft to check: [start] until [end]. [isWhole] when it is the draft itself. */
    data class Span(val start: Int, val end: Int) {
        fun of(text: String): String = text.substring(start, end)
        fun isWhole(text: String): Boolean = start == 0 && end == text.length
    }

    /**
     * What to check in [text], given [clean], the last draft a check found nothing to
     * fix in (null when there is none). Returns:
     * - the whole draft when there is no [clean] text, or the change is most of it;
     * - the changed sentences, widened to sentence edges, otherwise;
     * - null when nothing but spacing changed, so there is nothing to ask.
     */
    fun plan(clean: String?, text: String): Span? {
        val whole = Span(0, text.length)
        if (clean == null) return whole
        if (text == clean) return null

        var prefix = 0
        val shortest = minOf(clean.length, text.length)
        while (prefix < shortest && clean[prefix] == text[prefix]) prefix++
        var suffix = 0
        while (suffix < shortest - prefix &&
            clean[clean.length - 1 - suffix] == text[text.length - 1 - suffix]
        ) suffix++
        val changedEnd = text.length - suffix
        // Only spaces or line breaks were added or removed: no words changed.
        if ((prefix until changedEnd).all { text[it].isWhitespace() } &&
            (prefix until clean.length - suffix).all { clean[it].isWhitespace() }
        ) {
            return null
        }

        var start = sentenceStart(text, prefix)
        var end = sentenceEnd(text, maxOf(changedEnd, start))
        // Spacing only: after trimming there is nothing in the window.
        val trimmed = trim(text, start, end)
        if (trimmed.start >= trimmed.end) {
            return if (text.isBlank()) whole else null
        }
        start = trimmed.start
        end = trimmed.end
        // A fragment is too little to judge: take the sentence before it as well.
        while (end - start < MIN_WINDOW_CHARS && start > 0) {
            var before = start
            while (before > 0 && text[before - 1].isWhitespace()) before--
            start = if (before == 0) 0 else sentenceStart(text, before - 1)
        }
        while (start < end && text[start].isWhitespace()) start++
        if (end - start >= text.length * WHOLE_SHARE) return whole
        return Span(start, end)
    }

    /** [text] with [span] replaced by [corrected]. A whole-draft span is the corrected text itself. */
    fun stitch(text: String, span: Span, corrected: String): String =
        if (span.isWhole(text)) corrected
        else text.substring(0, span.start) + corrected.trim() + text.substring(span.end)

    private fun isTerminator(c: Char) = c == '.' || c == '!' || c == '?'

    /** Index where the sentence holding [index] begins: after the last '. ', '! ', '? ' or newline before it. */
    private fun sentenceStart(text: String, index: Int): Int {
        var j = minOf(index, text.length) - 1
        while (j >= 0) {
            val c = text[j]
            val boundary = c == '\n' ||
                (isTerminator(c) && j + 1 < text.length && text[j + 1].isWhitespace())
            if (boundary) {
                var s = j + 1
                while (s < index && text[s].isWhitespace()) s++
                return s
            }
            j--
        }
        return 0
    }

    /** Index just after the sentence that ends at or after [from]. */
    private fun sentenceEnd(text: String, from: Int): Int {
        var k = maxOf(from - 1, 0)
        while (k < text.length) {
            val c = text[k]
            if (c == '\n') return maxOf(k, from)
            if (isTerminator(c) && (k + 1 == text.length || text[k + 1].isWhitespace())) return k + 1
            k++
        }
        return text.length
    }

    private fun trim(text: String, start: Int, end: Int): Span {
        var s = start
        var e = end
        while (s < e && text[s].isWhitespace()) s++
        while (e > s && text[e - 1].isWhitespace()) e--
        return Span(s, e)
    }
}
