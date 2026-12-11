package io.github.daddymean.agentickeyboard.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProofreadWindowTest {

    private val one = "I recieve the mesage yesterday and replyed to it."
    private val two = "We was thinking about moving the meating to thursday."
    private val three = "Their going to bring there own snaks."

    private fun windowOf(clean: String?, text: String): String? =
        ProofreadWindow.plan(clean, text)?.of(text)

    @Test
    fun `no clean text means the whole draft`() {
        val span = ProofreadWindow.plan(null, "$one $two")!!
        assertTrue(span.isWhole("$one $two"))
    }

    @Test
    fun `an unchanged draft has nothing to ask`() {
        assertNull(ProofreadWindow.plan("$one $two", "$one $two"))
    }

    @Test
    fun `typing a new sentence after a clean one sends only the new sentence`() {
        val clean = "$one $two"
        assertEquals(three, windowOf(clean, "$clean $three"))
    }

    @Test
    fun `a sentence still being typed is checked from its start`() {
        val clean = "$one $two"
        assertEquals("$two Their going to br", windowOf(clean, "$clean Their going to br"))
        assertEquals("Their going to bring there", windowOf(clean, "$clean Their going to bring there"))
    }

    @Test
    fun `an edit in the middle sends only that sentence`() {
        val clean = "$one $two $three"
        val edited = "$one We was thinking about moving the meeting to thursday. $three"
        assertEquals("We was thinking about moving the meeting to thursday.", windowOf(clean, edited))
    }

    @Test
    fun `a new sentence on a short draft is not the whole draft`() {
        val span = ProofreadWindow.plan(one, "$one $two")!!
        assertEquals(two, span.of("$one $two"))
    }

    @Test
    fun `spacing alone has nothing to ask`() {
        assertNull(ProofreadWindow.plan("$one $two", "$one $two "))
        assertNull(ProofreadWindow.plan("$one $two", "$one  $two"))
    }

    @Test
    fun `deleting text back inside the clean draft checks the sentence it leaves`() {
        val clean = "$one $two $three"
        val shorter = "$one $two Their going to bring"
        assertEquals("Their going to bring", windowOf(clean, shorter))
    }

    @Test
    fun `a fragment is widened to the sentence before it`() {
        val clean = "$one $two"
        val span = ProofreadWindow.plan(clean, "$clean Ok")!!
        assertEquals("$two Ok", span.of("$clean Ok"))
    }

    @Test
    fun `a change that is most of the draft checks all of it`() {
        val clean = "Hello there friend."
        val text = "$clean $one $two $three"
        assertTrue(ProofreadWindow.plan(clean, text)!!.isWhole(text))
    }

    @Test
    fun `a new line is a boundary`() {
        val clean = "$one\n$two"
        assertEquals(three, windowOf(clean, "$clean\n$three"))
    }

    @Test
    fun `decimals and abbreviations inside a word do not split a sentence`() {
        val clean = "$one $two"
        val text = "$clean It costs 3.50 each and v2.1 is out"
        assertEquals("It costs 3.50 each and v2.1 is out", windowOf(clean, text))
    }

    @Test
    fun `stitching puts the corrected window back and keeps the spacing around it`() {
        val clean = "$one $two"
        val text = "$clean $three"
        val span = ProofreadWindow.plan(clean, text)!!
        val fixed = "They're going to bring their own snacks."
        assertEquals("$clean $fixed", ProofreadWindow.stitch(text, span, fixed))
        assertEquals("$clean $fixed", ProofreadWindow.stitch(text, span, "  $fixed\n"))
    }

    @Test
    fun `stitching a whole-draft span returns the corrected draft`() {
        val span = ProofreadWindow.plan(null, one)!!
        assertEquals("fixed", ProofreadWindow.stitch(one, span, "fixed"))
    }

    @Test
    fun `the window never starts or ends on a space and stays inside the draft`() {
        val clean = "$one $two"
        val samples = listOf(
            "$clean $three", "$clean $three ", "$clean   x", "$one Hi. $two", "$one $two!!", "$one", "$two $one"
        )
        for (text in samples) {
            val span = ProofreadWindow.plan(clean, text) ?: continue
            assertTrue(span.start in 0..text.length && span.end in span.start..text.length)
            if (!span.isWhole(text)) {
                val w = span.of(text)
                assertEquals(w.trim(), w)
            }
        }
    }
}
