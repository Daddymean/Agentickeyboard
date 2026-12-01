package io.github.daddymean.agentickeyboard.util

import io.github.daddymean.agentickeyboard.util.KeystrokeTrail.Event
import io.github.daddymean.agentickeyboard.util.KeystrokeTrail.Kind.BACKSPACE
import io.github.daddymean.agentickeyboard.util.KeystrokeTrail.Kind.TAP
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** LAB-015 slice 2: pure feature math (spec "Feature extraction math"). */
class ProsodyExtractorTest {

    @After
    fun tearDown() = KeystrokeTrail.clear()

    private fun taps(vararg t: Long) = t.map { Event(it, TAP) }

    @Test
    fun `iki mean median p90 over taps and the commit gap`() {
        // gaps: 100, 200, 300, then 400 to the commit
        val f = ProsodyExtractor.extract(taps(1000, 1100, 1300, 1600), commitElapsedMs = 2000, previousCommitElapsedMs = null)!!
        assertEquals(4, f.nIntervals)
        assertEquals(250.0, f.ikiMeanMs, 1e-9)
        assertEquals(300.0, f.ikiMedianMs, 1e-9) // sorted[n/2]
        assertEquals(300.0, f.ikiP90Ms, 1e-9) // sorted[floor(0.9*3)] = sorted[2]
        assertEquals(50_000.0, f.ikiM2, 1e-9)
        assertEquals(1000L, f.durationMs)
        assertEquals(-1L, f.pauseBeforeMs)
        assertEquals(4, f.ikiBinCounts.sum())
    }

    @Test
    fun `intervals are clamped to 20 to 2000 ms`() {
        val f = ProsodyExtractor.extract(taps(0, 5, 30_005), commitElapsedMs = 30_010, previousCommitElapsedMs = null)!!
        // 5 → 20, 30000 → 2000, 5 → 20
        assertEquals((20.0 + 2000.0 + 20.0) / 3, f.ikiMeanMs, 1e-9)
        assertEquals(1, f.ikiBinCounts[15])
    }

    @Test
    fun `burst and hesitation shares use the default thresholds then relative ones`() {
        val events = taps(0, 100, 600, 700) // 100, 500, 100, then 100 to commit
        val d = ProsodyExtractor.extract(events, 800, null)!!
        assertEquals(0.75, d.burstShare, 1e-9) // < 120
        assertEquals(0.25, d.hesitateShare, 1e-9) // > 400
        // A slow typist's baseline (mean 300 ms): burst < 180, hesitate > 600.
        val r = ProsodyExtractor.extract(events, 800, null, profileWordCount = 40, profileIkiMeanMs = 300.0)!!
        assertEquals(0.75, r.burstShare, 1e-9)
        assertEquals(0.0, r.hesitateShare, 1e-9)
        // Under 40 words the thresholds stay absolute.
        assertEquals(d, ProsodyExtractor.extract(events, 800, null, profileWordCount = 39, profileIkiMeanMs = 300.0))
    }

    @Test
    fun `backspaces are counted and timed, never anything else`() {
        val events = listOf(Event(0, TAP), Event(150, TAP), Event(400, BACKSPACE), Event(600, TAP))
        val f = ProsodyExtractor.extract(events, 900, null)!!
        assertEquals(1, f.backspaces)
        assertEquals(500L, f.lastCorrectionMs)
        assertEquals(4, f.nIntervals) // the correction is part of the rhythm
        assertEquals(-1L, ProsodyExtractor.extract(taps(0, 100), 200, null)!!.lastCorrectionMs)
    }

    @Test
    fun `pause before the word is clamped, and a long idle is unknown`() {
        assertEquals(500L, ProsodyExtractor.extract(taps(1500), 1600, 1000)!!.pauseBeforeMs)
        assertEquals(30L, ProsodyExtractor.extract(taps(1005), 1100, 1000)!!.pauseBeforeMs)
        assertEquals(-1L, ProsodyExtractor.extract(taps(30_000), 30_100, 1000)!!.pauseBeforeMs)
        // Measured from the first TAP, not a leading backspace.
        val lead = listOf(Event(1200, BACKSPACE), Event(1400, TAP))
        assertEquals(400L, ProsodyExtractor.extract(lead, 1500, 1000)!!.pauseBeforeMs)
    }

    @Test
    fun `empty and backspace-only trails give null, one tap plus commit is enough`() {
        assertNull(ProsodyExtractor.extract(emptyList(), 100, null))
        assertNull(ProsodyExtractor.extract(listOf(Event(0, BACKSPACE), Event(50, BACKSPACE)), 100, null))
        assertEquals(1, ProsodyExtractor.extract(taps(0), 100, null)!!.nIntervals)
    }

    @Test
    fun `features carry no character data from a deleted string`() {
        // The user typed "secrex", deleted "x", typed "t". The extractor only ever sees
        // timestamps, so no form of the deleted text can appear in its output.
        val deleted = "x"
        val events = listOf(0L, 90, 180, 270, 360, 450).map { Event(it, TAP) } +
            Event(700, BACKSPACE) + Event(900, TAP)
        val f = ProsodyExtractor.extract(events, 1100, 0)!!
        val rendered = f.toString()
        assertFalse(rendered.contains("secre"))
        assertFalse(Regex("[a-zA-Z]=$deleted\\b|'$deleted'|\"$deleted\"").containsMatchIn(rendered))
        // Every field is numeric or a list of counts.
        ProsodyFeatures::class.java.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }.forEach {
            val t = it.type
            assert(t.isPrimitive || t == java.util.List::class.java) { "${it.name} is ${t.name}" }
            assert(t != String::class.java && t != Char::class.javaPrimitiveType && t != CharSequence::class.java)
        }
        // Same for the in-memory event.
        Event::class.java.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }.forEach {
            assert(it.type != String::class.java && it.type != Char::class.javaPrimitiveType) { it.name }
        }
    }

    @Test
    fun `trail caps at 48 events by dropping from the front`() {
        KeystrokeTrail.clear()
        for (i in 0 until 60) KeystrokeTrail.record(TAP, i.toLong())
        val snap = KeystrokeTrail.snapshot()
        assertEquals(48, snap.size)
        assertEquals(12L, snap.first().tElapsedMs)
        assertEquals(59L, snap.last().tElapsedMs)
    }
}
