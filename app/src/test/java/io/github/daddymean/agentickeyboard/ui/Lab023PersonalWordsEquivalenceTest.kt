package io.github.daddymean.agentickeyboard.ui

import android.content.Context
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.db.AppDatabase
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.db.UserVocabulary
import io.github.daddymean.agentickeyboard.network.GeminiManager
import io.github.daddymean.agentickeyboard.util.lastWordOrNull
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.Random

/**
 * LAB-023: the personal word list kept for the current topVocabulary list must equal
 * `topVocabulary.value.map { it.word }` (the pre-LAB-023 expression) every time, including
 * after the vocabulary changes; and the suggestion strip published while typing must equal
 * the strip computed from the freshly mapped list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Lab023PersonalWordsEquivalenceTest {
    /** The strip computePredictiveSuggestions publishes, with the personal list mapped fresh (pre-LAB-023). */
    private suspend fun oracle(vm: KeyboardViewModel, repo: KeyboardRepository, activeText: String, fresh: List<String>): List<PredictionChip> {
        val nonAlpha = "[^a-zA-Z]".toRegex()
        return when {
            activeText.isEmpty() -> {
                val topWords = vm.topVocabulary.value.take(3).map { it.word }
                PredictionChip.unbound(if (topWords.isNotEmpty()) topWords.map { it.replaceFirstChar { c -> if (c.isLowerCase()) c.titlecase() else c.toString() } } else listOf("Hello", "Awesome", "Got it"))
            }
            activeText.last().isWhitespace() -> {
                val previous = activeText.lastWordOrNull()?.replace(nonAlpha, "")?.lowercase().orEmpty()
                PredictionChip.unbound(if (previous.length >= 2) db0!!.wordBigramDao().nextWords(previous, 3).map { it.secondWord } else emptyList())
            }
            else -> {
                val sourceWord = activeText.lastWordOrNull().orEmpty()
                val lastWord = sourceWord.lowercase()
                val completions = if (lastWord.isNotEmpty()) {
                    val learned = vm.learnedCorrections.value.firstOrNull { it.typo == lastWord }?.correction
                    io.github.daddymean.agentickeyboard.util.LocalSpelling.shared.predictiveSuggestions(sourceWord, fresh, learned, proximity = true, taps = null)
                } else emptyList()
                val quick = io.github.daddymean.agentickeyboard.util.QuickAnswers.answer(activeText)
                    ?.let { listOf(PredictionChip(it.replacement, null, label = it.label, quickAnswer = true)) }
                    .orEmpty()
                (quick + completions.map { PredictionChip(it, sourceWord) }).take(3)
            }
        }
    }
    private var db0: AppDatabase? = null

    @Test
    fun keptPersonalWordsAndStripsMatchFreshMapping() {
        val previous = GeminiManager.onDeviceAi
        GeminiManager.onDeviceAi = null
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val words = File(listOf("src/main/res/raw/wordlist.txt", "app/src/main/res/raw/wordlist.txt").first { File(it).exists() })
            .readLines().map { it.trim() }.filter { it.length in 3..12 && it.all { c -> c in 'a'..'z' } }
        val repo = KeyboardRepository(db); db0 = db
        runBlocking { db.userVocabularyDao().insertWords((0 until 400).map { UserVocabulary(words[it * 7 % words.size] , count = 3 + it % 9, lastUsed = 1L) }) }
        val vm = KeyboardViewModel(repo)
        val personalWords = KeyboardViewModel::class.java.getDeclaredMethod("personalWords").apply { isAccessible = true }
        fun pump() { shadowOf(Looper.getMainLooper()).idle() }
        val random = Random(23)
        var moved = 0; var listChecks = 0; var stripChecks = 0; var distinctSources = HashSet<Any>()
        try {
            runBlocking {
                delay(300); pump()
                repeat(60) { round ->
                    // change the learned vocabulary so topVocabulary emits new lists
                    when (round % 4) {
                        0 -> db.userVocabularyDao().insertWords(listOf(UserVocabulary("zzlab" + round, 50, 2L)))
                        1 -> db.userVocabularyDao().insertWords(listOf(UserVocabulary(words[random.nextInt(2000)], 80, 2L)))
                        2 -> repo.recordWordUsage(words[random.nextInt(300)])
                        else -> {}
                    }
                    delay(50); pump()
                    val source = vm.topVocabulary.value
                    distinctSources.add(source)
                    repeat(3) {
                        @Suppress("UNCHECKED_CAST")
                        val kept = personalWords.invoke(vm) as List<String>
                        assertEquals(vm.topVocabulary.value.map { it.word }, kept)
                        listChecks++
                    }
                    // type a few prefixes and compare the strip with one computed from a fresh mapping
                    val w = words[random.nextInt(3000)]
                    for (n in 1..w.length) {
                        val prefix = (if (random.nextBoolean()) "hello " else "") + w.substring(0, n)
                        val srcBefore = vm.topVocabulary.value
                        vm.setInputText(prefix)
                        delay(20); pump()
                        delay(150); pump()
                        val shown = vm.predictiveSuggestions.value
                        val fresh = vm.topVocabulary.value.map { it.word }
                        val expected = oracle(vm, repo, prefix, fresh)
                        if (srcBefore !== vm.topVocabulary.value) { moved++; continue }
                        assertEquals("strip for '$prefix'", expected, shown)
                        stripChecks++
                        assertTrue(shown.size <= 3)
                    }
                    vm.setInputText(""); delay(20); pump()
                }
            }
            println("LAB-023EQ personalWords: $listChecks checks identical to topVocabulary.value.map { it.word } across ${distinctSources.size} emitted lists; $stripChecks strips identical to the strip computed from the freshly mapped list; $moved keys skipped because topVocabulary changed while the key was processed")
        } finally {
            vm.viewModelScope.cancel(); pump()
            GeminiManager.onDeviceAi = previous
            db.close()
        }
    }
}
