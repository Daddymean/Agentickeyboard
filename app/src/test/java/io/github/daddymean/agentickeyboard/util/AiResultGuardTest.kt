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
    fun `a proofread correction of the users own first line is kept`() {
        // "Here is" -> "Here are" still corresponds to the line the user wrote.
        // The paragraph is long enough that dropping the line would still pass
        // the 70% length guard, so vet must keep the corrected line itself.
        val sentence = "We meet the team on monday, review the budget, and agree the next steps " +
            "before the friday deadline so nobody is surprised by a late change."
        val body = List(3) { sentence }.joinToString(" ")
        val input = "Here is the plans:\n$body"
        val corrected = "Here are the plans:\n" +
            body.replace("monday", "Monday").replace("friday", "Friday")
        assertFalse(AiResultGuard.isCutOff(input, corrected.substringAfter('\n')))
        assertEquals(corrected, AiResultGuard.vet(input, corrected))

        val typoBody = "The mesage covers the budget, the owners and the date we already agreed."
        val typoInput = "Here is the mesage:\n$typoBody"
        val typoFixed = "Here is the message:\nThe message covers the budget, the owners and the date we already agreed."
        assertEquals(typoFixed, AiResultGuard.vet(typoInput, typoFixed))

        // A missing apostrophe stops the line matching the preamble pattern, but it is still the user's line.
        val apostropheInput = "Heres the plans:\n$body"
        val apostropheFixed = "Here's the plans:\n$body"
        assertEquals(apostropheFixed, AiResultGuard.clean(apostropheInput, apostropheFixed))
    }

    @Test
    fun `model commentary is still removed when it only shares the opening words`() {
        val input = "Here is the plan:\nBuy milk and eggs tomorrow morning before the shop closes"
        val commentary = "Here is the corrected text:\n$input"
        assertEquals(input, AiResultGuard.clean(input, commentary))
    }

    @Test
    fun `rewritten heading survives every wrapper and length expectation`() {
        val body = "We will check the final draft on Monday and send the complete proposal to everyone before the afternoon meeting."
        val input = "This is the plan we have agreed:\n$body"
        val rewritten = "Here is the plan:\n$body"
        val wrapped = listOf(
            rewritten,
            "```text\n$rewritten\n```",
            "Here is the rewritten text:\n$rewritten",
            "Here is the rewritten text:\n```text\n$rewritten\n```"
        )
        assertFalse(AiResultGuard.isCutOff(input, body))
        for (expectation in LengthExpectation.entries) {
            for (raw in wrapped) {
                assertEquals(rewritten, AiResultGuard.vet(input, raw, expectation))
            }
        }
    }

    @Test
    fun `ordinary reworded headings are not narration`() {
        val input = "Our decisions:\n$fixed"
        for (heading in listOf("Here are our next steps:", "Below is the schedule:", "I've revised the plan:")) {
            val output = "$heading\n$fixed"
            assertEquals(output, AiResultGuard.clean(input, output))
        }
        assertEquals(fixed, AiResultGuard.clean(input, "Here is a shorter version:\n$fixed"))
        assertEquals(fixed, AiResultGuard.clean(input, "I've corrected the text:\n$fixed"))
    }

    @Test
    fun `a code fence is unwrapped`() {
        assertEquals(fixed, AiResultGuard.clean(draft, "```\n$fixed\n```"))
        assertEquals(fixed, AiResultGuard.clean(draft, "```text\n$fixed\n```"))
    }

    @Test
    fun `a preamble in front of a fenced answer is removed in one pass`() {
        // Cloud grammar and rewrite vet once. The fence is not at the start, so
        // it has to come off in that same pass, after the preamble is gone.
        val raw = "Here is the corrected text:\n```text\n$fixed\n```"
        assertEquals(fixed, AiResultGuard.clean(draft, raw))
        assertEquals(fixed, AiResultGuard.vet(draft, raw))
        val quoted = "Sure! Here's the proofread version:\n\n```\n\"$fixed\"\n```"
        assertEquals(fixed, AiResultGuard.clean(draft, quoted))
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

    @Test
    fun `explicit courtesy plural introductions are removed`() {
        for (intro in listOf("Sure, here are the corrections:", "Okay, below are the revised versions:", "Certainly, here are the rewritten sentences:")) {
            assertEquals(fixed, AiResultGuard.clean(draft, "$intro\n$fixed"))
            assertEquals(fixed, AiResultGuard.clean(draft, "$intro\n```text\n$fixed\n```"))
            val own = "$intro\n$fixed"
            assertEquals(own, AiResultGuard.clean(own, own))
        }
    }

    @Test
    fun `bare plural headings remain intact even with outer wrappers`() {
        val body = "Correct the totals on the first invoice and revise the shipment dates before sending both documents to the team."
        val input = "Action items:\n$body"
        for (heading in listOf("Here are the corrections:", "Below are the revised versions:", "Here are the rewritten sentences:")) {
            val output = "$heading\n$body"
            for (expectation in LengthExpectation.entries) {
                assertEquals(output, AiResultGuard.vet(input, output, expectation))
                assertEquals(output, AiResultGuard.vet(input, "Here is the rewritten text:\n```text\n$output\n```", expectation))
            }
        }
    }

    @Test
    fun `explicit first person narration with your content is removed`() {
        assertEquals(fixed, AiResultGuard.clean(draft, "I've polished your text:\n$fixed"))
        assertEquals(fixed, AiResultGuard.clean(draft, "I have condensed your sentences:\n$fixed"))
        for (heading in listOf("I have polished my text:", "I have polished the text:")) {
            val output = "$heading\n$fixed"
            assertEquals(output, AiResultGuard.clean(draft, output))
        }
    }
}
