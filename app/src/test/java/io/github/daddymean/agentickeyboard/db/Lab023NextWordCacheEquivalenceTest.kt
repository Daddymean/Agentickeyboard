package io.github.daddymean.agentickeyboard.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.learned.KeyboardLearnedData
import io.github.daddymean.agentickeyboard.learned.KeyboardStore
import io.github.daddymean.agentickeyboard.util.KeyboardSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Random

/**
 * LAB-023: KeyboardRepository.nextWords answered from NextWordCache must equal the query it
 * replaces (`dao.nextWords(word, limit).map { it.secondWord }`, the pre-LAB-023 body) after
 * every kind of write to word_bigrams: recordBigram, queued learning + flush, clearBigrams,
 * learned-data deletes of a word or a pair, clearing words, pairs, and everything.
 * Random sequences of lookups and writes, plus two databases used alternately.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Lab023NextWordCacheEquivalenceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun newDb() = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()

    private suspend fun legacy(db: AppDatabase, word: String, limit: Int) =
        db.wordBigramDao().nextWords(word, limit).map { it.secondWord }

    private val vocab = listOf("the", "quick", "brown", "fox", "jumps", "over", "lazy", "dog", "and", "then",
        "runs", "toward", "river", "see", "what", "happens", "when", "people", "type", "morning")

    @Test
    fun cachedLookupsMatchTheQueryThroughRandomWrites() = runBlocking {
        val random = Random(20261223)
        val dbA = newDb(); val dbB = newDb()
        val repoA = KeyboardRepository(dbA); val repoB = KeyboardRepository(dbB)
        val settings = KeyboardSettings(context)
        val cleanup = context.getSharedPreferences("lab023_cleanup", Context.MODE_PRIVATE)
        val dataA = KeyboardLearnedData(dbA, settings, cleanup)
        var comparisons = 0; var hits = 0; var writes = 0
        val limits = intArrayOf(1, 2, 3, 5)
        suspend fun checkAll(db: AppDatabase, repo: KeyboardRepository) {
            for (w in vocab + listOf("missing", "")) for (l in limits) {
                val expected = legacy(db, w, l)
                val actual = repo.nextWords(w, l)
                assertEquals("lookup $w/$l", expected, actual)
                // second lookup: served from the cache when nothing was written in between
                assertEquals("repeat lookup $w/$l", expected, repo.nextWords(w, l))
                comparisons += 2
                if (expected.isNotEmpty()) hits++
            }
        }
        repeat(300) { step ->
            val useB = random.nextInt(5) == 0
            val db = if (useB) dbB else dbA
            val repo = if (useB) repoB else repoA
            val a = vocab[random.nextInt(vocab.size)]; val b = vocab[random.nextInt(vocab.size)]
            when (random.nextInt(12)) {
                0, 1 -> { repo.recordBigram(a, b); writes++ }
                2 -> { repeat(1 + random.nextInt(4)) { repo.recordBigram(a, vocab[random.nextInt(vocab.size)]) }; writes++ }
                3 -> { repo.queueWordLearning(b, a to b); writes++ } // queued only: table unchanged until flush
                4 -> { repo.queueWordLearning(b, a to b); repo.flushWordLearning(); writes++ }
                5 -> { repo.flushWordLearning() }
                6 -> { if (!useB) { repo.clearBigrams(); writes++ } }
                7 -> if (!useB) {
                    val entries = dataA.entries(KeyboardStore.WORD_PAIRS, 100)
                    if (entries.isNotEmpty()) { dataA.delete(entries[random.nextInt(entries.size)]); writes++ }
                }
                8 -> if (!useB) {
                    val entries = dataA.entries(KeyboardStore.WORDS, 100)
                    if (entries.isNotEmpty()) { dataA.delete(entries[random.nextInt(entries.size)]); writes++ }
                }
                9 -> if (!useB) { dataA.clear(if (random.nextBoolean()) KeyboardStore.WORDS else KeyboardStore.WORD_PAIRS); writes++ }
                10 -> if (!useB) { dataA.clearAll(); writes++ }
                else -> { repo.queueWordLearning(null, a to b); repo.queueWordLearning(null, a to b); repo.flushWordLearning(); writes++ }
            }
            // lookups right after the operation, on both databases
            val w = vocab[random.nextInt(vocab.size)]
            val l = limits[random.nextInt(limits.size)]
            assertEquals("after op, A $w/$l", legacy(dbA, w, l), repoA.nextWords(w, l))
            assertEquals("after op, B $w/$l", legacy(dbB, w, l), repoB.nextWords(w, l))
            comparisons += 2
            if (step % 10 == 0) { checkAll(dbA, repoA); checkAll(dbB, repoB) }
            // learning inserts vocabulary; keep words present so word deletes have targets
            if (step % 25 == 0) repo.insertWords(vocab.map { UserVocabulary(it, 3, 1L) })
        }
        checkAll(dbA, repoA); checkAll(dbB, repoB)
        println("LAB-023EQ nextWords: $comparisons comparisons identical to the direct query; $writes write steps; $hits non-empty answers")
        dbA.close(); dbB.close()
    }

    @Test
    fun forgettingAWordIsSeenImmediately() = runBlocking {
        val db = newDb(); val repo = KeyboardRepository(db)
        val settings = KeyboardSettings(context)
        val data = KeyboardLearnedData(db, settings, context.getSharedPreferences("lab023_cleanup2", Context.MODE_PRIVATE))
        repo.insertWords(listOf(UserVocabulary("hello", 5, 1), UserVocabulary("world", 3, 1), UserVocabulary("keith", 9, 1)))
        repo.recordBigram("hello", "world"); repo.recordBigram("hello", "keith")
        assertEquals(legacy(db, "hello", 3), repo.nextWords("hello"))
        assertEquals(legacy(db, "hello", 3), repo.nextWords("hello")) // cached
        val word = data.entries(KeyboardStore.WORDS, 100).first { it.text == "keith" }
        data.delete(word)
        assertEquals(listOf("world"), repo.nextWords("hello"))
        db.close()
    }
}
