package io.github.daddymean.agentickeyboard.bench

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.db.AppDatabase
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.db.UserVocabulary
import io.github.daddymean.agentickeyboard.db.WordBigram
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import kotlin.random.Random

/**
 * LAB-016 probe: what one committed word costs the keyboard database.
 *
 * Replays a typed stream through the same call the IME makes per committed word
 * (see KeyboardViewModel.onWordCommitted) with the same three Eager flows the
 * ViewModel keeps hot (topVocabulary, the auto-fix word set, learned
 * corrections), on a pre-filled database (2,000 words, 15,000 word pairs, WAL file
 * on disk). Counts what Room runs: write transactions, statements, and flow
 * re-queries. Box JVM, Robolectric, plain SQLite. SQLCipher (the real engine) is
 * not loadable here, so wall time is a floor for a phone: every commit there also
 * encrypts and authenticates the pages it writes. Prints for a human; asserts nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LearningWriteBenchmark {

    /** Simulated typing speed: one committed word every 400 ms (about 150 words a minute). */
    private val wordIntervalMs = 400L

    private var windowStartMs = -1L
    private var simulatedNowMs = 0L

    /**
     * What KeyboardViewModel.onWordCommitted does per committed word.
     * LEGACY: the original two write transactions per word (kept in the repository for
     * the other callers, so both modes run on the same tree). QUEUED: counts wait in
     * [io.github.daddymean.agentickeyboard.db.WordLearningQueue] and are written 2 s
     * after the first one waiting (the ViewModel's timer), on a simulated clock.
     */
    private suspend fun commit(queued: Boolean, repo: KeyboardRepository, word: String, previous: String?) {
        simulatedNowMs += wordIntervalMs
        if (!queued) {
            repo.recordWordUsage(word)
            if (previous != null) repo.recordBigram(previous, word)
            return
        }
        repo.queueWordLearning(word, previous?.let { it to word })
        if (windowStartMs < 0) windowStartMs = simulatedNowMs
        if (simulatedNowMs - windowStartMs >= 2_000L) { repo.flushWordLearning(); windowStartMs = -1 }
    }

    /** Called after the last word of a burst: the keyboard hides and writes what is queued. */
    private suspend fun endOfBurst(queued: Boolean, repo: KeyboardRepository) {
        if (queued) repo.flushWordLearning()
    }

    @Test
    fun benchmarkLearningWrites() {
        runMode(queued = false)
        runMode(queued = true)
    }

    private fun runMode(queued: Boolean) {
        windowStartMs = -1; simulatedNowMs = 0
        val context = ApplicationProvider.getApplicationContext<Context>()
        val words = File(listOf("src/main/res/raw/wordlist.txt", "app/src/main/res/raw/wordlist.txt").first { File(it).exists() })
            .readLines().map { it.trim() }.filter { it.length in 3..12 && it.all { c -> c in 'a'..'z' } }
        val rnd = Random(42)
        val vocabWords = words.take(2_000)
        // Zipf-ish draw over the top 1,500 words: a few words dominate, as in real typing.
        val weights = DoubleArray(1_500) { 1.0 / (it + 1) }
        val total = weights.sum()
        fun draw(): String {
            var x = rnd.nextDouble() * total
            for (i in weights.indices) { x -= weights[i]; if (x <= 0) return words[i] }
            return words[0]
        }
        val stream = List(600) { draw() }

        context.deleteDatabase("lab016.db")
        val log = ConcurrentLinkedQueue<String>()
        val db = Room.databaseBuilder(context, AppDatabase::class.java, "lab016.db")
            .setQueryCallback({ sql, _ -> log.add(sql) }, Executor { it.run() })
            // Keep every WAL frame for the run, so real commits can be counted from the file.
            .addCallback(object : androidx.room.RoomDatabase.Callback() {
                override fun onOpen(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    db.query("PRAGMA wal_autocheckpoint = 0").close()
                }
            })
            .build()
        val repo = KeyboardRepository(db)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            runBlocking {
                db.userVocabularyDao().insertWords(vocabWords.mapIndexed { i, w -> UserVocabulary(w, count = 1 + (i % 50), lastUsed = 1L) })
                db.withTransaction {
                    val bigramDao = db.wordBigramDao()
                    for (i in 0 until 15_000) bigramDao.insert(WordBigram(words[i % 2_000], words[(i * 7 + 1) % 3_000], 1 + i % 9))
                }
            }
            // The ViewModel's hot flows, collected the way the ViewModel does.
            val top = repo.topVocabulary.stateIn(scope, SharingStarted.Eagerly, emptyList())
            val personal = repo.vocabularyWordsWithMinimumCount(3)
                .map { w -> w.mapTo(mutableSetOf()) { it.lowercase() } }
                .stateIn(scope, SharingStarted.Eagerly, emptySet())
            val corrections = repo.allCorrections.stateIn(scope, SharingStarted.Eagerly, emptyList())
            runBlocking { delay(800) }
            log.clear()
            val walBefore = walCommits(context.getDatabasePath("lab016.db"))

            val t0 = System.nanoTime()
            runBlocking {
                var previous: String? = null
                for (w in stream) { commit(queued, repo, w, previous); previous = w }
                endOfBurst(queued, repo)
            }
            val writeMs = (System.nanoTime() - t0) / 1e6
            // Let the flows settle, then read the totals.
            runBlocking {
                var last = -1
                while (log.size != last) { last = log.size; delay(400) }
            }
            val sql = log.toList()
            fun count(pred: (String) -> Boolean) = sql.count(pred)
            val walAfter = walCommits(context.getDatabasePath("lab016.db"))
            val commits = walAfter.first - walBefore.first
            val frames = walAfter.second - walBefore.second
            val begins = commits
            println("LAB-016 statement histogram: " + sql.groupingBy { it.take(48) }.eachCount().entries
                .sortedByDescending { it.value }.take(12).joinToString("; ") { "${it.value}x ${it.key}" })
            val flowRequeries = count { it.startsWith("SELECT") && "user_vocabulary" in it }
            val writes = count { it.startsWith("UPDATE") || it.startsWith("INSERT") || it.startsWith("DELETE") }
            println(
                "LAB-016 ${if (queued) "QUEUED" else "LEGACY"} learning writes (box JVM, Robolectric file DB WAL, plain SQLite), ${stream.size} words: " +
                    "WAL commits $commits (${"%.2f".format(commits / stream.size.toDouble())}/word), " +
                    "WAL frames written $frames (${"%.1f".format(frames * 4.0 / 1024)} MiB at 4 KiB pages), " +
                    "write statements $writes, flow re-queries on user_vocabulary $flowRequeries " +
                    "(${"%.2f".format(flowRequeries / stream.size.toDouble())}/word), " +
                    "total statements ${sql.size}, time in commit calls ${"%.0f".format(writeMs)} ms " +
                    "(${"%.2f".format(writeMs / stream.size)} ms/word); " +
                    "end state: top=${top.value.size} personal=${personal.value.size} corrections=${corrections.value.size}"
            )
        } finally {
            scope.cancel()
            db.close()
            context.deleteDatabase("lab016.db")
        }
    }

    /**
     * Real SQLite commits so far, read from the WAL file: a frame whose "database size after
     * commit" field is non-zero ends a transaction. Returns (commit frames, all frames).
     * Room's own query callback also logs nested beginTransaction calls, so it over-counts.
     */
    private fun walCommits(db: File): Pair<Int, Int> {
        val wal = File(db.path + "-wal")
        if (!wal.exists() || wal.length() < 32) return 0 to 0
        val bytes = wal.readBytes()
        val buf = java.nio.ByteBuffer.wrap(bytes)
        val pageSize = buf.getInt(8)
        val frameSize = 24 + pageSize
        val frames = (bytes.size - 32) / frameSize
        var commits = 0
        for (i in 0 until frames) if (buf.getInt(32 + i * frameSize + 4) != 0) commits++
        return commits to frames
    }
}
