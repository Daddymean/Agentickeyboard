package io.github.daddymean.agentickeyboard.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProofreadChunksTest {

    private val sentence = "This is a perfectly ordinary sentence of about sixty characters."

    private fun draft(n: Int) = (1..n).joinToString(" ") { "$sentence $it." }

    @Test
    fun `short text is one chunk`() {
        val text = draft(5)
        assertTrue(text.length <= ProofreadChunks.SPLIT_ABOVE_CHARS)
        assertEquals(listOf(ProofreadWindow.Span(0, text.length)), ProofreadChunks.split(text))
    }

    @Test
    fun `long text is cut at sentence edges into chunks near the target`() {
        val text = draft(16)
        val spans = ProofreadChunks.split(text)
        assertTrue(spans.size >= 3)
        for (span in spans) {
            val chunk = span.of(text)
            assertTrue("chunk of ${chunk.length}", chunk.length <= ProofreadChunks.TARGET_CHARS + 80)
            assertTrue(chunk.endsWith("."))
            assertEquals(chunk.trim(), chunk)
        }
    }

    @Test
    fun `chunks are in order, do not overlap and cover every word`() {
        val text = draft(16)
        val spans = ProofreadChunks.split(text)
        for (k in 1 until spans.size) assertTrue(spans[k - 1].end <= spans[k].start)
        assertEquals(text.split(Regex("\\s+")), spans.flatMap { it.of(text).split(Regex("\\s+")) })
    }

    @Test
    fun `joining unchanged chunks gives the text back`() {
        val text = draft(16)
        val spans = ProofreadChunks.split(text)
        assertEquals(text, ProofreadChunks.join(text, spans, spans.map { it.of(text) }))
    }

    @Test
    fun `joining puts each answer in its place and keeps the spacing between chunks`() {
        val text = draft(16) + "\n\n" + draft(8)
        val spans = ProofreadChunks.split(text)
        val fixed = ProofreadChunks.join(text, spans, spans.map { "[" + it.of(text) + "]\n" })
        assertEquals(spans.size, fixed.count { it == '[' })
        assertTrue(fixed.contains("\n\n"))
    }

    @Test
    fun `a long run without sentence edges is cut at spaces`() {
        val text = (1..200).joinToString(" ") { "word$it" }
        val spans = ProofreadChunks.split(text)
        assertTrue(spans.size > 2)
        assertTrue(spans.all { it.end - it.start <= ProofreadChunks.TARGET_CHARS + 20 })
        assertEquals(text.split(" "), spans.flatMap { it.of(text).split(" ") })
    }

    @Test
    fun `text with no spaces at all is still cut`() {
        val text = "x".repeat(1_000)
        val spans = ProofreadChunks.split(text)
        assertTrue(spans.size >= 3)
        assertEquals(text.length, spans.sumOf { it.end - it.start })
    }

    @Test
    fun `a short last chunk is joined to the one before`() {
        val text = draft(9) + " Ok."
        val spans = ProofreadChunks.split(text)
        assertTrue(spans.last().of(text).length >= 40 || spans.size == 1)
        assertTrue(spans.last().of(text).endsWith("Ok."))
    }
}
