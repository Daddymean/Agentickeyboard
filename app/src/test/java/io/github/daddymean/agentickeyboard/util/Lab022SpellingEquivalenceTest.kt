package io.github.daddymean.agentickeyboard.util

import java.io.File
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * LAB-022: the allocation cuts in LocalSpelling.predictiveSuggestions and
 * ProximitySpelling.scored must not change any answer. Compares against the
 * pre-LAB-022 code kept as LocalSpellingLegacy / ProximitySpellingLegacy, on the
 * real bundled word lists: every prefix of thousands of dictionary words and of
 * mistyped versions of them (neighbour substitution, dropped, doubled, inserted
 * or swapped letters, leading insertion), with and without tap offsets, with and
 * without proximity, with personal words, learned corrections and mixed case.
 */
class Lab022SpellingEquivalenceTest {
    private fun raw(name: String): List<String> {
        val f = listOf(File("src/main/res/raw/$name.txt"), File("app/src/main/res/raw/$name.txt")).first { it.exists() }
        return f.readLines().map { it.trim() }.filter { it.isNotEmpty() }
    }

    private val words = raw("wordlist")
    private val knownOnly = raw("spelling_known_only")
    private val extra = raw("spelling_modern") + raw("spelling_extra")
    private val now = LocalSpelling(words.take(10_000), knownOnly, extra)
    private val old = LocalSpellingLegacy(words.take(10_000), knownOnly, extra)

    private val rankedAll = (words.take(10_000) + extra).map { it.lowercase() }.filter { it.isNotEmpty() && it.all { c -> c in 'a'..'z' } }.distinct()
    private val rankMap = rankedAll.withIndex().associate { (i, w) -> w to i }
    private val proxNow = ProximitySpelling(rankedAll, WordRanks { rankMap[it] ?: -1 })
    private val proxOld = ProximitySpellingLegacy(rankedAll, WordRanksLegacy { rankMap[it] })

    private val neighbours = mapOf(
        'a' to 's', 'e' to 'r', 'i' to 'o', 'o' to 'p', 'n' to 'm', 't' to 'y', 's' to 'd', 'r' to 't', 'l' to 'k',
        'h' to 'j', 'b' to 'v', 'c' to 'x', 'g' to 'h', 'u' to 'i', 'w' to 'e', 'q' to 'w', 'z' to 'x', 'm' to 'n',
        'd' to 'f', 'f' to 'g', 'j' to 'k', 'k' to 'l', 'v' to 'b', 'x' to 'c', 'y' to 'u', 'p' to 'o'
    )
    private val random = Random(20261221)
    private val letters = "abcdefghijklmnopqrstuvwxyz"

    private fun mistype(w: String, kind: Int): String {
        if (w.length < 2) return w
        val m = random.nextInt(w.length)
        return when (kind % 7) {
            0 -> w.mapIndexed { i, c -> if (i == m) neighbours[c] ?: c else c }.joinToString("")
            1 -> w.removeRange(m, m + 1)
            2 -> w.substring(0, m) + w[m] + w.substring(m)
            3 -> if (m + 1 < w.length) w.substring(0, m) + w[m + 1] + w[m] + w.substring(m + 2) else w
            4 -> letters[random.nextInt(26)] + w
            5 -> w.substring(0, m) + letters[random.nextInt(26)] + w.substring(m)
            else -> w.drop(1)
        }
    }

    private fun taps(n: Int, mode: Int): List<TapOffset>? = when (mode) {
        0 -> null
        1 -> List(n) { TapOffset(random.nextFloat() - 0.5f, random.nextFloat() - 0.5f) }
        else -> List(n + 1) { TapOffset(0.3f, 0.1f) } // wrong length: ignored
    }

    private fun caseOf(s: String, mode: Int): String = when (mode) {
        1 -> s.replaceFirstChar { it.uppercase() }
        2 -> s.uppercase()
        else -> s
    }

