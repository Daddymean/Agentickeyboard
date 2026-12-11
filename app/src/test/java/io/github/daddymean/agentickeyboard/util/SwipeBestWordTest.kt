package io.github.daddymean.agentickeyboard.util

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import kotlin.random.Random

/** LAB-018: the live preview's [SwipeToTypeEngine.getBestSwipeWord] is always the head of the ranked list. */
class SwipeBestWordTest {

    @After
    fun reset() = SwipeToTypeEngine.loadDictionary(emptyList())

    private fun pathFor(word: String, rnd: Random, jitter: Float): List<SwipePoint> =
        word.mapNotNull { SwipeToTypeEngine.keyCenters[it] }
            .map { SwipePoint(it.x + (rnd.nextFloat() - 0.5f) * jitter, it.y + (rnd.nextFloat() - 0.5f) * jitter) }

    @Test
    fun `best word equals the first ranked match, with and without a vocabulary`() {
        val words = File("src/main/res/raw/wordlist.txt").takeIf { it.exists() }?.readLines()
            ?: File("app/src/main/res/raw/wordlist.txt").readLines()
        SwipeToTypeEngine.loadDictionary(words)
        val rnd = Random(11)
        val pool = words.filter { it.length in 3..10 && it.all { c -> c in 'a'..'z' } }
        // Personal words: some also in the base list (ranked at the user's position), some not.
        val vocab = listOf("Hello", "keith", "zzyzx", "agentic", "THE", "o'clock", "x1") + pool.take(40)
        repeat(400) {
            val path = pathFor(pool[rnd.nextInt(pool.size)], rnd, 0.5f)
            if (path.size < 2) return@repeat
            for (v in listOf(emptyList(), vocab)) {
                assertEquals(SwipeToTypeEngine.getSwipeWordMatches(path, v).firstOrNull(), SwipeToTypeEngine.getBestSwipeWord(path, v))
            }
        }
    }

    @Test
    fun `an empty path, a single point and a path nothing matches`() {
        SwipeToTypeEngine.loadDictionary(listOf("the", "and", "you"))
        assertNull(SwipeToTypeEngine.getBestSwipeWord(emptyList()))
        assertEquals(emptyList<String>(), SwipeToTypeEngine.getSwipeWordMatches(emptyList()))
        val single = listOf(SwipePoint(0.5f, 0.5f))
        assertEquals(SwipeToTypeEngine.getSwipeWordMatches(single).firstOrNull(), SwipeToTypeEngine.getBestSwipeWord(single))
        // Far from every key: no word passes the start/end gate.
        val away = listOf(SwipePoint(40f, 40f), SwipePoint(41f, 41f))
        assertEquals(emptyList<String>(), SwipeToTypeEngine.getSwipeWordMatches(away))
        assertNull(SwipeToTypeEngine.getBestSwipeWord(away))
    }

    @Test
    fun `the fallback dictionary decodes when none is loaded`() {
        SwipeToTypeEngine.loadDictionary(emptyList())
        val path = listOf("hello").flatMap { w -> w.mapNotNull { SwipeToTypeEngine.keyCenters[it] } }
        assertEquals("hello", SwipeToTypeEngine.getBestSwipeWord(path))
        assertEquals("hello", SwipeToTypeEngine.getSwipeWordMatches(path).first())
    }
}
