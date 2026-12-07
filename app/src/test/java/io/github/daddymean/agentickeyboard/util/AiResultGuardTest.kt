package io.github.daddymean.agentickeyboard.util

import io.github.daddymean.agentickeyboard.util.AiResultGuard.LengthExpectation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Result guards for model output: thinking, preamble, fences, quotes and cut-off answers. */
class AiResultGuardTest {

    private val draft = "I recieve the mesage yesterday and replyed to it"
    private val fixed = "I received the message yesterday and replied to it"

    // --- length rule ---

    @Test
    fun `a result under seventy percent of the input is cut off`() {
        val input = "a".repeat(100)
        assertTrue(AiResultGuard.isCutOff(input, "a".repeat(69)))
        assertFalse(AiResultGuard.isCutOff(input, "a".repeat(70)))
        assertFalse(AiResultGuard.isCutOff(input, "a".repeat(120)))
    }

    @Test
    fun `tiny inputs skip the length rule`() {
        assertFalse(AiResultGuard.isCutOff("ok then", "ok"))
        assertFalse(AiResultGuard.isCutOff("", ""))
    }

    @Test
    fun `vet rejects a truncated proofread and keeps a full one`() {
        assertNull(AiResultGuard.vet(draft, "I received the message"))
        assertEquals(fixed, AiResultGuard.vet(draft, fixed))
    }

    @Test
    fun `a shortening request may shrink but never to nothing`() {
        val short = "Got the message, replied."
        assertEquals(short, AiResultGuard.vet(draft, short, LengthExpectation.MAY_SHRINK))
        assertNull(AiResultGuard.vet(draft, "   ", LengthExpectation.MAY_SHRINK))
        assertNull(AiResultGuard.vet(draft, null, LengthExpectation.MAY_SHRINK))
    }

    @Test
    fun `rewrite expectation follows the requested tone`() {
        assertEquals(LengthExpectation.MAY_SHRINK, AiResultGuard.expectationForRewrite("the same message, noticeably shorter and tighter"))
        assertEquals(LengthExpectation.MAY_SHRINK, AiResultGuard.expectationForRewrite("Firmer"))
        assertEquals(LengthExpectation.KEEP, AiResultGuard.expectationForRewrite("Professional"))
        assertEquals(LengthExpectation.KEEP, AiResultGuard.expectationForRewrite("Warmer"))
        assertEquals(LengthExpectation.KEEP, AiResultGuard.expectationForRewrite("make it longer"))
    }

    // --- thinking ---

    @Test
    fun `a thinking block is removed`() {
        assertEquals(fixed, AiResultGuard.clean(draft, "<think>The user wants spelling fixed.\nLet me see.</think>\n$fixed"))
        assertEquals(fixed, AiResultGuard.clean(draft, "<Thinking>hm</Thinking>$fixed"))
        assertEquals(fixed, AiResultGuard.clean(draft, "<thought>x</thought> $fixed <reasoning>y</reasoning>"))
    }

    @Test
    fun `a closer with no opener keeps only what follows it`() {
        assertEquals(fixed, AiResultGuard.clean(draft, "still reasoning about commas</think>$fixed"))
    }

    @Test
    fun `output that stops inside the thinking leaves no answer`() {
        assertNull(AiResultGuard.clean(draft, "<think>I should fix recieve to"))
        assertNull(AiResultGuard.vet(draft, "<think>never closed"))
    }

    @Test
    fun `channel style reasoning markers are removed`() {
        assertEquals(fixed, AiResultGuard.clean(draft, "<|channel>thought\nplan it<channel|>$fixed"))
        assertNull(AiResultGuard.clean(draft, "<|channel>thought\nplan it"))
    }

    // --- preamble, fences, quotes ---

    @Test
    fun `a chat preamble line is removed`() {
        assertEquals(fixed, AiResultGuard.clean(draft, "Here is the corrected text:\n$fixed"))
        assertEquals(fixed, AiResultGuard.clean(draft, "Sure! Here's the proofread version:\n\n$fixed"))
        assertEquals(fixed, AiResultGuard.clean(draft, "Corrected text: $fixed"))
        assertEquals(fixed, AiResultGuard.clean(draft, "**Corrected:** $fixed"))
    }

    @Test
    fun `text the user wrote is never trimmed as a preamble`() {
        val own = "Here is the plan:\nBuy milk and eggs tomorrow"
        assertEquals(own, AiResultGuard.clean(own, own))
        val labelled = "Corrected text: the form is due friday"
        assertEquals(labelled, AiResultGuard.clean(labelled, labelled))
    }

    @Test
    fun `a code fence is unwrapped`() {
        assertEquals(fixed, AiResultGuard.clean(draft, "```\n$fixed\n```"))
        assertEquals(fixed, AiResultGuard.clean(draft, "```text\n$fixed\n```"))
    }

    @Test
    fun `wrapping quotes are removed unless the draft had them`() {
        assertEquals(fixed, AiResultGuard.clean(draft, "\"$fixed\""))
        assertEquals(fixed, AiResultGuard.clean(draft, "\u201C$fixed\u201D"))
        val quoted = "\"I recieve the mesage\" she said to me"
        assertEquals("\"I received the message\" she said to me", AiResultGuard.clean(quoted, "\"I received the message\" she said to me"))
        val wholeQuoted = "\"the mesage is lat\""
        assertEquals("\"the message is late\"", AiResultGuard.clean(wholeQuoted, "\"the message is late\""))
    }

    @Test
    fun `an answer with quotes inside is left alone`() {
        val text = "\"Yes,\" he said, \"I will.\""
        assertEquals(text, AiResultGuard.clean("yes he said i will", text))
    }

    @Test
    fun `blank and null become null`() {
        assertNull(AiResultGuard.clean(draft, null))
        assertNull(AiResultGuard.clean(draft, "  \n "))
        assertNull(AiResultGuard.clean(draft, "Here is the corrected text:"))
    }

    @Test
    fun `preamble is stripped before the length rule runs`() {
        // Preamble inflates the length; once removed the real answer is cut off.
        assertNull(AiResultGuard.vet(draft, "Here is the corrected text:\nI received it"))
    }
}
