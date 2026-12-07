package io.github.daddymean.agentickeyboard.ui

import android.content.Context
import android.os.Looper
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.db.AppDatabase
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.network.GeminiManager
import io.github.daddymean.agentickeyboard.util.OnDeviceAi
import io.github.daddymean.agentickeyboard.util.OnDeviceAiStatus
import io.github.daddymean.agentickeyboard.util.OnDeviceEngineKind
import io.github.daddymean.agentickeyboard.util.OnDeviceTone
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

private class FakeProofreadAi(
    var kind: OnDeviceEngineKind = OnDeviceEngineKind.NANO,
    var answer: String? = null
) : OnDeviceAi {
    override val status = MutableStateFlow(OnDeviceAiStatus.AVAILABLE)
    override val promptStatus = status
    @Volatile var proofreadCalls = 0

    override fun plannedTaskEngine() = kind
    override suspend fun proofread(text: String): String? {
        proofreadCalls++
        return answer
    }
    override suspend fun rewrite(text: String, tone: OnDeviceTone): String? = null
    override suspend fun summarize(text: String): String? = null
    override suspend fun generate(prompt: String): String? = null
}

/**
 * The as-you-type proofread goes through the on-device cascade, works in offline
 * mode without the cloud, waits longer for Gemma, and every privacy gate blocks it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OnDeviceProofreadViewModelTest {

    private val plain = InputType.TYPE_CLASS_TEXT
    private val draft = "I recieve the mesage yesterday and replyed to it"
    private val fixed = "I received the message yesterday and replied to it"

    private lateinit var vm: KeyboardViewModel
    private lateinit var ai: FakeProofreadAi

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        vm = KeyboardViewModel(KeyboardRepository(AppDatabase.getDatabase(context)))
        ai = FakeProofreadAi(answer = fixed)
        GeminiManager.onDeviceAi = ai
        GeminiManager.privacyBlocked = false
        vm.setProofreadEnabled(true)
        vm.onEditorStarted(null, "", plain)
    }

    @After
    fun tearDown() {
        GeminiManager.onDeviceAi = null
        GeminiManager.privacyBlocked = false
    }

    /** Moves the main looper clock forward in small steps, giving worker hops time to land. */
    private fun advance(ms: Long) {
        var left = ms
        while (left > 0) {
            val step = minOf(left, 100L)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(step))
            Thread.sleep(8)
            left -= step
        }
        repeat(10) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(8)
        }
    }

    @Test
    fun `offline mode proofreads on-device and shows the hint`() {
        vm.toggleOfflineMode()
        vm.setInputText(draft)
        advance(1_500)
        assertEquals(1, ai.proofreadCalls)
        assertEquals(fixed, vm.proofreadHint.value?.corrected)
        assertEquals(draft, vm.proofreadHint.value?.original)
    }

    @Test
    fun `offline mode with no on-device answer shows nothing and never guesses`() {
        vm.toggleOfflineMode()
        ai.answer = null
        vm.setInputText(draft)
        advance(1_500)
        assertEquals(1, ai.proofreadCalls)
        // The heuristic fixer would have flagged these typos; offline proofread must not use it.
        assertNull(vm.proofreadHint.value)
    }

    @Test
    fun `gemma waits longer than nano before the first call`() {
        ai.kind = OnDeviceEngineKind.LOCAL_GEMMA
        vm.toggleOfflineMode()
        vm.setInputText(draft)
        advance(1_500)
        assertEquals("gemma must not run at the nano delay", 0, ai.proofreadCalls)
        advance(2_000)
        assertEquals(1, ai.proofreadCalls)
        assertNotNull(vm.proofreadHint.value)
    }

    @Test
    fun `new input cancels the pending check so only the last draft is proofread`() {
        vm.toggleOfflineMode()
        val second = "$draft, and then I wrote more"
        vm.setInputText(draft)
        advance(300)
        vm.setInputText(second)
        advance(1_500)
        assertEquals(1, ai.proofreadCalls)
        assertEquals(second, vm.proofreadHint.value?.original)
    }

    @Test
    fun `a cut-off on-device answer is dropped`() {
        vm.toggleOfflineMode()
        ai.answer = "I received"
        vm.setInputText(draft)
        advance(1_500)
        assertNull(vm.proofreadHint.value)
    }

    @Test
    fun `thinking and preamble are stripped from the hint`() {
        vm.toggleOfflineMode()
        ai.answer = "<think>fix spelling</think>Here is the corrected text:\n$fixed"
        vm.setInputText(draft)
        advance(1_500)
        assertEquals(fixed, vm.proofreadHint.value?.corrected)
    }

    // --- gates: no model call at all ---

    private fun assertNoCall(vararg offline: Boolean) {
        for (mode in offline) {
            if (mode) vm.toggleOfflineMode()
            vm.setInputText(draft)
            advance(3_500)
            assertEquals("no model call, offline=$mode", 0, ai.proofreadCalls)
            assertNull(vm.proofreadHint.value)
            if (mode) vm.toggleOfflineMode()
            vm.setInputText("")
        }
    }

    @Test
    fun `setting off blocks it`() {
        vm.setProofreadEnabled(false)
        assertNoCall(true)
    }

    @Test
    fun `password editor blocks it`() {
        vm.onEditorStarted(null, "", plain or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        assertNoCall(true, false)
    }

    @Test
    fun `incognito flag blocks it`() {
        vm.onEditorStarted(null, "", plain, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        assertNoCall(true, false)
    }

    @Test
    fun `private option token blocks it`() {
        vm.onEditorStarted(null, "", plain, 0, emptyList(), "noPersonalizedLearning")
        assertNoCall(true, false)
    }

    @Test
    fun `one-time code field blocks it`() {
        vm.onEditorStarted(null, "", InputType.TYPE_CLASS_NUMBER, 0, listOf("Verification code"))
        assertNoCall(true, false)
    }

    @Test
    fun `terminal editor blocks it`() {
        vm.onEditorStarted("com.termux", "", InputType.TYPE_NULL)
        assertNoCall(true, false)
    }

    @Test
    fun `twin privacy block stops it`() {
        vm.applyTwinPrivacyBlock(true)
        assertNoCall(true, false)
    }

    @Test
    fun `a gate closing during the wait stops the call and the hint`() {
        vm.toggleOfflineMode()
        vm.setInputText(draft)
        advance(300)
        vm.onEditorStarted(null, "", plain or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        advance(3_500)
        assertEquals(0, ai.proofreadCalls)
        assertNull(vm.proofreadHint.value)
    }
}
