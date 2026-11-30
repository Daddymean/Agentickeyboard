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
}
