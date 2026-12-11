package io.github.daddymean.agentickeyboard.db

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

/**
 * LAB-020: [KeyboardRepository.topVocabularyOnChange] must end up with exactly the list
 * [KeyboardRepository.topVocabulary] has (same words, counts, last-used times, order), after
 * every kind of write, while re-reading the 150 rows only when they changed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TopVocabularyFlowTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: KeyboardRepository
    private val sql = ConcurrentLinkedQueue<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before
    fun setUp() {
        AppDatabase.resetForTests()
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .setQueryCallback({ q, _ -> sql.add(q) }, Executor { it.run() })
            .build()
        repo = KeyboardRepository(db)
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        AppDatabase.resetForTests()
    }

    private fun collect(flow: kotlinx.coroutines.flow.Flow<List<UserVocabulary>>): () -> List<UserVocabulary> {
        val latest = AtomicReference<List<UserVocabulary>>(emptyList())
        scope.launch { flow.collect { latest.set(it) } }
        return { latest.get() }
    }

    private suspend fun settle() = delay(250)

    private fun listReads(from: Int) = sql.drop(from).count { it.startsWith("SELECT * FROM user_vocabulary ORDER BY count DESC LIMIT 150") }

    @Test
    fun matchesTheLegacyFlowAfterEveryKindOfWrite() = runBlocking {
        val dao = db.userVocabularyDao()
        val gated = collect(repo.topVocabularyOnChange())
        val legacy = collect(repo.topVocabulary)
        val rnd = Random(2027)
        val letters = "abcdefghijklmnopqrstuvwxyz"
        val pool = generateSequence { String(CharArray(rnd.nextInt(3, 9)) { letters[rnd.nextInt(letters.length)] }) }
            .distinct().take(320).toList()
        // Start with more words than the list holds, many ties on count.
        dao.insertWords(pool.map { UserVocabulary(it, count = rnd.nextInt(1, 12), lastUsed = rnd.nextLong(1, 1_000)) })
        var clock = 10_000L
        repeat(500) { round ->
            repeat(rnd.nextInt(1, 6)) {
                val w = pool.random(rnd)
                clock += rnd.nextLong(1, 50)
                when (rnd.nextInt(12)) {
                    in 0..5 -> dao.upsert(w, clock)
                    6 -> dao.insertWord(UserVocabulary(w, count = rnd.nextInt(1, 14), lastUsed = clock))
                    7 -> dao.insertWords(pool.shuffled(rnd).take(5).map { UserVocabulary(it, rnd.nextInt(1, 14), clock) })
                    8 -> dao.deleteWord(w)
                    9 -> db.withTransaction { dao.deleteWord(w); dao.upsert(pool.random(rnd), clock) }
                    10 -> repeat(rnd.nextInt(1, 8)) { dao.upsert(w, clock) } // push one word across the boundary
                    else -> if (rnd.nextInt(25) == 0) dao.clearAll() else dao.upsert(w, clock)
                }
                if (rnd.nextBoolean()) delay(rnd.nextLong(0, 8))
            }
            if (round % 8 == 0) {
                settle()
                assertEquals("round $round", legacy(), gated())
                assertEquals("round $round vs plain query", dao.getTopVocabularyOnce(), gated())
            }
        }
        settle()
        assertEquals(legacy(), gated())
        assertTrue(gated().size <= 150)
    }

    @Test
    fun aWordJustBelowTheBoundaryEntersWhenItsCountPassesTheLastOne() = runBlocking {
        val dao = db.userVocabularyDao()
        // 150 words at count 10, "outsider" at 9: the list is the 150.
        dao.insertWords((0 until 150).map { UserVocabulary("w${('a' + it / 26)}${('a' + it % 26)}", 10, 1L) } + UserVocabulary("outsider", 9, 1L))
        val gated = collect(repo.topVocabularyOnChange())
        settle()
        assertTrue(gated().none { it.word == "outsider" })
        dao.upsert("outsider", 5L) // 10: ties with the boundary
        settle()
        assertEquals(db.userVocabularyDao().getTopVocabularyOnce(), gated())
        dao.upsert("outsider", 6L) // 11: certainly in
        settle()
        assertEquals("outsider", gated().first().word)
        assertEquals(150, gated().size)
    }

    @Test
    fun writesToWordsOutsideTheTopListDoNotReReadIt() = runBlocking {
        val dao = db.userVocabularyDao()
        dao.insertWords((0 until 150).map { UserVocabulary("top${('a' + it / 26)}${('a' + it % 26)}", 100, 1L) } +
            (0 until 50).map { UserVocabulary("low${('a' + it / 26)}${('a' + it % 26)}", 1, 1L) })
        val gated = collect(repo.topVocabularyOnChange())
        settle()
        val before = sql.size
        repeat(40) { dao.upsert("low${('a' + it % 2)}${('a' + it % 26)}".let { w -> if (w.length == 5) w else "lowaa" }, 9L); delay(40) }
        settle()
        assertEquals(0, listReads(before))
        assertEquals(150, gated().size)
        // A write to a top word does re-read.
        dao.upsert("topaa", 77L)
        settle()
        assertEquals(1, listReads(before))
        assertEquals(db.userVocabularyDao().getTopVocabularyOnce(), gated())
    }

    @Test
    fun clearAndEmptyTable() = runBlocking {
        val dao = db.userVocabularyDao()
        val gated = collect(repo.topVocabularyOnChange())
        settle()
        assertEquals(emptyList<UserVocabulary>(), gated())
        dao.upsert("hello", 1L)
        settle()
        assertEquals(listOf("hello"), gated().map { it.word })
        dao.clearAll()
        settle()
        assertEquals(emptyList<UserVocabulary>(), gated())
    }
}
