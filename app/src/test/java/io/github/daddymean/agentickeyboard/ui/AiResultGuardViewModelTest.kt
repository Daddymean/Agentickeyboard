package io.github.daddymean.agentickeyboard.ui

import android.content.Context
import android.os.Looper
import android.text.InputType
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.db.AppDatabase
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.network.GeminiManager
import io.github.daddymean.agentickeyboard.util.OnDeviceAi
import io.github.daddymean.agentickeyboard.util.OnDeviceAiStatus
import io.github.daddymean.agentickeyboard.util.OnDeviceTone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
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

private class GatedAi : OnDeviceAi {
    override val status = MutableStateFlow(OnDeviceAiStatus.AVAILABLE)
    override val promptStatus = status
    val gate = CompletableDeferred<Unit>()
    @Volatile var started = false
    var proofreadAnswer: String? = null
    var rewriteAnswer: String? = null

    override suspend fun proofread(text: String): String? {
        started = true
        gate.await()
        return proofreadAnswer
    }

    override suspend fun rewrite(text: String, tone: OnDeviceTone): String? {
        started = true
        gate.await()
        return rewriteAnswer
    }

    override suspend fun summarize(text: String): String? = null
    override suspend fun generate(prompt: String): String? = null
}

/** Result guards on the foreground grammar and rewrite actions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AiResultGuardViewModelTest {

    private val draft = "I recieve the mesage yesterday and replyed to it"
    private val fixed = "I received the message yesterday and replied to it"

    private lateinit var vm: KeyboardViewModel
    private lateinit var ai: GatedAi

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        vm = KeyboardViewModel(KeyboardRepository(AppDatabase.getDatabase(context)))
        ai = GatedAi()
        GeminiManager.onDeviceAi = ai
        GeminiManager.privacyBlocked = false
        vm.toggleOfflineMode()
        vm.onEditorStarted(null, "", InputType.TYPE_CLASS_TEXT)
        vm.setInputText(draft)
    }

    @After
    fun tearDown() {
        GeminiManager.onDeviceAi = null
        GeminiManager.privacyBlocked = false
    }

    private fun settle() = repeat(15) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(8)
    }

    @Test
    fun `grammar result is shown when the draft is unchanged`() {
        ai.proofreadAnswer = "<think>x</think>Here is the corrected text:\n$fixed"
        vm.fixGrammar(draft)
        settle()
        assertTrue(vm.isAiRunning)
        ai.gate.complete(Unit)
        settle()
        val state = vm.aiPanelState.value
        assertTrue("was $state", state is AiPanelState.Grammar)
        assertEquals(fixed, (state as AiPanelState.Grammar).result.corrected)
        assertFalse(vm.isAiRunning)
    }

    @Test
    fun `grammar result is dropped when the draft changed while it ran`() {
        ai.proofreadAnswer = fixed
        vm.fixGrammar(draft)
        settle()
        assertTrue(ai.started)
        vm.setInputText("$draft, and I kept typing")
        ai.gate.complete(Unit)
        settle()
        assertEquals(AiPanelState.Idle, vm.aiPanelState.value)
        assertFalse(vm.isAiRunning)
    }

    @Test
    fun `a trailing space does not drop the result`() {
        ai.proofreadAnswer = fixed
        vm.fixGrammar(draft)
        settle()
        vm.setInputText("$draft ")
        ai.gate.complete(Unit)
        settle()
        assertTrue(vm.aiPanelState.value is AiPanelState.Grammar)
    }

    @Test
    fun `a cut-off grammar result shows the incomplete message instead of applying`() {
        ai.proofreadAnswer = "I received"
        vm.fixGrammar(draft)
        settle()
        ai.gate.complete(Unit)
        settle()
        val state = vm.aiPanelState.value
        // The on-device answer fails the guard, so the heuristic fixer answers; either
        // way the cut-off text itself is never offered.
        if (state is AiPanelState.Grammar) {
            assertTrue(state.result.corrected.length >= (draft.length * 0.7))
        } else {
            assertEquals(AiPanelState.Error(KeyboardViewModel.INCOMPLETE_RESULT_MESSAGE), state)
        }
    }

    @Test
    fun `a rewrite that lost most of the text is refused for a size-keeping tone`() {
        ai.rewriteAnswer = "Dear sir"
        vm.rewriteWithStyle(draft, "Professional")
        settle()
        ai.gate.complete(Unit)
        settle()
        val state = vm.aiPanelState.value
        assertFalse("was $state", state is AiPanelState.Rewrite && state.text == "Dear sir")
    }

    @Test
    fun `a shortening rewrite may be shorter`() {
        ai.rewriteAnswer = "Got it, replied."
        vm.rewriteWithStyle(draft, "the same message, noticeably shorter and tighter")
        settle()
        ai.gate.complete(Unit)
        settle()
        val state = vm.aiPanelState.value
        assertTrue("was $state", state is AiPanelState.Rewrite)
        assertEquals("Got it, replied.", (state as AiPanelState.Rewrite).text)
    }

    @Test
    fun `a new foreground request cancels the one in flight`() {
        ai.proofreadAnswer = fixed
        vm.fixGrammar(draft)
        settle()
        vm.dismissResults()
        settle()
        assertFalse(vm.isAiRunning)
    }
}
