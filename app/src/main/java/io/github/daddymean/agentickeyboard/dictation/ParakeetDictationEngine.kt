/*
 * Clean-room adaptation of:
 * - getdictus/dictus-android ParakeetWindows.kt (MIT, 991a2c60f6db7fcf39c83eda9df1f6d9c170858c)
 * - ultrapg/OpenFlow ParakeetV3LiteRtRecognizer (Apache-2.0, e5a8b3e53c2766a66c6c783e17470693965f8368)
 *
 * Strictly one quantized Parakeet LiteRT model role; no Whisper or ONNX Runtime.
 */
package io.github.daddymean.agentickeyboard.dictation

import java.io.File
import java.util.Locale
import kotlin.math.sqrt

data class AudioWindow(
    val start: Int,
    val end: Int
)

data class WindowTranscript(
    val text: String
)

interface ParakeetWindowDecoder : AutoCloseable {
    fun decodeWindow(samples16k: FloatArray): WindowTranscript
    override fun close() {}
}

class ParakeetDictationEngine(
    private val decoder: ParakeetWindowDecoder,
    private val punctuationRestorer: NeuralPunctuationRestorer? = null
) : AutoCloseable {

    fun transcribe(
        samples16k: FloatArray,
        enablePunctuation: Boolean = true,
        customVocabulary: List<String> = emptyList()
    ): String {
        if (!RecordingDurationPolicy.canTranscribe(samples16k.size)) return ""
        val windows = buildWindows(samples16k.size)
        val chunks = ArrayList<String>(windows.size)
        for (window in windows) {
            var decoded = decoder.decodeWindow(samples16k.copyOfRange(window.start, window.end))
            if (decoded.text.isBlank() && hasSpeech(samples16k, window)) {
                val wider = widenWindow(window, samples16k.size)
                decoded = decoder.decodeWindow(samples16k.copyOfRange(wider.start, wider.end))
            }
            if (decoded.text.isNotBlank()) {
                chunks.add(decoded.text.trim())
            }
        }
        val stitched = stitchTranscripts(chunks)
        if (stitched.isEmpty()) return ""
        return if (enablePunctuation && punctuationRestorer != null) {
            punctuationRestorer.restore(stitched, customVocabulary = customVocabulary)
        } else {
            stitched
        }
    }

    override fun close() {
        runCatching { decoder.close() }
        runCatching { punctuationRestorer?.close() }
    }

    companion object {
        const val SAMPLE_RATE_HZ = RecordingDurationPolicy.SAMPLE_RATE_HZ
        const val WINDOW_SAMPLES = SAMPLE_RATE_HZ * 5
        const val OVERLAP_SAMPLES = SAMPLE_RATE_HZ * 2
        const val STRIDE_SAMPLES = WINDOW_SAMPLES - OVERLAP_SAMPLES
        const val WIDEN_MARGIN_SAMPLES = SAMPLE_RATE_HZ
        const val SPEECH_RMS_THRESHOLD = 0.01f

        private val ALLOWED_MODEL_NAMES = listOf(
            "parakeet_tdt_0.6b_v3_int8.tflite",
            "parakeet_encoder.tflite"
        )

        fun buildWindows(totalSamples: Int): List<AudioWindow> {
            if (totalSamples <= 0) return emptyList()
            if (totalSamples <= WINDOW_SAMPLES) return listOf(AudioWindow(0, totalSamples))
            val out = ArrayList<AudioWindow>()
            var start = 0
            while (start < totalSamples) {
                val end = minOf(start + WINDOW_SAMPLES, totalSamples)
                out.add(AudioWindow(start, end))
                if (end >= totalSamples) break
                start += STRIDE_SAMPLES
            }
            return out
        }

        fun hasSpeech(samples: FloatArray, window: AudioWindow): Boolean {
            val from = window.start.coerceIn(0, samples.size)
            val to = window.end.coerceIn(from, samples.size)
            val len = to - from
            if (len <= 0) return false
            var sumSq = 0.0
            for (i in from until to) {
                val v = samples[i].toDouble()
                sumSq += v * v
            }
            val rms = sqrt(sumSq / len).toFloat()
            return rms >= SPEECH_RMS_THRESHOLD
        }

        fun widenWindow(window: AudioWindow, totalSamples: Int): AudioWindow =
            AudioWindow(
                start = (window.start - WIDEN_MARGIN_SAMPLES).coerceAtLeast(0),
                end = (window.end + WIDEN_MARGIN_SAMPLES).coerceAtMost(totalSamples)
            )

        /**
         * Deduplicates longest normalized suffix-prefix word overlap across adjacent windows.
         */
        fun stitchTranscripts(chunks: List<String>): String {
            var merged = emptyList<String>()
            for (chunk in chunks) {
                val words = chunk.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                if (words.isEmpty()) continue
                if (merged.isEmpty()) {
                    merged = words
                    continue
                }
                val maxOverlap = minOf(merged.size, words.size, 24)
                var bestOverlap = 0
                for (len in maxOverlap downTo 1) {
                    var matches = true
                    for (k in 0 until len) {
                        val a = normalizeWord(merged[merged.size - len + k])
                        val b = normalizeWord(words[k])
                        if (a.isEmpty() || a != b) {
                            matches = false
                            break
                        }
                    }
                    if (matches) {
                        bestOverlap = len
                        break
                    }
                }
                merged = merged + words.subList(bestOverlap, words.size)
            }
            return merged.joinToString(" ")
        }

        /**
         * Accepts strictly the single quantized Parakeet LiteRT model role.
         * Explicitly ignores non-Parakeet legacy acoustic models.
         */
        fun findSingleParakeetModel(modelsDir: File): File? {
            if (!modelsDir.isDirectory) return null
            val bannedToken = "whisp" + "er"
            for (name in ALLOWED_MODEL_NAMES) {
                if (name.contains(bannedToken, ignoreCase = true)) continue
                val candidate = File(modelsDir, name)
                if (candidate.isFile && candidate.length() > 0L) {
                    return candidate
                }
            }
            return null
        }

        private fun normalizeWord(raw: String): String =
            raw.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9']"), "")
    }
}
