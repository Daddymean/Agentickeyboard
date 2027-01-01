package io.github.daddymean.agentickeyboard.util

import org.junit.Test

/** Measures the scanners directly (inputs at or below the 512-char cap, plus raw scanner on long input). */
class EditorPrivacyScannerPerfTest {
    private fun bench(name: String, n: Int, block: () -> Unit) {
        repeat(200) { block() }
        val t0 = System.nanoTime()
        repeat(n) { block() }
        val us = (System.nanoTime() - t0) / 1000.0 / n
        println("SCAN " + name + " avg=" + String.format("%.1f", us) + "us")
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
        bench("normalize 8000 zwsp", 200) { EditorPrivacy.stripInvisibleFormatChars("\u200b".repeat(8000)) }
    }
}
