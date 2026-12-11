package io.github.daddymean.agentickeyboard.ui

import android.content.Context
import android.os.Looper
import android.text.InputType
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.db.AppDatabase
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.network.GeminiManager
import io.github.daddymean.agentickeyboard.util.LatencyMeter
import io.github.daddymean.agentickeyboard.util.LatencyMeter.Metric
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

/** LAT-002: the as-you-type proofread records durations only, and only for on-device answers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProofreadLatencyMeterTest {

    private class FakeAi(var answer: String?) : OnDeviceAi {
        override val status = MutableStateFlow(OnDeviceAiStatus.AVAILABLE)
        override val promptStatus = status
        var calls = 0
        override fun plannedTaskEngine() = OnDeviceEngineKind.NANO
        override suspend fun proofread(text: String): String? {
            calls++
            return answer ?: text
        }
        override suspend fun rewrite(text: String, tone: OnDeviceTone): String? = null
        override suspend fun summarize(text: String): String? = null
        override suspend fun generate(prompt: String): String? = null
    }

    private val plain = InputType.TYPE_CLASS_TEXT
    private val draft = "I recieve the mesage yesterday and replyed to it"
    private lateinit var vm: KeyboardViewModel
    private lateinit var ai: FakeAi

    @Before
    fun setUp() {
        LatencyMeter.reset()
        val context = ApplicationProvider.getApplicationContext<Context>()
        vm = KeyboardViewModel(KeyboardRepository(AppDatabase.getDatabase(context)))
        ai = FakeAi("I received the message yesterday and replied to it")
        GeminiManager.onDeviceAi = ai
        GeminiManager.privacyBlocked = false
        vm.setProofreadEnabled(true)
        vm.toggleOfflineMode()
        vm.onEditorStarted(null, "", plain)
    }

    @After
    fun tearDown() {
        GeminiManager.onDeviceAi = null
        GeminiManager.privacyBlocked = false
        LatencyMeter.reset()
    }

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
    fun `an on-device proofread records one model call and one key-to-hint sample`() {
        vm.setInputText(draft)
        advance(1_500)
        assertNotNull(vm.proofreadHint.value)
        assertEquals(1, LatencyMeter.summary(Metric.PROOFREAD_MODEL)?.count)
        assertEquals(1, LatencyMeter.summary(Metric.PROOFREAD_HINT)?.count)
    }

    @Test
    fun `key to hint is never shorter than the model call`() {
        vm.setInputText(draft)
        advance(1_500)
        val model = LatencyMeter.summary(Metric.PROOFREAD_MODEL)!!
        val hint = LatencyMeter.summary(Metric.PROOFREAD_HINT)!!
        assertEquals(true, hint.maxMs >= model.maxMs)
    }

    @Test
    fun `a clean answer is recorded too`() {
        ai.answer = draft
        vm.setInputText(draft)
        advance(1_500)
        assertNull(vm.proofreadHint.value)
        assertEquals(1, LatencyMeter.summary(Metric.PROOFREAD_MODEL)?.count)
    }

    @Test
    fun `a gated editor records nothing`() {
        vm.onEditorStarted(null, "", plain or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        vm.setInputText(draft)
        advance(3_500)
        assertEquals(0, ai.calls)
        assertNull(LatencyMeter.summary(Metric.PROOFREAD_MODEL))
        assertNull(LatencyMeter.summary(Metric.PROOFREAD_HINT))
    }

    @Test
    fun `typing again before the wait ends records nothing for the cancelled check`() {
        vm.setInputText(draft)
        advance(300)
        vm.setInputText("$draft and then more")
        advance(1_500)
        assertEquals(1, ai.calls)
        assertEquals(1, LatencyMeter.summary(Metric.PROOFREAD_HINT)?.count)
    }

    @Test
    fun `an unanswered check records nothing`() {
        ai.answer = "I"
        vm.setInputText(draft) // cut off: dropped by the guard, nothing published
        advance(1_500)
        assertNull(vm.proofreadHint.value)
        assertNull(LatencyMeter.summary(Metric.PROOFREAD_HINT))
    }
}
