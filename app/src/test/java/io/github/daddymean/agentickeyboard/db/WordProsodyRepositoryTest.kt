package io.github.daddymean.agentickeyboard.db

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.util.ProsodyExtractor
import io.github.daddymean.agentickeyboard.util.ProsodyFeatures
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** LAB-015 slice 1: rhythm rows merge with Welford/EMA, stay capped, and clear cleanly. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WordProsodyRepositoryTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: KeyboardRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = KeyboardRepository(db)
    }

    @After
    fun tearDown() = db.close()

    private fun features(mean: Double, pause: Long = 300, backspaces: Int = 0, bins: List<Int> = List(16) { if (it == 6) 3 else 0 }) =
        ProsodyFeatures(
            ikiMeanMs = mean, ikiMedianMs = mean, ikiP90Ms = mean, ikiM2 = 0.0, nIntervals = 3,
            burstShare = 0.5, hesitateShare = 0.0, pauseBeforeMs = pause, backspaces = backspaces,
            lastCorrectionMs = if (backspaces > 0) 150 else -1, durationMs = 600, ikiBinCounts = bins,
        )

    @Test
    fun `two samples merge with Welford mean and variance and EMA`() = runBlocking {
        repo.recordWordProsody("hello", features(100.0, backspaces = 0), now = 1)
        repo.recordWordProsody("hello", features(200.0, backspaces = 2), now = 2)
        val row = repo.getWordProsody("hello")!!
        assertEquals(2, row.sampleCount)
        assertEquals(150.0, row.ikiMeanMs, 1e-9)
        assertEquals(5000.0, row.ikiM2, 1e-9) // sample variance 5000 * (n-1)
        assertEquals(100.0 + ProsodyExtractor.EMA_ALPHA * 100.0, row.ikiMedianEmaMs, 1e-9)
        assertEquals(ProsodyExtractor.EMA_ALPHA * 2, row.backspacesPerWordEma, 1e-9)
        assertEquals(150.0, row.lastCorrectionEmaMs, 1e-9)
        assertEquals(2L, row.updatedAt)

        val profile = repo.getProsodyProfile()!!
        assertEquals(2, profile.wordCount)
        assertEquals(150.0, profile.ikiMeanMs, 1e-9)
        assertEquals(6, ProsodyExtractor.decodeHistogram(profile.ikiHistogram)[6])
        assertEquals(2, ProsodyExtractor.decodeHistogram(profile.pauseHistogram)[3]) // 300 ms → 250–400 bin
        assertEquals(2L, profile.pauseCount)
        assertEquals(300.0, profile.pauseMeanMs, 1e-9)
    }

    @Test
    fun `unknown pause leaves the pause stats alone`() = runBlocking {
        repo.recordWordProsody("hello", features(100.0, pause = -1), now = 1)
        val row = repo.getWordProsody("hello")!!
        assertEquals(-1.0, row.pauseBeforeEmaMs, 0.0)
        val profile = repo.getProsodyProfile()!!
        assertEquals(0L, profile.pauseCount)
        assertEquals(0.0, profile.pauseMeanMs, 0.0)
    }

    @Test
    fun `table is capped by dropping the oldest rows`() = runBlocking {
        val cap = KeyboardRepository.WORD_PROSODY_CAP
        repo.recordWordProsody("w0", features(50.0), now = 0)
        for (i in 1..cap) repo.recordWordProsody("w$i", features(200.0), now = i.toLong())
        assertEquals(cap, db.wordProsodyDao().count())
        assertNull(repo.getWordProsody("w0"))
        assertNotNull(repo.getWordProsody("w$cap"))
        val profile = repo.getProsodyProfile()!!
        // Rebuilt from the remaining rows: the evicted 50 ms word is gone from the aggregate.
        assertEquals(cap, profile.wordCount)
        assertEquals(200.0, profile.ikiMeanMs, 1e-9)
        assertEquals(0, ProsodyExtractor.decodeHistogram(profile.ikiHistogram)[ProsodyExtractor.ikiBin(50.0)])
    }

    @Test
    fun `clear and per-word delete leave vocabulary untouched`() = runBlocking {
        repo.recordWordUsage("hello")
        repo.recordWordProsody("hello", features(100.0), now = 1)
        repo.recordWordProsody("world", features(100.0), now = 1)
        repo.deleteProsodyForWord("hello")
        assertNull(repo.getWordProsody("hello"))
        assertNotNull(repo.getWordProsody("world"))
        repo.clearProsody()
        assertEquals(0, db.wordProsodyDao().count())
        assertNull(repo.getProsodyProfile())
        assertTrue(repo.getWord("hello") != null)
    }

    @Test
    fun `stored row has no text column besides the learned word`() = runBlocking {
        repo.recordWordProsody("hello", features(100.0, backspaces = 3), now = 1)
        val textColumns = mutableListOf<String>()
        db.openHelper.readableDatabase.query("PRAGMA table_info(word_prosody)").use { c ->
            while (c.moveToNext()) if (c.getString(2) == "TEXT") textColumns += c.getString(1)
        }
        assertEquals(listOf("word"), textColumns)
        val profileText = mutableListOf<String>()
        db.openHelper.readableDatabase.query("PRAGMA table_info(prosody_profile)").use { c ->
            while (c.moveToNext()) if (c.getString(2) == "TEXT") profileText += c.getString(1)
        }
        assertEquals(listOf("ikiHistogram", "pauseHistogram"), profileText)
        val hist = repo.getProsodyProfile()!!.ikiHistogram
        assertTrue(hist.all { it.isDigit() || it == ',' })
    }

    @Test
    fun `clearing vocabulary drops every rhythm row and the baseline`() = runBlocking {
        repo.recordWordUsage("hello")
        repo.recordWordUsage("world")
        repo.recordWordProsody("hello", features(100.0), now = 1)
        repo.recordWordProsody("world", features(180.0), now = 2)
        assertEquals(2, db.wordProsodyDao().count())
        assertNotNull(repo.getProsodyProfile())
        repo.clearVocabulary()
        assertNull(repo.getWord("hello"))
        assertNull(repo.getWord("world"))
        assertEquals(0, db.wordProsodyDao().count())
        assertNull(repo.getProsodyProfile())
    }

    @Test
    fun `deleting one word's rhythm rebuilds the baseline from what remains`() = runBlocking {
        repo.recordWordUsage("hello")
        repo.recordWordUsage("world")
        repo.recordWordProsody("hello", features(100.0), now = 1)
        repo.recordWordProsody("world", features(180.0), now = 2)
        val before = repo.getProsodyProfile()!!
        assertEquals(2, before.wordCount)
        assertEquals(140.0, before.ikiMeanMs, 1e-9)
        repo.deleteProsodyForWord("hello")
        assertNull(repo.getWordProsody("hello"))
        assertNotNull(repo.getWordProsody("world"))
        assertNotNull(repo.getWord("hello")) // the learned word itself stays on this path
        val profile = repo.getProsodyProfile()!!
        assertEquals(1, profile.wordCount)
        assertEquals(180.0, profile.ikiMeanMs, 1e-9)
        assertEquals(0, ProsodyExtractor.decodeHistogram(profile.ikiHistogram)[ProsodyExtractor.ikiBin(100.0)])
        assertEquals(1, ProsodyExtractor.decodeHistogram(profile.ikiHistogram)[ProsodyExtractor.ikiBin(180.0)])
    }

    @Test
    fun `an in-flight capture that started before a wipe writes nothing after it`() = runBlocking {
        repo.recordWordProsody("hello", features(100.0), now = 1)
        assertEquals(1, db.wordProsodyDao().count())
        val staleGeneration = repo.prosodyWipeGeneration
        val started = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val write = async {
            started.complete(Unit)
            proceed.await()
            // The outer gate already passed (captureAllowed stays true) with the
            // generation snapshotted before clearProsody ran.
            repo.recordWordProsody(
                "world", features(120.0), now = 2,
                captureAllowed = { true },
                expectedWipeGeneration = staleGeneration,
            )
        }
        started.await()
        repo.clearProsody()
        proceed.complete(Unit)
        write.await()
        assertEquals(0, db.wordProsodyDao().count())
        assertNull(repo.getProsodyProfile())
    }

    @Test
    fun `a capture overlapping a passport import neither deadlocks nor leaves rhythm`() = runBlocking {
        repo.recordWordProsody("hello", features(100.0), now = 1)
        assertEquals(1, db.wordProsodyDao().count())
        val staleGeneration = repo.prosodyWipeGeneration
        val importHoldsTx = CompletableDeferred<Unit>()
        val writeMayStart = CompletableDeferred<Unit>()
        // Same lock order as KeyboardPassportTransfer.apply() when vocabulary is
        // replaced: already inside database.withTransaction, then a mutex-free wipe.
        val importer = async {
            db.withTransaction {
                importHoldsTx.complete(Unit)
                writeMayStart.await()
                delay(50)
                repo.clearProsodyInTransaction()
            }
        }
        importHoldsTx.await()
        val write = async {
            writeMayStart.complete(Unit)
            repo.recordWordProsody(
                "world", features(120.0), now = 2,
                captureAllowed = { true },
                expectedWipeGeneration = staleGeneration,
            )
        }
        try {
            withTimeout(8_000) {
                importer.await()
                write.await()
            }
        } catch (e: TimeoutCancellationException) {
            fail("DEADLOCK: capture write and passport-style in-transaction wipe did not finish within 8s")
        }
        assertEquals(0, db.wordProsodyDao().count())
        assertNull(repo.getProsodyProfile())
    }

}
