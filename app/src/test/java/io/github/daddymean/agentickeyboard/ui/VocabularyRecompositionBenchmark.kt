package io.github.daddymean.agentickeyboard.ui

import android.content.Context
import android.os.Looper
import androidx.compose.runtime.Composer
import androidx.room.Room
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.db.AppDatabase
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.db.UserVocabulary
import io.github.daddymean.agentickeyboard.network.GeminiManager
import io.github.daddymean.agentickeyboard.ui.theme.MyApplicationTheme
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.random.Random

/**
 * LAB-021 probe: how often the keyboard layout recomposes because a committed word changed
 * the learned vocabulary (topVocabulary / auto-fix set / learned corrections), with no keystroke
 * and no draft change in between.
 *
 * Renders the real keyboard (Robolectric) on a database pre-filled with 5,000 learned words whose
 * counts follow a Zipf law (20000 / rank). Then commits 200 words through
 * KeyboardViewModel.onWordCommitted (the call the IME makes per committed word), drawn from the
 * same Zipf law, flushing the LAB-016 learning queue after every word so each word is one write.
 * The learning queue writes about every 2 s of typing, so a real keyboard sees about one flush
 * per five words; per flush is the unit that matters. A composition tracer counts every
 * restartable composable that runs and how often AgenticKeyboardLayout's own body re-runs.
 * Box JVM, Robolectric, test SQLite (SQLCipher is not loadable here). Prints, asserts nothing.
 */
@OptIn(InternalComposeTracingApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VocabularyRecompositionBenchmark {

    @get:Rule val composeTestRule = createComposeRule()

    private var counting = false
    private var calls = 0
    private var layoutBodies = 0
    private val names = HashMap<String, Int>()

    private val tracer = object : CompositionTracer {
        override fun isTraceInProgress(): Boolean = true
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
            if (!counting) return
            calls++
            names.merge(info.substringBefore(" ("), 1, Int::plus)
            if (info.startsWith("io.github.daddymean.agentickeyboard.ui.AgenticKeyboardLayout ")) layoutBodies++
        }
        override fun traceEventEnd() = Unit
    }

    @After
    fun clearTracer() = Composer.setTracer(null)

    private fun wordList(): List<String> =
        File(listOf("src/main/res/raw/wordlist.txt", "app/src/main/res/raw/wordlist.txt").first { File(it).exists() })
            .readLines().map { it.trim() }.filter { it.length in 3..12 && it.all { c -> c in 'a'..'z' } }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp-port")
    fun benchmarkVocabularyRecomposition() {
        val previousOnDeviceAi = GeminiManager.onDeviceAi
        GeminiManager.onDeviceAi = null
        Composer.setTracer(tracer)
        composeTestRule.mainClock.autoAdvance = false
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Own in-memory database: the process-wide instance can be closed or swapped by other
        // test classes in the same JVM, which made this probe fail with "Database is closed".
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val words = wordList()
        val ranks = 5_000
        val vocab = (0 until ranks).map { if (it < words.size) words[it] else words[it % words.size] + "q$it" }
        runBlocking {
            db.userVocabularyDao().insertWords(vocab.mapIndexed { i, w ->
                UserVocabulary(w, count = maxOf(1, 20_000 / (i + 1)), lastUsed = 1L)
            })
        }
        val repo = KeyboardRepository(db)
        val viewModel = KeyboardViewModel(repo)
        fun pump() { shadowOf(Looper.getMainLooper()).idle() }
        fun frames(n: Int) { repeat(n) { composeTestRule.mainClock.advanceTimeByFrame(); pump() } }
        try {
            composeTestRule.setContent {
                MyApplicationTheme {
                    ProvideKeyboardMetrics(keyHeightScale = 1f) {
                        AgenticKeyboardLayout(viewModel = viewModel)
                    }
                }
            }
            frames(5)
            runBlocking {
                val t0 = System.nanoTime()
                while (viewModel.topVocabulary.value.size < 150 && System.nanoTime() - t0 < 20e9) { pump(); delay(5) }
                repeat(5) { delay(100); pump() }
            }
            frames(5)

            val rnd = Random(7)
            val weights = DoubleArray(ranks) { 1.0 / (it + 1) }
            val total = weights.sum()
            fun draw(): Int { var x = rnd.nextDouble() * total; for (i in weights.indices) { x -= weights[i]; if (x <= 0) return i }; return 0 }
            val n = 200
            val stream = List(n) { draw() }
            // Warm-up: 30 committed words.
            for (i in 0 until 30) {
                viewModel.onWordCommitted(vocab[draw()]); viewModel.flushLearningNow()
                runBlocking { delay(60) }; frames(3)
            }

            var emissions = 0
            var wordListChanges = 0
            var lastWords: List<String>? = viewModel.topVocabulary.value.map { it.word }
            var flushesWithLayoutRun = 0
            calls = 0; layoutBodies = 0; names.clear()
            counting = true
            val started = System.nanoTime()
            for (r in stream) {
                val bodiesBefore = layoutBodies
                val before = viewModel.topVocabulary.value
                viewModel.onWordCommitted(vocab[r]); viewModel.flushLearningNow()
                runBlocking { delay(60) }
                frames(3)
                val after = viewModel.topVocabulary.value
                if (after !== before) emissions++
                val afterWords = after.map { it.word }
                if (afterWords != lastWords) { wordListChanges++; lastWords = afterWords }
                if (layoutBodies > bodiesBefore) flushesWithLayoutRun++
            }
            val ms = (System.nanoTime() - started) / 1e6
            counting = false
            val mCalls = calls; val mBodies = layoutBodies; val mNames = HashMap(names)
            // Control: the tracer must see a draft change recompose something.
            counting = true; calls = 0; layoutBodies = 0
            viewModel.setInputText("hello wor")
            frames(3)
            val controlCalls = calls
            counting = false
            val inTop = stream.count { it < 150 }
            val plain = runBlocking { repo.topVocabulary.first() }
            val top = mNames.entries.sortedByDescending { it.value }.take(8)
                .joinToString(", ") { "${it.key.substringAfterLast('.')} ${it.value}" }
            println(
                "LAB-021 per learning flush ($n flushes, one committed word each, $inTop in the top 150 = ${"%.0f".format(100.0 * inTop / n)}%): " +
                    "topVocabulary emissions $emissions, of which the word list itself changed $wordListChanges; " +
                    "flushes after which AgenticKeyboardLayout re-ran $flushesWithLayoutRun; " +
                    "AgenticKeyboardLayout body re-runs $mBodies (${"%.2f".format(mBodies.toDouble() / n)}/flush); " +
                    "composables run $mCalls (${"%.1f".format(mCalls.toDouble() / n)}/flush); " +
                    "wall ${"%.2f".format(ms / n)} ms/flush incl. 60 ms wait; " +
                    "ViewModel list equals the plain query: ${viewModel.topVocabulary.value == plain}; control composables run after one draft change: $controlCalls; top: $top"
            )
        } finally {
            viewModel.viewModelScope.cancel()
            pump()
            GeminiManager.onDeviceAi = previousOnDeviceAi
        }
    }
}
