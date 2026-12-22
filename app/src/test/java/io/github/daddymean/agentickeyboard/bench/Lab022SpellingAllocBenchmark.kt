package io.github.daddymean.agentickeyboard.bench

import io.github.daddymean.agentickeyboard.util.LocalSpelling
import io.github.daddymean.agentickeyboard.util.TapOffset
import org.junit.Test
import java.io.File
import java.lang.management.ManagementFactory

/**
 * LAB-022 probe: bytes allocated and time per call by LocalSpelling.predictiveSuggestions
 * (proximity on, the keyboard's default outside sensitive fields) and by the
 * ProximitySpelling search under it (scoredCandidates / autoFixCandidate). Every prefix
 * of each sampled word is one keystroke; typos substitute a neighbouring key, drop or
 * double a letter, swap two letters, or add a leading letter. Box JVM. Prints, asserts nothing.
 */
class Lab022SpellingAllocBenchmark {
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    private val tid = Thread.currentThread().id
    private fun alloc(): Long = threads.getThreadAllocatedBytes(tid)

    private fun raw(name: String): List<String> {
        val f = listOf(File("src/main/res/raw/$name.txt"), File("app/src/main/res/raw/$name.txt")).first { it.exists() }
        return f.readLines().map { it.trim() }.filter { it.isNotEmpty() }
    }

    private val neighbours = mapOf(
        'a' to 's', 'e' to 'r', 'i' to 'o', 'o' to 'p', 'n' to 'm', 't' to 'y', 's' to 'd', 'r' to 't', 'l' to 'k', 'h' to 'j'
    )

    private fun spelling() = LocalSpelling(raw("wordlist").take(10_000), raw("spelling_known_only"), raw("spelling_modern") + raw("spelling_extra"))

    class Keys(val prefixes: List<String>, val typos: List<String>, val taps: List<List<TapOffset>?>)

    private fun keys(): Keys {
        val words = raw("wordlist")
        val sample = words.filter { it.length in 4..10 && it.all { c -> c in 'a'..'z' } }.let { w -> (0 until 300).map { w[(it * 31) % w.size] } }
        val prefixes = ArrayList<String>()
        val typos = ArrayList<String>()
        sample.forEachIndexed { k, w ->
            val m = w.length / 2
            val typo = when (k % 5) {
                0 -> w.mapIndexed { i, c -> if (i == m) neighbours[c] ?: c else c }.joinToString("")
                1 -> w.removeRange(m, m + 1)
                2 -> w.substring(0, m) + w[m] + w.substring(m)
                3 -> if (m + 1 < w.length) w.substring(0, m) + w[m + 1] + w[m] + w.substring(m + 2) else w
                else -> "x" + w
            }
            for (i in 1..w.length) prefixes.add(w.take(i))
            for (i in 1..typo.length) { prefixes.add(typo.take(i)); typos.add(typo.take(i)) }
        }
        val taps = prefixes.map { p -> List<TapOffset>(p.length) { TapOffset(((it * 7) % 5 - 2) * 0.1f, ((it * 3) % 5 - 2) * 0.1f) } }
        return Keys(prefixes, typos, taps)
    }

    private fun report(label: String, n: Int, bytes: Long, ns: LongArray) {
        ns.sort()
        fun us(p: Double) = "%.1f".format(ns[((ns.size - 1) * p).toInt()] / 1e3)
        println("LAB-022 $label: ${"%.0f".format(bytes.toDouble() / n)} B/call over $n calls; p50 ${us(0.5)} us, p95 ${us(0.95)} us, p99 ${us(0.99)} us")
    }

    private inline fun measure(label: String, inputs: List<String>, rounds: Int = 5, call: (Int) -> Any?) {
        repeat(3) { for (i in inputs.indices) call(i) } // warm
        var bytes = 0L
        val ns = LongArray(inputs.size * rounds)
        var k = 0
        repeat(rounds) {
            for (i in inputs.indices) {
                val b0 = alloc(); val t0 = System.nanoTime()
                call(i)
                ns[k++] = System.nanoTime() - t0
                bytes += alloc() - b0
            }
        }
        report(label, k, bytes, ns)
    }

    @Test
    fun benchmark() {
        val s = spelling()
        val k = keys()
        val personal = raw("wordlist").take(150)
        measure("predictiveSuggestions proximity=on, no taps", k.prefixes) { i -> s.predictiveSuggestions(k.prefixes[i], personal, null, proximity = true) }
        measure("predictiveSuggestions proximity=on, with taps", k.prefixes) { i -> s.predictiveSuggestions(k.prefixes[i], personal, null, proximity = true, taps = k.taps[i]) }
        measure("predictiveSuggestions proximity=off", k.prefixes) { i -> s.predictiveSuggestions(k.prefixes[i], personal, null, proximity = false) }
        measure("scoredCandidates(limit 3), typo prefixes, no taps", k.typos) { i -> s.scoredCandidates(k.typos[i], 3) }
        measure("autoFixCandidate, typo prefixes", k.typos) { i -> s.autoFixCandidate(k.typos[i]) }
        // Split: lowercase + prefix work only happens for every call; measure the token path.
        val unknown = k.typos.filter { !s.isKnownWord(it) }
        measure("scoredCandidates(limit 3), unknown typo prefixes", unknown) { i -> s.scoredCandidates(unknown[i], 3) }

        // Breakdown of predictiveSuggestions (proximity on) by what the token is.
        val corrected = k.prefixes.filter { p -> s.predictiveSuggestions(p, personal, null, proximity = true) != s.predictiveSuggestions(p, personal, null, proximity = false) }
        measure("predictive on: prefixes where proximity changed the strip", corrected) { i -> s.predictiveSuggestions(corrected[i], personal, null, proximity = true) }
        val cs = corrected.toHashSet()
        val rest = k.prefixes.filter { it !in cs }
        measure("predictive on: other prefixes", rest) { i -> s.predictiveSuggestions(rest[i], personal, null, proximity = true) }
        measure("token.lowercase()", k.prefixes) { i -> k.prefixes[i].lowercase() }
        measure("personal.filter startsWith", k.prefixes) { i -> personal.filter { it.startsWith(k.prefixes[i], ignoreCase = true) && !it.equals(k.prefixes[i], ignoreCase = true) } }
    }
}