    @Test
    fun predictiveSuggestions_matchThePreLab022Code() {
        val personalSets = listOf(
            emptyList(),
            words.take(150),
            words.take(150) + listOf("Teh", "Keith", "becuase", "hello", "i"),
            listOf("dont", "its", "were", "im", "cant")
        )
        val learnedOptions = listOf(null, "the", "their", "Their")
        val bases = ArrayList<String>()
        val pool = (words + extra).filter { it.length in 2..14 && it.all { c -> c in 'a'..'z' } }
        for (k in 0 until 3000) {
            val w = pool[(k * 7919) % pool.size]
            bases.add(w)
            bases.add(mistype(w, k))
        }
        bases.addAll(listOf("dont", "its", "were", "im", "teh", "i", "a", "lol", "hello", "Hello", "ABC", "don't", "b2b", ""))
        var compared = 0
        var nonEmpty = 0
        var proximityChanged = 0
        for ((bi, base) in bases.withIndex()) {
            for (len in 0..base.length) {
                val prefixRaw = base.substring(0, len)
                val prefix = caseOf(prefixRaw, bi % 5 % 3)
                val personal = personalSets[bi % personalSets.size]
                val learned = learnedOptions[(bi / 3) % learnedOptions.size]
                val t = taps(prefix.length, bi % 3)
                for (prox in listOf(false, true)) {
                    for (limit in listOf(3, 1, 5)) {
                        val a = old.predictiveSuggestions(prefix, personal, learned, limit, prox, t)
                        val b = now.predictiveSuggestions(prefix, personal, learned, limit, prox, t)
                        assertEquals("prefix '$prefix' personal#${bi % personalSets.size} learned=$learned prox=$prox limit=$limit", a, b)
                        compared++
                        if (b.isNotEmpty()) nonEmpty++
                    }
                }
                if (old.predictiveSuggestions(prefix, personal, learned, 3, true, t) != old.predictiveSuggestions(prefix, personal, learned, 3, false, t)) proximityChanged++
            }
        }
        println("LAB-022EQ predictiveSuggestions: $compared comparisons identical; $nonEmpty returned suggestions; $proximityChanged prefixes where proximity changed the old strip")
        assertTrue(compared > 10_000)
    }

    @Test
    fun proximityScoring_matchesThePreLab022Code() {
        val pool = rankedAll.filter { it.length in 2..16 }
        var compared = 0
        var withCandidates = 0
        fun check(token: String, t: List<TapOffset?>?, limit: Int) {
            // The two Scored classes are distinct types, so compare word, cost and score as text.
            val a = proxOld.scored(token, t, limit).map { it.toString() }
            val b = proxNow.scored(token, t, limit).map { it.toString() }
            assertEquals("token '$token' taps=$t limit=$limit", a, b)
            assertEquals(proxOld.corrections(token, t, limit), proxNow.corrections(token, t, limit))
            compared++
            if (b.isNotEmpty()) withCandidates++
        }
        for (k in 0 until 4000) {
            val w = pool[(k * 104729) % pool.size]
            val typo = mistype(w, k)
            for (len in 1..typo.length) {
                val p = typo.substring(0, len)
                for (limit in listOf(3, 2, 8, 50)) {
                    check(p, null, limit)
                    check(p, List(p.length) { TapOffset(random.nextFloat() - 0.5f, random.nextFloat() - 0.5f) }, limit)
                }
            }
            for (len in 1..w.length) check(w.substring(0, len), if (k % 2 == 0) null else taps(len, 2), 3)
        }
        for (token in listOf("a", "zz", "teh", "helo", "occured", "untill", "thier", "aaaaaaaaaaaaaaaaaaaaaaaa", "qwertyuiopasdfghjklzxcvb", "don't", "Teh", "naïve", "xhello", "ello")) {
            for (limit in listOf(0, 1, 3, 100)) check(token, null, limit)
        }
        // Auto-fix uses scored through LocalSpelling.
        for (k in 0 until 3000) {
            val typo = mistype(pool[(k * 31) % pool.size], k + 1)
            assertEquals(old.autoFixCandidate(typo), now.autoFixCandidate(typo))
            assertEquals(old.suggestions(typo), now.suggestions(typo))
        }
        println("LAB-022EQ ProximitySpelling.scored: $compared comparisons identical; $withCandidates returned candidates; 3000 auto-fix and suggestions calls identical")
        assertTrue(compared > 10_000)
    }
}
