package io.github.daddymean.agentickeyboard.db

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.learned.KeyboardEntry
import io.github.daddymean.agentickeyboard.learned.KeyboardLearnedData
import io.github.daddymean.agentickeyboard.learned.KeyboardStore
import io.github.daddymean.agentickeyboard.util.KeyboardSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** LAB-016: queued word counts are written together, equal to the old per-word writes, and never outlive an erase. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WordLearningQueueTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AppDatabase
    private lateinit var repo: KeyboardRepository

    @Before
    fun setUp() {
        WordLearningQueue.resetForTests()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = KeyboardRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
        WordLearningQueue.resetForTests()
    }

    private fun stream() = listOf("hello", "world", "hello", "again", "hello", "world")

    private suspend fun snapshot(r: KeyboardRepository, database: AppDatabase): Pair<Map<String, Int>, Map<String, Int>> {
        val words = database.userVocabularyDao().top(100).associate { it.word to it.count }
        val pairs = database.wordBigramDao().top(100).associate { "${it.firstWord}>${it.secondWord}" to it.count }
        return words to pairs
    }

    @Test
    fun `queued then flushed equals the old per-word writes`() = runBlocking {
        // Old path on this database.
        var previous: String? = null
        for (w in stream()) {
            repo.recordWordUsage(w)
            if (previous != null) repo.recordBigram(previous, w)
            previous = w
        }
        val legacy = snapshot(repo, db)

        // New path on a second database, same stream, with rows already present for one word.
        val db2 = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo2 = KeyboardRepository(db2)
            previous = null
            for (w in stream()) {
                repo2.queueWordLearning(w, previous?.let { it to w })
                previous = w
            }
            assertEquals("nothing is written before the flush", emptyMap<String, Int>(), snapshot(repo2, db2).first)
            repo2.flushWordLearning()
            assertEquals(legacy, snapshot(repo2, db2))
            assertEquals(0, WordLearningQueue.pendingCount)

            // A second flush adds to existing rows instead of duplicating them.
            repo2.queueWordLearning("hello", "world" to "hello")
            repo2.flushWordLearning()
            val after = snapshot(repo2, db2)
            assertEquals((legacy.first.getValue("hello")) + 1, after.first.getValue("hello"))
            assertEquals(legacy.second.getValue("world>hello") + 1, after.second.getValue("world>hello"))
        } finally {
            db2.close()
        }
    }

    @Test
    fun `a flush with nothing queued writes nothing`() = runBlocking {
        repo.flushWordLearning()
        assertEquals(0, db.userVocabularyDao().count())
    }

    @Test
    fun `discard drops queued counts`() = runBlocking {
        repo.queueWordLearning("secret", null)
        repo.queueWordLearning("hello", "secret" to "hello")
        WordLearningQueue.discard()
        repo.flushWordLearning()
        assertNull(db.userVocabularyDao().getWord("secret"))
        assertEquals(0, db.wordBigramDao().count())
    }

    @Test
    fun `an erase between taking a batch and writing it wins`() = runBlocking {
        repo.queueWordLearning("secret", null)
        val writerHeld = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        // Another writer (like a passport import) holds the database while the flush has already taken its batch.
        val holder = async(Dispatchers.IO) {
            db.withTransaction {
                writerHeld.complete(Unit)
                release.await()
            }
        }
        writerHeld.await()
        val flush = async(Dispatchers.IO) { repo.flushWordLearning() }
        withTimeout(10_000) { while (WordLearningQueue.pendingCount != 0) delay(5) } // batch taken, waiting for the writer
        WordLearningQueue.discard() // the erase, inside the other transaction
        release.complete(Unit)
        holder.await()
        flush.await()
        assertNull("an erased word must not be written back", db.userVocabularyDao().getWord("secret"))
    }

    @Test
    fun `clearVocabulary and clearBigrams discard queued counts`() = runBlocking {
        repo.queueWordLearning("alpha", null)
        repo.clearVocabulary()
        repo.flushWordLearning()
        assertNull(db.userVocabularyDao().getWord("alpha"))

        repo.queueWordLearning(null, "alpha" to "beta")
        repo.clearBigrams()
        repo.flushWordLearning()
        assertEquals(0, db.wordBigramDao().count())
    }

    @Test
    fun `deleting a learned word or clearing the store discards its queued counts`() = runBlocking {
        val prefs = context.getSharedPreferences("learned_rule_cleanup_wlq_test", Context.MODE_PRIVATE)
        val data = KeyboardLearnedData(db, KeyboardSettings(context), prefs)
        repo.insertWords(listOf(UserVocabulary("gone", 4, 1)))

        repo.queueWordLearning("gone", null)
        data.deleteCounted(KeyboardEntry(KeyboardStore.WORDS, "gone", "gone", ""))
        repo.flushWordLearning()
        assertNull(db.userVocabularyDao().getWord("gone"))

        repo.queueWordLearning("other", "x" to "other")
        data.clearAll()
        repo.flushWordLearning()
        assertNull(db.userVocabularyDao().getWord("other"))
        assertEquals(0, db.wordBigramDao().count())

        repo.queueWordLearning(null, "p" to "q")
        data.deleteCounted(KeyboardEntry(KeyboardStore.WORD_PAIRS, "p\u0000q", "p q", ""))
        repo.flushWordLearning()
        assertEquals(0, db.wordBigramDao().count())
        assertTrue(true)
    }
}
