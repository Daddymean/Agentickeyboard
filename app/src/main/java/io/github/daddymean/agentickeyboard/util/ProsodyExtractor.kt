package io.github.daddymean.agentickeyboard.util

/**
 * LAB-015 keystroke prosody: pure math shared by capture, storage, tone and playback.
 * No Android, no Room.
 *
 * Histogram bins (16 each, the last bin is open-ended):
 * - IKI ms: 0–40, 40–60, 60–80, 80–100, 100–130, 130–160, 160–200, 200–250,
 *   250–320, 320–400, 400–520, 520–700, 700–1000, 1000–1400, 1400–2000, ≥2000
 * - Pause-before-word ms: 0–80, 80–150, 150–250, 250–400, 400–600, 600–900,
 *   900–1300, 1300–1800, 1800–2500, 2500–3500, 3500–5000, 5000–7000,
 *   7000–10000, 10000–15000, 15000–20000, ≥20000
 *
 * Histograms are stored as 16 comma-separated integers.
 */
object ProsodyExtractor {
    const val BINS = 16

    /** Lower edges of the IKI bins; bin i covers [edge(i), edge(i+1)). */
    val IKI_BIN_EDGES = longArrayOf(0, 40, 60, 80, 100, 130, 160, 200, 250, 320, 400, 520, 700, 1000, 1400, 2000)
    val PAUSE_BIN_EDGES = longArrayOf(0, 80, 150, 250, 400, 600, 900, 1300, 1800, 2500, 3500, 5000, 7000, 10000, 15000, 20000)

    /** Upper bound used when sampling inside the open-ended last bin. */
    const val IKI_LAST_BIN_TOP = 2000L
    const val PAUSE_LAST_BIN_TOP = 20000L

    const val IKI_MIN_MS = 20L
    const val IKI_MAX_MS = 2000L
    const val PAUSE_MIN_MS = 30L
    const val PAUSE_MAX_MS = 8000L
    const val PAUSE_DROP_MS = 20_000L

    /** EMA weight, α = 2 / (12 + 1). */
    const val EMA_ALPHA = 2.0 / 13.0

    fun ikiBin(ms: Double): Int = bin(IKI_BIN_EDGES, ms)
    fun pauseBin(ms: Double): Int = bin(PAUSE_BIN_EDGES, ms)

    private fun bin(edges: LongArray, ms: Double): Int {
        var i = edges.size - 1
        while (i > 0 && ms < edges[i]) i--
        return i
    }

    fun emptyHistogram(): String = IntArray(BINS).joinToString(",")

    /** Parses a stored histogram; anything malformed reads as all zeros. */
    fun decodeHistogram(encoded: String): IntArray {
        val parts = encoded.split(',')
        if (parts.size != BINS) return IntArray(BINS)
        return IntArray(BINS) { i -> parts[i].trim().toIntOrNull()?.coerceAtLeast(0) ?: 0 }
    }

    fun encodeHistogram(bins: IntArray): String = bins.joinToString(",")

    /** Adds [counts] into [bins]; a bin that would overflow stays at Int.MAX_VALUE. */
    fun addSaturating(bins: IntArray, index: Int, by: Int = 1) {
        val sum = bins[index].toLong() + by
        bins[index] = if (sum > Int.MAX_VALUE) Int.MAX_VALUE else sum.toInt()
    }

    fun ema(previous: Double, x: Double, first: Boolean): Double =
        if (first) x else previous + EMA_ALPHA * (x - previous)

    /** One Welford step. Returns (newMean, newM2) for the (count)th observation. */
    fun welford(mean: Double, m2: Double, count: Long, x: Double): Pair<Double, Double> {
        val delta = x - mean
        val newMean = mean + delta / count
        return newMean to (m2 + delta * (x - newMean))
    }

