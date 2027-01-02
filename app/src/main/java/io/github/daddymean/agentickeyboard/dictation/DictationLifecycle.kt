/*
 * Clean-room adaptation of getdictus/dictus-android (MIT License).
 * Upstream: https://github.com/getdictus/dictus-android
 * Commit: 991a2c60f6db7fcf39c83eda9df1f6d9c170858c
 * Strictly core/ and service/ offline dictation lifecycle; nothing from whisper/.
 */
package io.github.daddymean.agentickeyboard.dictation

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

enum class DictationSource {
    KEYBOARD,
    VOICE_IME,
    COMPANION_APP
}

sealed interface DictationState {
    data object Idle : DictationState

    data class Recording(
        val source: DictationSource,
        val elapsedMs: Long = 0L,
        val energy: List<Float> = emptyList()
    ) : DictationState

    data object Transcribing : DictationState
}

object DictationStartGuard {
    fun canStartNewDictation(state: DictationState, startPending: Boolean = false): Boolean =
        when (state) {
            DictationState.Idle -> !startPending
            is DictationState.Recording, DictationState.Transcribing -> false
        }
}

object RecordingDurationPolicy {
    const val SAMPLE_RATE_HZ = 16_000
    const val MINIMUM_DURATION_MS = 500
    const val MINIMUM_SAMPLE_COUNT = SAMPLE_RATE_HZ * MINIMUM_DURATION_MS / 1_000
    const val MAX_DURATION_MS = 120_000
    const val MAX_SAMPLE_COUNT = SAMPLE_RATE_HZ * (MAX_DURATION_MS / 1_000)

    fun canTranscribe(sampleCount: Int): Boolean = sampleCount >= MINIMUM_SAMPLE_COUNT
}

object DictationCallGuard {
    enum class CallDecision {
        TRANSCRIBE_CAPTURED,
        DISCARD_TOO_SHORT,
        LET_TRANSCRIPTION_FINISH,
        NOTHING_TO_STOP
    }

    /**
     * Any AudioManager mode > MODE_NORMAL (0) indicates ringing, carrier call, VoIP, or screening.
     */
    fun isCallMode(audioMode: Int): Boolean = audioMode > 0

    fun decideOnIncomingCall(state: DictationState, capturedSamples: Int): CallDecision =
        when (state) {
            is DictationState.Recording -> {
                if (RecordingDurationPolicy.canTranscribe(capturedSamples)) {
                    CallDecision.TRANSCRIBE_CAPTURED
                } else {
                    CallDecision.DISCARD_TOO_SHORT
                }
            }

            DictationState.Transcribing -> CallDecision.LET_TRANSCRIPTION_FINISH
            DictationState.Idle -> CallDecision.NOTHING_TO_STOP
        }
}

/**
 * Thread-safe rolling 30-bar peak + RMS waveform energy tracker.
 */
class WaveformEnergy {
    private val bins = ArrayDeque<Float>(BAR_COUNT)

    fun push(samples: FloatArray, count: Int = samples.size) {
        if (count <= 0) return
        val buckets = makeBuckets(samples, count)
        synchronized(this) {
            buckets.forEach { bins.addLast(it) }
            while (bins.size > BAR_COUNT) bins.removeFirst()
        }
    }

    fun snapshot(): List<Float> {
        val source = synchronized(this) { bins.toList() }
        return enhanceContrast(resample(source, BAR_COUNT))
    }

    fun reset() {
        synchronized(this) { bins.clear() }
    }

    companion object {
        const val BAR_COUNT = 30
        const val PEAK_WEIGHT = 0.65f
        const val RMS_WEIGHT = 6.5f

        fun bucketCount(sampleCount: Int): Int = (sampleCount / 160).coerceIn(3, 6)

        fun makeBuckets(samples: FloatArray, count: Int = samples.size): List<Float> {
            val safeCount = count.coerceAtMost(samples.size)
            if (safeCount <= 0) return emptyList()
            val bucketSize = (safeCount / bucketCount(safeCount)).coerceAtLeast(1)
            val out = ArrayList<Float>(6)
            var start = 0
            while (start < safeCount) {
                val end = minOf(start + bucketSize, safeCount)
                var sumSquares = 0f
                var peak = 0f
                for (i in start until end) {
                    val mag = abs(samples[i])
                    sumSquares += mag * mag
                    if (mag > peak) peak = mag
                }
                val rms = sqrt(sumSquares / (end - start))
                out.add((peak * PEAK_WEIGHT + rms * RMS_WEIGHT).coerceIn(0f, 1f))
                start = end
            }
            return out
        }

        fun resample(source: List<Float>, targetCount: Int): List<Float> {
            if (targetCount <= 0) return emptyList()
            if (source.isEmpty()) return List(targetCount) { 0f }
            if (source.size == targetCount) return source.map { it.coerceIn(0f, 1f) }
            return List(targetCount) { idx ->
                val pos = idx.toFloat() / (targetCount - 1).coerceAtLeast(1)
                val scaled = pos * (source.size - 1)
                val lower = scaled.toInt()
                val upper = minOf(lower + 1, source.size - 1)
                val frac = scaled - lower
                (source[lower] * (1f - frac) + source[upper] * frac).coerceIn(0f, 1f)
            }
        }

        fun enhanceContrast(values: List<Float>): List<Float> {
            if (values.isEmpty()) return emptyList()
            return values.map { raw ->
                val clamped = raw.coerceIn(0f, 1f)
                clamped.pow(1.25f).coerceIn(0f, 1f)
            }
        }
    }
}
