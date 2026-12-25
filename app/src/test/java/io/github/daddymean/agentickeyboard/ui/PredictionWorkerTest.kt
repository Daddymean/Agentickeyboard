package io.github.daddymean.agentickeyboard.ui

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.db.AppDatabase
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.util.LatencyMeter
import io.github.daddymean.agentickeyboard.util.LocalSpelling
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * LAB-021 guard: predictions are computed by one long-lived worker fed by a conflated channel
 * instead of a new coroutine per keystroke. The strip must still end on the newest text, and a
 * computation overtaken by a pause or an editor change must not put chips back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PredictionWorkerTest {
    private lateinit var db: AppDatabase
    private lateinit var vm: KeyboardViewModel
    private lateinit var previous: LocalSpelling

    private fun raw(name: String): List<String> =
        File(listOf("src/main/res/raw/$name", "app/src/main/res/raw/$name").first { File(it).exists() })
            .readLines().map { it.trim() }.filter { it.isNotEmpty() }

    @Before
    fun setUp() {
        previous = LocalSpelling.shared
        LocalSpelling.shared = LocalSpelling(raw("wordlist.txt").take(10_000), raw("spelling_known_only.txt"), raw("spelling_extra.txt"))
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        vm = KeyboardViewModel(KeyboardRepository(db))
    }

    @After
    fun tearDown() {
        releaseQueries.countDown()
        gatedDbs.forEach { it.close() }
        queryThreads.shutdownNow()
        LatencyMeter.reset()
        LocalSpelling.shared = previous
        db.close()
    }

    private fun settle(until: () -> Boolean = { false }) {
        val end = System.nanoTime() + 3_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (until()) break
            Thread.sleep(5)
        } while (System.nanoTime() < end)
        repeat(5) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) }
    }

    private fun words() = vm.predictiveSuggestions.value.map { it.word }

    @Test
    fun stripFollowsTheNewestTextThroughFastTyping() {
        for (prefix in listOf("h", "he", "hel", "hell")) vm.setInputText(prefix)
        settle { words().isNotEmpty() }
        val fast = words()
        assertTrue("expected completions for hell, got $fast", fast.isNotEmpty())

        // Same final text typed slowly gives the same strip.
        vm.setInputText("")
        settle()
        for (n in 1.."hello".length) { vm.setInputText("hello".take(n)); settle() }
        val slow = words()
        vm.setInputText("x")
        settle()
        vm.setInputText("h"); vm.setInputText("he"); vm.setInputText("hel"); vm.setInputText("hell"); vm.setInputText("hello")
        settle { words() == slow }
        assertEquals(slow, words())
    }

    @Test
    fun quickAnswerStillLeadsTheStrip() {
        vm.setInputText("12*7=")
        settle { words().isNotEmpty() }
        assertTrue(vm.predictiveSuggestions.value.first().quickAnswer)
    }

    @Test
    fun pausingDropsAnInFlightComputation() {
        vm.setInputText("hell")
        vm.setPredictiveSuggestionsPaused(true)
        settle()
        assertEquals(emptyList<String>(), words())
        vm.setPredictiveSuggestionsPaused(false)
        settle { words().isNotEmpty() }
        assertTrue(words().isNotEmpty())
    }

    @Test
    fun aNewEditorDropsAnInFlightComputation() {
        vm.setInputText("hell")
        vm.onEditorStarted(null, inputType = android.text.InputType.TYPE_CLASS_TEXT)
        settle()
        assertEquals(emptyList<String>(), words())
    }

    // --- SUGGESTIONS latency recording (Codex P2 on #269) ---
    // Room queries on the gated database wait while [holdQueries] is set, so a next-word
    // lookup can be kept in flight while newer requests queue behind it.

    private val queryThreads = Executors.newCachedThreadPool()
    private val holdQueries = AtomicBoolean(false)
    private val queryHeld = CountDownLatch(1)
    private val releaseQueries = CountDownLatch(1)
    private val gatedDbs = mutableListOf<AppDatabase>()

    private val gatingExecutor = Executor { command ->
        queryThreads.execute {
            if (holdQueries.get()) {
                queryHeld.countDown()
                releaseQueries.await(10, TimeUnit.SECONDS)
            }
            command.run()
        }
    }

    private fun suggestionsCount() = LatencyMeter.summary(LatencyMeter.Metric.SUGGESTIONS)?.count ?: 0
    private fun suggestionsMaxMs() = LatencyMeter.summary(LatencyMeter.Metric.SUGGESTIONS)?.maxMs ?: -1.0

    private fun gatedViewModel(): KeyboardViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gated = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).setQueryExecutor(gatingExecutor).build()
        gatedDbs += gated
        return KeyboardViewModel(KeyboardRepository(gated))
    }

    private fun releaseHeldQueries() {
        holdQueries.set(false)
        releaseQueries.countDown()
    }

    @Test
    fun suggestionsLatencyIncludesTheWaitBehindAnOlderComputation() {
        val gvm = gatedViewModel()
        settle()
        holdQueries.set(true)
        try {
            gvm.setInputText("hello ")            // next-word lookup blocks in Room
            assertTrue("lookup did not start", queryHeld.await(5, TimeUnit.SECONDS))
            LatencyMeter.reset()
            gvm.setInputText("world ")            // waits in the channel behind "hello "
            Thread.sleep(300)
        } finally {
            releaseHeldQueries()
        }
        settle { suggestionsCount() > 0 }
        settle()
        assertEquals("only the published result is recorded", 1, suggestionsCount())
        assertTrue(
            "recorded " + suggestionsMaxMs() + " ms, but the request waited at least 300 ms in the queue",
            suggestionsMaxMs() >= 250.0
        )
    }

    @Test
    fun supersededComputationRecordsNoSuggestionsSample() {
        val gvm = gatedViewModel()
        settle()
        holdQueries.set(true)
        try {
            LatencyMeter.reset()
            gvm.setInputText("hello ")            // starts, then blocks in Room
            assertTrue("lookup did not start", queryHeld.await(5, TimeUnit.SECONDS))
            gvm.setPredictiveSuggestionsPaused(true) // the in-flight lookup can no longer publish
        } finally {
            releaseHeldQueries()
        }
        settle()
        assertEquals(emptyList<String>(), gvm.predictiveSuggestions.value.map { it.word })
        assertEquals("a superseded computation must not be recorded", 0, suggestionsCount())

        // The next published result is recorded again.
        gvm.setPredictiveSuggestionsPaused(false)
        settle { suggestionsCount() > 0 }
        assertEquals(1, suggestionsCount())
    }
}
