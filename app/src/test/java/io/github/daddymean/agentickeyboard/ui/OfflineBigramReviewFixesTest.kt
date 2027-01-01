package io.github.daddymean.agentickeyboard.ui

import android.content.Context
import android.text.InputType
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.db.AppDatabase
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.util.KeyboardSettings
import io.github.daddymean.agentickeyboard.util.OfflineNextWordPredictor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Regression tests for the PR #274 review findings on live bigram learning. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OfflineBigramReviewFixesTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        OfflineNextWordPredictor.shared.clearLearnedBigrams()
    }

    @After
    fun tearDown() {
        OfflineNextWordPredictor.shared.clearLearnedBigrams()
    }

    private fun viewModel(): KeyboardViewModel {
        val settings = KeyboardSettings(context)
        return KeyboardViewModel(KeyboardRepository(AppDatabase.getDatabase(context)), settings)
    }

    @Test
    fun bigramLearningIsOffByDefault() {
        val settings = KeyboardSettings(context)
        assertFalse(settings.isOfflineBigramPredictEnabled)
        assertFalse(viewModel().isOfflineBigramPredictEnabled.value)
    }

    @Test
    fun omittedGateDeniesPredictionAndLearning() {
        val predictor = OfflineNextWordPredictor()
        assertFalse(predictor.observePair("thank", "you"))
        assertEquals(0, predictor.learnedContextCount())
        assertTrue(predictor.predictFromContextBeforeCursor("thank ", limit = 3).isEmpty())
        assertTrue(OfflineNextWordPredictor.DENY_GATE.isSensitive())
        assertFalse(OfflineNextWordPredictor.PROSE_GATE.isSensitive())
    }

    @Test
    fun committedWordsAreLearnedInAProseEditorAndClearVocabularyDropsThem() {
        val vm = viewModel()
        vm.setOfflineBigramPredictEnabled(true)
        vm.onEditorStarted("com.example.notes", "", InputType.TYPE_CLASS_TEXT, 0)
        vm.onWordCommitted("thank")
        vm.onWordCommitted("you")
        assertEquals(1, OfflineNextWordPredictor.shared.learnedContextCount())

        vm.clearVocabulary()
        // clearVocabulary does its work on viewModelScope (main looper).
        repeat(20) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        val deadline = System.currentTimeMillis() + 3_000
        while (OfflineNextWordPredictor.shared.learnedContextCount() != 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        assertEquals(0, OfflineNextWordPredictor.shared.learnedContextCount())
    }

    @Test
    fun sensitiveEditorAndTwinBlockDoNotLearn() {
        val vm = viewModel()
        vm.setOfflineBigramPredictEnabled(true)
        vm.onEditorStarted(
            "com.example.notes", "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, 0
        )
        vm.onWordCommitted("thank")
        vm.onWordCommitted("you")
        assertEquals(0, OfflineNextWordPredictor.shared.learnedContextCount())

        vm.onEditorStarted("com.example.bank", "", InputType.TYPE_CLASS_TEXT, 0)
        vm.applyTwinPrivacyBlock(true)
        assertTrue(vm.currentEditorGate().isSensitive())
        vm.onWordCommitted("thank")
        vm.onWordCommitted("you")
        assertEquals(0, OfflineNextWordPredictor.shared.learnedContextCount())
    }

    @Test
    fun digitsEmailsAndUrlsAreNotLearnedFromTheOriginalToken() {
        val vm = viewModel()
        vm.setOfflineBigramPredictEnabled(true)
        vm.onEditorStarted("com.example.notes", "", InputType.TYPE_CLASS_TEXT, 0)
        vm.onWordCommitted("hello")
        vm.onWordCommitted("abc123")
        vm.onWordCommitted("world")
        vm.onWordCommitted("user@example.com")
        vm.onWordCommitted("https://example.com")
        assertEquals(0, OfflineNextWordPredictor.shared.learnedContextCount())

        vm.onWordCommitted("thank")
        vm.onWordCommitted("you")
        assertEquals(1, OfflineNextWordPredictor.shared.learnedContextCount())
        val gate = vm.currentEditorGate()
        assertFalse(gate.isSensitive())
        assertTrue(OfflineNextWordPredictor.shared.predictNextWords("thank", limit = 2, gate = gate).contains("you"))
        assertTrue(OfflineNextWordPredictor.shared.predictNextWords("hello", limit = 2, gate = gate).none { it == "abc" })
    }
}