    /** Combines two Welford groups. Either side may be empty (n == 0). */
    fun combineWelford(
        meanA: Double, m2A: Double, nA: Long,
        meanB: Double, m2B: Double, nB: Long,
    ): Triple<Double, Double, Long> {
        if (nA <= 0) return Triple(meanB, m2B, nB)
        if (nB <= 0) return Triple(meanA, m2A, nA)
        val n = nA + nB
        val delta = meanB - meanA
        val mean = (nA * meanA + nB * meanB) / n
        val m2 = m2A + m2B + delta * delta * nA * nB / n
        return Triple(mean, m2, n)
    }

    const val DEFAULT_BURST_MS = 120.0
    const val DEFAULT_HESITATE_MS = 400.0
    /** Words in the baseline before burst / hesitate thresholds become relative. */
    const val RELATIVE_THRESHOLD_WORDS = 40

    /**
     * Features for one typed word, or null when there is nothing to learn (no events,
     * or no TAP at all). The interval series covers every consecutive pair of events,
     * TAP or BACKSPACE, plus the gap from the last event to [commitElapsedMs]: a
     * correction is part of the rhythm. [previousCommitElapsedMs] is the previous word
     * commit in this editor session, or null.
     *
     * [events] carry timestamps and kinds only; there is nothing else to extract from.
     */
    fun extract(
        events: List<KeystrokeTrail.Event>,
        commitElapsedMs: Long,
        previousCommitElapsedMs: Long?,
        profileWordCount: Int = 0,
        profileIkiMeanMs: Double = 0.0,
    ): ProsodyFeatures? {
        if (events.isEmpty()) return null
        val firstTap = events.firstOrNull { it.kind == KeystrokeTrail.Kind.TAP } ?: return null
        val iki = DoubleArray(events.size)
        for (i in 1 until events.size) iki[i - 1] = clampIki(events[i].tElapsedMs - events[i - 1].tElapsedMs)
        iki[events.size - 1] = clampIki(commitElapsedMs - events.last().tElapsedMs)
        val n = iki.size
        val mean = iki.average()
        val sorted = iki.sortedArray()
        val median = sorted[n / 2]
        val p90 = sorted[kotlin.math.floor(0.9 * (n - 1)).toInt()]
        val m2 = iki.sumOf { (it - mean) * (it - mean) }
        val relative = profileWordCount >= RELATIVE_THRESHOLD_WORDS && profileIkiMeanMs > 0
        val burstMs = if (relative) maxOf(80.0, 0.6 * profileIkiMeanMs) else DEFAULT_BURST_MS
        val hesitateMs = if (relative) maxOf(300.0, 2.0 * profileIkiMeanMs) else DEFAULT_HESITATE_MS
        val bins = IntArray(BINS)
        iki.forEach { bins[ikiBin(it)]++ }
        val backspaces = events.count { it.kind == KeystrokeTrail.Kind.BACKSPACE }
        val lastBackspace = events.lastOrNull { it.kind == KeystrokeTrail.Kind.BACKSPACE }
        val pause = previousCommitElapsedMs?.let { prev ->
            val raw = firstTap.tElapsedMs - prev
            when {
                raw > PAUSE_DROP_MS -> -1L // idle editor, not a think before the word
                raw < PAUSE_MIN_MS -> PAUSE_MIN_MS
                else -> raw
            }
        } ?: -1L
        return ProsodyFeatures(
            ikiMeanMs = mean,
            ikiMedianMs = median,
            ikiP90Ms = p90,
            ikiM2 = m2,
            nIntervals = n,
            burstShare = iki.count { it < burstMs }.toDouble() / n,
            hesitateShare = iki.count { it > hesitateMs }.toDouble() / n,
            pauseBeforeMs = pause,
            backspaces = backspaces,
            lastCorrectionMs = lastBackspace?.let { (commitElapsedMs - it.tElapsedMs).coerceAtLeast(0) } ?: -1L,
            durationMs = (commitElapsedMs - events.first().tElapsedMs).coerceAtLeast(0),
            ikiBinCounts = bins.toList(),
        )
    }

    private fun clampIki(ms: Long): Double = ms.coerceIn(IKI_MIN_MS, IKI_MAX_MS).toDouble()
}
