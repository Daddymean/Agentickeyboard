package io.github.daddymean.agentickeyboard.util

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * LAB-017: pins what [LocalSpelling] and [SwipeToTypeEngine] answer for a fixed, seeded set of
 * inputs over the real word lists, so replacing their internal word-to-rank maps cannot change a
 * single answer. The golden file was produced by the code as it was before LAB-017
 * (`LAB017_WRITE_GOLDEN=1` rewrites it; do that only for a deliberate behaviour change).
 */
class DictionaryGoldenTest {

    private fun raw(name: String): List<String> {
        val f = listOf(File("src/main/res/raw/$name.txt"), File("app/src/main/res/raw/$name.txt")).first { it.exists() }
        return f.readLines().map { it.trim() }.filter { it.isNotEmpty() }
    }

    private val golden = listOf(File("src/test/resources/lab017/golden.txt"), File("app/src/test/resources/lab017/golden.txt"))
        .let { c -> c.firstOrNull { it.exists() } ?: c.first { it.parentFile.exists() } }

    @After
    fun reset() = SwipeToTypeEngine.loadDictionary(emptyList())

    private fun lines(): List<String> {
        val words = raw("wordlist")
        val extra = raw("spelling_modern") + raw("spelling_extra")
        val spelling = LocalSpelling(words.take(10_000), raw("spelling_known_only"), extra)
        val rnd = Random(2026)
        val pool = (words.take(3_000) + extra.take(3_000)).filter { it.length in 3..12 && it.all { c -> c in 'a'..'z' } }
        val inputs = ArrayList<String>()
        repeat(1_500) {
            val w = pool[rnd.nextInt(pool.size)]
            inputs += w
            inputs += w.take(1 + rnd.nextInt(w.length))                                   // a prefix
            val i = rnd.nextInt(w.length - 1)
            inputs += w.removeRange(i, i + 1)                                              // a dropped letter
            inputs += w.substring(0, i) + w[i + 1] + w[i] + w.substring(i + 2)             // a swap
            inputs += w.substring(0, i) + ('a' + rnd.nextInt(26)) + w.substring(i + 1)     // a wrong letter
            inputs += w.substring(0, i) + w[i] + w.substring(i)                            // a doubled letter
        }
        inputs += listOf("teh", "dont", "were", "its", "i", "recieve", "thw", "speelng", "Hello", "WORLD", "xq", "zzzzzz")
        val out = ArrayList<String>()
        for (t in inputs) {
            out += "s|$t|" + spelling.suggestions(t, 3).joinToString(",")
            out += "p1|$t|" + spelling.predictiveSuggestions(t, listOf("hello", "keith"), "learned", 3, proximity = true).joinToString(",")
            out += "p0|$t|" + spelling.predictiveSuggestions(t, emptyList(), null, 3, proximity = false).joinToString(",")
            out += "a|$t|" + spelling.autoFixCandidate(t.lowercase())
            out += "k|$t|" + spelling.isKnownWord(t)
        }
        SwipeToTypeEngine.loadDictionary(words)
        val vocab = listOf("keith", "birnbaum", "agentic", "hello", "zzyzx")
        repeat(300) {
            val w = pool[rnd.nextInt(pool.size)].take(9)
            val path = w.mapNotNull { SwipeToTypeEngine.keyCenters[it] }
                .map { SwipePoint(it.x + (rnd.nextFloat() - 0.5f) * 0.4f, it.y + (rnd.nextFloat() - 0.5f) * 0.4f) }
            if (path.size >= 2) {
                out += "w|$w|" + SwipeToTypeEngine.getSwipeWordMatches(path, vocab).take(6).joinToString(",")
                out += "v|$w|" + SwipeToTypeEngine.getSwipeWordMatches(path).take(6).joinToString(",")
            }
        }
        return out
    }

    /** One short digest per 50 answers keeps the golden file small and still says which block moved. */
    private fun digests(lines: List<String>): List<String> = lines.chunked(50).mapIndexed { i, block ->
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(block.joinToString("\n").toByteArray())
        "$i " + sha.take(8).joinToString("") { "%02x".format(it) }
    }

    @Test
    fun answersMatchTheGoldenFile() {
        val now = lines()
        val digests = digests(now)
        if (System.getenv("LAB017_WRITE_GOLDEN") == "1") {
            golden.writeText(digests.joinToString("\n") + "\n")
            println("LAB-017 golden written: ${now.size} answers in ${digests.size} blocks")
            return
        }
        val expected = golden.readLines()
        assertEquals(expected.size, digests.size)
        val moved = digests.indices.filter { digests[it] != expected[it] }
        assertTrue(
            "answers changed in ${moved.size} of ${digests.size} blocks of 50; first block ${moved.firstOrNull()}: " +
                moved.firstOrNull()?.let { now.drop(it * 50).take(5) },
            moved.isEmpty()
        )
    }
}
