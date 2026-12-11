package io.github.daddymean.agentickeyboard.util

/**
 * Splits a long piece of text into short chunks for the as-you-type proofread, and
 * puts the answers back together.
 *
 * A local model's time is linear in what it is given (Gemma 4 E2B on the box CPU:
 * about 0.35 s plus 9 ms per character, measured out to 1,465 characters, where the
 * answer is not cut off). One call over a long draft is therefore one long call:
 * the native call cannot be aborted, so typing during it keeps the engine busy for
 * all of it, and Gemma's 20 s timeout is reached by a phone at half the box speed
 * at about 1,100 characters. Short chunks bound each uninterruptible call, and the
 * view model can stop between chunks.
 *
 * Pure Kotlin: no state, no logging, nothing leaves the call.
 */
object ProofreadChunks {

    /** Text up to this long is checked in one call. About 5 s of Gemma on the box. */
    const val SPLIT_ABOVE_CHARS = 600

    /** A chunk is packed up to about this long. About 3 s of Gemma on the box. */
    const val TARGET_CHARS = 300

    /** A last chunk shorter than this is joined to the one before it. */
    private const val MIN_LAST_CHARS = 40

    /** Chunks of [text] as spans (never starting or ending on a space), in order. One span when short. */
    fun split(text: String): List<ProofreadWindow.Span> {
        if (text.length <= SPLIT_ABOVE_CHARS) return listOf(ProofreadWindow.Span(0, text.length))
        val spans = ArrayList<ProofreadWindow.Span>()
        var start = 0
        var lastBoundary = -1
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val boundary = c == '\n' || ((c == '.' || c == '!' || c == '?') && (i + 1 == text.length || text[i + 1].isWhitespace()))
            if (boundary) lastBoundary = i + 1
            val length = i + 1 - start
            if (length >= TARGET_CHARS) {
                // Close at the last sentence edge in the chunk, else at the last space, else here.
                val cut = when {
                    lastBoundary > start -> lastBoundary
                    else -> lastSpace(text, start, i + 1)?.let { it } ?: (i + 1)
                }
                add(spans, text, start, cut)
                start = cut
                lastBoundary = -1
                i = cut
                continue
            }
            i++
        }
        add(spans, text, start, text.length)
        if (spans.size > 1 && spans.last().let { it.end - it.start } < MIN_LAST_CHARS) {
            val last = spans.removeAt(spans.size - 1)
            val before = spans.removeAt(spans.size - 1)
            spans += ProofreadWindow.Span(before.start, last.end)
        }
        return spans
    }

    /** [text] with each of [spans] replaced by the matching entry of [corrected]. */
    fun join(text: String, spans: List<ProofreadWindow.Span>, corrected: List<String>): String {
        require(spans.size == corrected.size)
        val out = StringBuilder()
        var at = 0
        for (k in spans.indices) {
            out.append(text, at, spans[k].start).append(corrected[k].trim())
            at = spans[k].end
        }
        return out.append(text, at, text.length).toString()
    }

    private fun lastSpace(text: String, from: Int, to: Int): Int? {
        var j = to
        while (j > from + 1) {
            if (text[j - 1].isWhitespace()) return j
            j--
        }
        return null
    }

    private fun add(spans: MutableList<ProofreadWindow.Span>, text: String, start: Int, end: Int) {
        var s = start
        var e = end
        while (s < e && text[s].isWhitespace()) s++
        while (e > s && text[e - 1].isWhitespace()) e--
        if (s < e) spans += ProofreadWindow.Span(s, e)
    }
}
