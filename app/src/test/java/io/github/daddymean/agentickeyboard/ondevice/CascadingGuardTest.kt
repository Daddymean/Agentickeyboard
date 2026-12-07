package io.github.daddymean.agentickeyboard.ondevice

import io.github.daddymean.agentickeyboard.util.OnDeviceAi
import io.github.daddymean.agentickeyboard.util.OnDeviceAiStatus
import io.github.daddymean.agentickeyboard.util.OnDeviceEngineKind
import io.github.daddymean.agentickeyboard.util.OnDeviceTone
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private class ScriptedEngine(
    status: OnDeviceAiStatus = OnDeviceAiStatus.AVAILABLE,
    var answer: String? = null
) : OnDeviceAi {
    override val status = MutableStateFlow(status)
    override val promptStatus = this.status
    var calls = 0
        private set

    private fun next(): String? {
        calls++
        return answer
    }

    override suspend fun proofread(text: String) = next()
    override suspend fun rewrite(text: String, tone: OnDeviceTone) = next()
    override suspend fun summarize(text: String) = next()
    override suspend fun generate(prompt: String) = next()
}

/** The cascade vets each engine's answer, so a bad one falls through to the next engine. */
class CascadingGuardTest {

    private val draft = "I recieve the mesage yesterday and replyed to it"
    private val fixed = "I received the message yesterday and replied to it"

    private fun cascade(
        nano: ScriptedEngine,
        local: ScriptedEngine,
        privacy: Boolean = false,
        localEligible: Boolean = true
    ) = CascadingOnDeviceAi(
        nano = nano,
        local = local,
        context = {
            OnDeviceEngineRouter.Context(
                privacyBlocked = privacy,
                nanoStatus = nano.status.value,
                localEnabled = localEligible,
                localReady = localEligible,
                localSupported = localEligible
            )
        }
    )

    @Test
    fun `a cut-off nano answer falls through to gemma`() = runTest {
        val nano = ScriptedEngine(answer = "I received")
        val local = ScriptedEngine(answer = fixed)
        assertEquals(fixed, cascade(nano, local).proofread(draft))
        assertEquals(1, nano.calls)
        assertEquals(1, local.calls)
    }

    @Test
    fun `a thinking-only gemma answer is dropped`() = runTest {
        val nano = ScriptedEngine(status = OnDeviceAiStatus.UNSUPPORTED)
        val local = ScriptedEngine(answer = "<think>working it out")
        assertNull(cascade(nano, local).proofread(draft))
    }

    @Test
    fun `gemma preamble and thinking are stripped from a good answer`() = runTest {
        val nano = ScriptedEngine(status = OnDeviceAiStatus.UNSUPPORTED)
        val local = ScriptedEngine(answer = "<think>ok</think>Here is the corrected text:\n$fixed")
        assertEquals(fixed, cascade(nano, local).proofread(draft))
    }

    @Test
    fun `a shorten rewrite may shrink but another tone may not`() = runTest {
        val nano = ScriptedEngine(answer = "Got it, replied.")
        val local = ScriptedEngine(answer = null)
        assertEquals("Got it, replied.", cascade(nano, local).rewrite(draft, OnDeviceTone.SHORTEN))

        val nano2 = ScriptedEngine(answer = "Got it.")
        val local2 = ScriptedEngine(answer = "I have received your message yesterday and replied to it")
        assertEquals(
            "I have received your message yesterday and replied to it",
            cascade(nano2, local2).rewrite(draft, OnDeviceTone.PROFESSIONAL)
        )
    }

    @Test
    fun `a privacy block reaches no engine`() = runTest {
        val nano = ScriptedEngine(answer = fixed)
        val local = ScriptedEngine(answer = fixed)
        assertNull(cascade(nano, local, privacy = true).proofread(draft))
        assertEquals(0, nano.calls)
        assertEquals(0, local.calls)
    }

    // --- planned engine (sizes the debounce) ---

    @Test
    fun `nano is planned first when it is available`() {
        val ai = cascade(ScriptedEngine(), ScriptedEngine())
        assertEquals(OnDeviceEngineKind.NANO, ai.plannedTaskEngine())
    }

    @Test
    fun `gemma is planned when nano is unavailable and gemma is eligible`() {
        val ai = cascade(ScriptedEngine(status = OnDeviceAiStatus.UNSUPPORTED), ScriptedEngine())
        assertEquals(OnDeviceEngineKind.LOCAL_GEMMA, ai.plannedTaskEngine())
    }

    @Test
    fun `no engine is planned when neither is usable or the field is private`() {
        val none = cascade(ScriptedEngine(status = OnDeviceAiStatus.UNSUPPORTED), ScriptedEngine(), localEligible = false)
        assertEquals(OnDeviceEngineKind.NONE, none.plannedTaskEngine())
        val blocked = cascade(ScriptedEngine(), ScriptedEngine(), privacy = true)
        assertEquals(OnDeviceEngineKind.NONE, blocked.plannedTaskEngine())
    }

    @Test
    fun `a plain single engine plans nano only while available`() {
        assertEquals(OnDeviceEngineKind.NANO, ScriptedEngine().plannedTaskEngine())
        assertEquals(
            OnDeviceEngineKind.NONE,
            ScriptedEngine(status = OnDeviceAiStatus.DOWNLOADING).plannedTaskEngine()
        )
    }
}
