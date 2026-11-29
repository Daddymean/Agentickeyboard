package io.github.daddymean.agentickeyboard.util

import io.github.daddymean.agentickeyboard.db.ProsodyProfile
import io.github.daddymean.agentickeyboard.db.WordProsody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Test

/** LAB-015 slice 1: bin edges and the comma histogram codec. */
class ProsodyHistogramTest {
    @Test
    fun `iki bins follow the documented edges`() {
        assertEquals(0, ProsodyExtractor.ikiBin(0.0))
        assertEquals(0, ProsodyExtractor.ikiBin(39.9))
        assertEquals(1, ProsodyExtractor.ikiBin(40.0))
        assertEquals(6, ProsodyExtractor.ikiBin(180.0))
        assertEquals(14, ProsodyExtractor.ikiBin(1999.0))
        assertEquals(15, ProsodyExtractor.ikiBin(2000.0))
        assertEquals(15, ProsodyExtractor.ikiBin(99_999.0))
    }

    @Test
    fun `pause bins follow the documented edges`() {
        assertEquals(0, ProsodyExtractor.pauseBin(30.0))
        assertEquals(3, ProsodyExtractor.pauseBin(300.0))
        assertEquals(14, ProsodyExtractor.pauseBin(19_999.0))
        assertEquals(15, ProsodyExtractor.pauseBin(20_000.0))
    }

    @Test
    fun `histogram codec round-trips and rejects junk`() {
        val bins = IntArray(16) { it * 3 }
        assertArrayEquals(bins, ProsodyExtractor.decodeHistogram(ProsodyExtractor.encodeHistogram(bins)))
        assertArrayEquals(IntArray(16), ProsodyExtractor.decodeHistogram("1,2,3"))
        assertArrayEquals(IntArray(16), ProsodyExtractor.decodeHistogram(""))
    }

    @Test
    fun `saturating add stops at Int MAX_VALUE`() {
        val bins = IntArray(16).also { it[2] = Int.MAX_VALUE - 1 }
        ProsodyExtractor.addSaturating(bins, 2, 5)
        assertEquals(Int.MAX_VALUE, bins[2])
    }

    @Test
    fun `welford matches the two-pass variance`() {
        val xs = listOf(120.0, 80.0, 200.0, 150.0)
        var mean = 0.0; var m2 = 0.0
        xs.forEachIndexed { i, x -> ProsodyExtractor.welford(mean, m2, (i + 1).toLong(), x).let { mean = it.first; m2 = it.second } }
        val avg = xs.average()
        assertEquals(avg, mean, 1e-9)
        assertEquals(xs.sumOf { (it - avg) * (it - avg) }, m2, 1e-9)
    }

    @Test
    fun `combineWelford merges two groups`() {
        val (mean, m2, n) = ProsodyExtractor.combineWelford(100.0, 0.0, 1, 200.0, 0.0, 1)
        assertEquals(2L, n)
        assertEquals(150.0, mean, 1e-9)
        assertEquals(5000.0, m2, 1e-9)
    }

    @Test
    fun `rebuild baseline from remaining rows omits dropped words and is null when empty`() {
        val kept = WordProsody(
            word = "world", sampleCount = 1, ikiMeanMs = 180.0, ikiM2 = 0.0,
            ikiMedianEmaMs = 180.0, pauseBeforeEmaMs = 300.0, burstShareEma = 0.5,
            hesitateShareEma = 0.0, backspacesPerWordEma = 0.0, lastCorrectionEmaMs = -1.0,
            updatedAt = 2,
        )
        val profile = ProsodyProfile.rebuild(listOf(kept), now = 3)!!
        assertEquals(1, profile.wordCount)
        assertEquals(180.0, profile.ikiMeanMs, 1e-9)
        assertEquals(0, ProsodyExtractor.decodeHistogram(profile.ikiHistogram)[ProsodyExtractor.ikiBin(100.0)])
        assertEquals(1, ProsodyExtractor.decodeHistogram(profile.ikiHistogram)[ProsodyExtractor.ikiBin(180.0)])
        assertEquals(3L, profile.updatedAt)
        assertNull(ProsodyProfile.rebuild(emptyList(), now = 3))
    }
}
