package io.github.daddymean.agentickeyboard.util

/**
 * LAB-015 keystroke prosody: compact timing features for one committed, typed word.
 *
 * Every field is computed from event timestamps only. There is no character, key
 * identity, or deleted-text field, by design: rhythm is stored next to a learned
 * word, never as a keystream. Times are `SystemClock.elapsedRealtime` milliseconds.
 */
data class ProsodyFeatures(
    val ikiMeanMs: Double,
    val ikiMedianMs: Double,
    val ikiP90Ms: Double,
    /** Sum of squared deviations of this word's intervals (seeds Welford). */
    val ikiM2: Double,
    val nIntervals: Int,
    val burstShare: Double,
    val hesitateShare: Double,
    /** Pause from the previous commit to the first key of this word, or -1 if unknown. */
    val pauseBeforeMs: Long,
    /** Number of real user backspaces while typing the word. Counts only, never letters. */
    val backspaces: Int,
    /** Time from the last backspace to the commit, or -1 if there was none. */
    val lastCorrectionMs: Long,
    /** First event to commit. */
    val durationMs: Long,
    /** This word's intervals binned with [ProsodyExtractor.IKI_BIN_EDGES] (16 counts). */
    val ikiBinCounts: List<Int>,
)
