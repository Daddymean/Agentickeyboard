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
import kotlinx.coroutines.flow.first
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
import kotlin.random.Random

/**
 * LAB-019: [KeyboardRepository.vocabularyWordsWithMinimumCount] re-reads its word list only when
 * the signature of the qualifying set changes. The list it ends up with must be the one the
 * plain query returns, after every kind of write and in bursts that coalesce invalidations.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VocabularyWordSetFlowTest {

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

    private fun collect(minimum: Int, refreshMs: Long = KeyboardRepository.WORD_SET_SAFETY_REFRESH_MS): () -> List<String> {
        val latest = java.util.concurrent.atomic.AtomicReference<List<String>>(emptyList())
        scope.launch { repo.vocabularyWordsWithMinimumCount(minimum, refreshMs).collect { latest.set(it) } }
        return { latest.get() }
    }

    private suspend fun settle() = delay(250)

    private suspend fun direct(minimum: Int) = db.userVocabularyDao().getWordsWithMinimumCountOnce(minimum)

    @Test
    fun matchesThePlainQueryAfterEveryKindOfWrite() = runBlocking {
        val dao = db.userVocabularyDao()
        val latest = collect(3)
        val rnd = Random(2026)
        val letters = "abcdefghijklmnopqrstuvwxyz"
        fun word() = String(CharArray(rnd.nextInt(3, 9)) { letters[rnd.nextInt(letters.length)] })
        val pool = List(60) { word() }.distinct()
        repeat(400) { round ->
            repeat(rnd.nextInt(1, 6)) {
                val w = pool.random(rnd)
                when (rnd.nextInt(10)) {
                    0, 1, 2, 3, 4 -> dao.upsert(w, 1L)
                    5 -> dao.insertWord(UserVocabulary(w, count = rnd.nextInt(1, 6), lastUsed = 1L))
                    6 -> dao.insertWords(pool.shuffled(rnd).take(4).map { UserVocabulary(it, rnd.nextInt(1, 6), 1L) })
                    7 -> dao.deleteWord(w)
                    8 -> db.withTransaction { dao.deleteWord(w); dao.upsert(pool.random(rnd), 1L) }
                    else -> if (rnd.nextInt(12) == 0) dao.clearAll() else dao.upsert(w, 1L)
                }
                if (rnd.nextBoolean()) delay(rnd.nextLong(0, 8))
            }
            if (round % 8 == 0) {
                settle()
                assertEquals("round $round", direct(3).toSet(), latest().toSet())
            }
        }
        settle()
        assertEquals(direct(3).toSet(), latest().toSet())
    }

    @Test
    fun clearAndRepopulateFollow() = runBlocking {
        val dao = db.userVocabularyDao()
        val latest = collect(3)
        dao.insertWords(listOf(UserVocabulary("alpha", 5, 1L), UserVocabulary("beta", 2, 1L)))
        settle()
        assertEquals(setOf("alpha"), latest().toSet())
        dao.upsert("beta", 1L)
        settle()
        assertEquals(setOf("alpha", "beta"), latest().toSet())
        dao.clearAll()
        settle()
        assertEquals(emptySet<String>(), latest().toSet())
    }

    @Test
    fun incrementsOfWordsAlreadyInTheSetDoNotReReadTheList() = runBlocking {
        val dao = db.userVocabularyDao()
        dao.insertWords((0 until 100).map { UserVocabulary("word$it".replace(Regex("[0-9]")) { d -> ('a' + d.value.toInt()).toString() }, 5, 1L) })
        val latest = collect(3)
        settle()
        val start = sql.size
        repeat(30) { dao.upsert(direct(3).first(), 1L); delay(40) }
        settle()
        val reads = sql.drop(start).count { it.startsWith("SELECT word FROM user_vocabulary") }
        // The test's own direct() reads count too (30); the flow itself must add none.
        assertEquals(30, reads)
        assertEquals(100, latest().size)
    }

    @Test
    fun aSwapTheSignatureCannotSeeIsRepairedByTheSafetyRefresh() = runBlocking {
        val dao = db.userVocabularyDao()
        dao.insertWords(listOf(UserVocabulary("filler", 5, 1L), UserVocabulary("cat", 5, 1L)))
        val latest = collect(3, refreshMs = 400)
        settle()
        assertEquals(setOf("filler", "cat"), latest().toSet())
        // "cat" is the newest row; deleting it and importing "cot" reuses its row id in one
        // transaction: same count, row-id sum, length, first and last letter.
        db.withTransaction { dao.deleteWord("cat"); dao.insertWord(UserVocabulary("cot", 5, 1L)) }
        delay(100)
        // Either the signature missed it (stale for now) or caught it; after the refresh it is right.
        delay(700)
        dao.upsert("filler", 1L) // any later write lets the refresh run
        delay(300)
        assertEquals(setOf("filler", "cot"), latest().toSet())
        assertTrue(direct(3).toSet() == latest().toSet())
    }
}
