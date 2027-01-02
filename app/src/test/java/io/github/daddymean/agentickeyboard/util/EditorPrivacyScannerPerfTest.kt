package io.github.daddymean.agentickeyboard.util

import org.junit.Assert.assertTrue
import org.junit.Test

/** Measures the scanners directly (inputs at or below the 512-char cap, plus raw scanner on long input). */
class EditorPrivacyScannerPerfTest {
    private fun bench(name: String, n: Int, block: () -> Unit) {
        repeat(20) { block() }
        var worst = 0L
        var total = 0L
        repeat(n) {
            val t0 = System.nanoTime()
            block()
            val elapsed = System.nanoTime() - t0
            total += elapsed
            if (elapsed > worst) worst = elapsed
        }
        val us = total / 1000.0 / n
        println("SCAN " + name + " avg=" + String.format("%.1f", us) + "us max=" +
            String.format("%.1f", worst / 1000.0) + "us")
        assertTrue(name + " took " + (worst / 1_000_000.0) + " ms (limit 50 ms)", worst < 50_000_000L)
    }

    @Test
    fun scannerTimings() {
        val d512 = "1".repeat(512)
        val d8k = "1".repeat(8000)
        bench("classify 512 digits", 200) { EditorPrivacy.isSensitiveEditor(1, 0, listOf(d512)) }
        bench("classify 512 digits + total due", 200) { EditorPrivacy.isSensitiveEditor(1, 0, listOf("total due " + "1".repeat(500))) }
        bench("classify 512 spaced letters", 200) { EditorPrivacy.isSensitiveEditor(1, 0, listOf("a ".repeat(256))) }
        bench("currency scan 8000 digits", 200) { EditorPrivacy.containsCurrencyAmount(d8k) }
        bench("currency scan '$ ' x4000", 200) { EditorPrivacy.containsCurrencyAmount("$ ".repeat(4000)) }
        bench("currency scan 'usd' + 8000 spaces", 200) { EditorPrivacy.containsCurrencyAmount("usd" + " ".repeat(8000)) }
        bench("currency scan '1.' x4000", 200) { EditorPrivacy.containsCurrencyAmount("1.".repeat(4000)) }
        bench("currency scan 100000 digits", 20) { EditorPrivacy.containsCurrencyAmount("1".repeat(100000)) }
        bench("classify 512 uppercase", 200) { EditorPrivacy.isSensitiveEditor(1, 0, listOf("A".repeat(512))) }
        bench("classify 512 roman numerals", 200) { EditorPrivacy.isSensitiveEditor(1, 0, listOf("Ⅷ".repeat(512))) }
        bench("classify 512 symbols", 200) { EditorPrivacy.isSensitiveEditor(1, 0, listOf("①".repeat(512))) }
        bench("split 100000 uppercase", 20) { EditorPrivacy.insertWordBoundaries("A".repeat(100000) + "a") }
        bench("split 100000 letter-digit", 20) { EditorPrivacy.insertWordBoundaries("a1".repeat(50000)) }
        bench("normalize 8000 zwsp", 200) { EditorPrivacy.stripInvisibleFormatChars("\u200b".repeat(8000)) }
    }
}
