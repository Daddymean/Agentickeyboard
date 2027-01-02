/*
 * Clean-room adaptation of ultrapg/OpenFlow PunctuationRestorer (Apache-2.0).
 * Upstream: https://github.com/ultrapg/OpenFlow
 * Commit: e5a8b3e53c2766a66c6c783e17470693965f8368
 * Non-generative token-classification interface only; zero ONNX Runtime dependency.
 */
package io.github.daddymean.agentickeyboard.dictation

import java.util.Locale

enum class PunctLabel(val suffix: String) {
    NONE(""),
    PERIOD("."),
    COMMA(","),
    QUESTION("?"),
    HYPHEN("-"),
    COLON(":")
}

interface WordPunctuationClassifier : AutoCloseable {
    fun classifyWords(cleanWords: List<String>): List<PunctLabel>
    override fun close() {}
}

/**
 * Restores punctuation and reconciles mid-sentence casing without adding, removing,
 * or rewording lexical tokens (0% hallucination invariant).
 */
class NeuralPunctuationRestorer(
    private val classifier: WordPunctuationClassifier? = null
) : AutoCloseable {

    fun restore(text: String, customVocabulary: List<String> = emptyList()): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""

        val rawTokens = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (rawTokens.isEmpty()) return ""

        val vocabByLower = customVocabulary
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .associateBy { it.lowercase(Locale.ROOT) }

        val parsed = rawTokens.map { parseToken(it) }
        if (classifier == null) {
            return parsed.joinToString(" ") { token ->
                val cased = vocabByLower[token.core.lowercase(Locale.ROOT)] ?: token.core
                "${token.leadingWrap}$cased${token.trailingPunct}${token.trailingWrap}"
            }
        }

        val cleanWords = parsed.map { it.core }
        val labels = predictWindowed(cleanWords)

        val out = ArrayList<String>(parsed.size)
        var capitalizeNext = true
        var prevHadSentenceEnd = false

        for (i in parsed.indices) {
            val token = parsed[i]
            val originalCore = token.core
            val lower = originalCore.lowercase(Locale.ROOT)
            val vocabMatch = vocabByLower[lower]
            val label = labels[i]

            val adjustedCore = when {
                vocabMatch != null -> vocabMatch
                shouldPreserveExactCasing(originalCore) -> originalCore
                capitalizeNext -> capitalizeFirst(originalCore)
                prevHadSentenceEnd && lower in ALWAYS_LOWERCASE_CONTINUATION_WORDS -> lower
                else -> originalCore
            }

            val suffix = label.suffix
            out.add("${token.leadingWrap}$adjustedCore$suffix${token.trailingWrap}")

            val endsSentence = label == PunctLabel.PERIOD || label == PunctLabel.QUESTION
            val removedFalsePeriod = token.trailingPunct.contains('.') &&
                (label == PunctLabel.NONE || label == PunctLabel.COMMA)
            capitalizeNext = endsSentence
            prevHadSentenceEnd = removedFalsePeriod
        }
        return out.joinToString(" ")
    }

    private fun predictWindowed(cleanWords: List<String>): List<PunctLabel> {
        val n = cleanWords.size
        if (n == 0) return emptyList()
        val result = MutableList(n) { PunctLabel.NONE }
        var start = 0
        while (start < n) {
            val end = minOf(n, start + MAX_WINDOW_WORDS)
            val window = cleanWords.subList(start, end)
            val predicted = classifier?.classifyWords(window).orEmpty()
            val commitStart = if (start == 0) 0 else WINDOW_OVERLAP_WORDS / 2
            for (localIdx in commitStart until window.size) {
                result[start + localIdx] = predicted.getOrElse(localIdx) { PunctLabel.NONE }
            }
            if (end >= n) break
            val nextStart = end - WINDOW_OVERLAP_WORDS
            start = maxOf(start + 1, nextStart)
        }
        return result
    }

    private fun parseToken(raw: String): ParsedWord {
        var left = 0
        var right = raw.length
        while (left < right && raw[left] in LEADING_WRAP_CHARS) left++
        while (right > left && raw[right - 1] in TRAILING_WRAP_CHARS) right--
        val punctEnd = right
        while (right > left && raw[right - 1] in TRAILING_PUNCT_CHARS) right--
        return ParsedWord(
            leadingWrap = raw.substring(0, left),
            core = raw.substring(left, right),
            trailingPunct = raw.substring(right, punctEnd),
            trailingWrap = raw.substring(punctEnd)
        )
    }

    private fun shouldPreserveExactCasing(word: String): Boolean {
        if (word.isEmpty()) return false
        if (word == "I" || word.startsWith("I'")) return true
        val upperCount = word.count { it.isUpperCase() }
        val lowerCount = word.count { it.isLowerCase() }
        // Preserve acronyms (e.g. BLE, NPU) and mixed-case identifiers (e.g. LiteRT, iOS).
        if (upperCount >= 2) return true
        if (upperCount >= 1 && lowerCount >= 1 && word.indexOfFirst { it.isUpperCase() } > 0) return true
        return false
    }

    private fun capitalizeFirst(word: String): String {
        if (word.isEmpty()) return word
        return word.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
        }
    }

    override fun close() {
        runCatching { classifier?.close() }
    }

    private data class ParsedWord(
        val leadingWrap: String,
        val core: String,
        val trailingPunct: String,
        val trailingWrap: String
    )

    companion object {
        const val MAX_WINDOW_WORDS = 96
        const val WINDOW_OVERLAP_WORDS = 16

        private val TRAILING_PUNCT_CHARS = setOf('.', ',', '?', '!', ';', ':', '-')
        private val LEADING_WRAP_CHARS = setOf('"', '\'', '“', '„', '«', '»', '(', '[')
        private val TRAILING_WRAP_CHARS = setOf('"', '\'', '”', '«', '»', ')', ']')

        private val ALWAYS_LOWERCASE_CONTINUATION_WORDS = setOf(
            "and", "or", "but", "so", "because", "although", "though", "while", "if",
            "when", "where", "which", "that", "who", "whom", "whose", "whether", "unless",
            "until", "since", "as", "than", "to", "of", "in", "on", "at", "by", "for",
            "with", "from", "into", "onto", "upon", "about", "above", "below", "under",
            "over", "between", "among", "through", "during", "before", "after", "without",
            "within", "along", "around", "against", "the", "a", "an", "this", "these",
            "those", "my", "your", "his", "her", "its", "our", "their", "is", "are",
            "was", "were", "be", "been", "being", "have", "has", "had", "do", "does",
            "did", "will", "would", "shall", "should", "can", "could", "may", "might",
            "must", "not", "also", "just", "only", "very", "too", "then", "he", "she",
            "it", "we", "they", "you", "me", "him", "us", "them", "like"
        )
    }
}
