package io.github.daddymean.agentickeyboard.ui

import android.content.Context
import android.os.Looper
import android.text.InputType
import androidx.test.core.app.ApplicationProvider
import io.github.daddymean.agentickeyboard.db.AppDatabase
import io.github.daddymean.agentickeyboard.db.KeyboardRepository
import io.github.daddymean.agentickeyboard.network.GeminiManager
import io.github.daddymean.agentickeyboard.util.OnDeviceAi
import io.github.daddymean.agentickeyboard.util.ProofreadChunks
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

/**
 * LAT-001: after a clean check the as-you-type proofread sends the model only the
 * sentences that changed, and puts the answer back into the whole draft.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProofreadWindowViewModelTest {

    private class RecordingAi : OnDeviceAi {
        override val status = MutableStateFlow(OnDeviceAiStatus.AVAILABLE)
        override val promptStatus = status
        val inputs = mutableListOf<String>()
        var fixes = mapOf("recieve" to "receive", "mesage" to "message", "snaks" to "snacks")

        override fun plannedTaskEngine() = OnDeviceEngineKind.NANO
        override suspend fun proofread(text: String): String? {
            inputs += text
            return fixes.entries.fold(text) { acc, (bad, good) -> acc.replace(bad, good) }
        }
        override suspend fun rewrite(text: String, tone: OnDeviceTone): String? = null
        override suspend fun summarize(text: String): String? = null
        override suspend fun generate(prompt: String): String? = null
    }

    private val plain = InputType.TYPE_CLASS_TEXT
    private val a = "I received the message yesterday and replied to it."
    private val b = "We were thinking about moving the meeting to Thursday."
    private val c = "They are going to bring their own snacks."
    private val typoA = "I recieve the mesage yesterday and replied to it."

    private lateinit var vm: KeyboardViewModel
    private lateinit var ai: RecordingAi

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        vm = KeyboardViewModel(KeyboardRepository(AppDatabase.getDatabase(context)))
        ai = RecordingAi()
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

    private fun type(text: String) {
        vm.setInputText(text)
        advance(1_500)
    }

    @Test
    fun `the first check sends the whole draft`() {
        type("$a $b")
        assertEquals(listOf("$a $b"), ai.inputs)
    }

    @Test
    fun `after a clean check only the new sentence is sent`() {
        type("$a $b")
        type("$a $b $c")
        assertEquals(listOf("$a $b", c), ai.inputs)
    }

    @Test
    fun `a window answer is put back into the whole draft as the hint`() {
        type("$a $b")
        assertNull(vm.proofreadHint.value)
        val draft = "$a $b They are going to bring their own snaks."
        type(draft)
        val hint = vm.proofreadHint.value
        assertNotNull(hint)
        assertEquals(draft, hint!!.original)
        assertEquals("$a $b $c", hint.corrected)
        assertEquals(listOf("$a $b", "They are going to bring their own snaks."), ai.inputs)
    }

    @Test
    fun `a sentence with an unfixed mistake is not forgotten`() {
        type(typoA)
        assertEquals(typoA.replace("recieve", "receive").replace("mesage", "message"), vm.proofreadHint.value?.corrected)
        // The writer ignores the correction and carries on.
        type("$typoA $b")
        assertEquals(listOf(typoA, "$typoA $b"), ai.inputs)
        assertNotNull(vm.proofreadHint.value)
    }

    @Test
    fun `an edit in the middle sends only that sentence`() {
        type("$a $b $c")
        type("$a We were thinking about moving the meeting to Friday. $c")
        assertEquals(listOf("$a $b $c", "We were thinking about moving the meeting to Friday."), ai.inputs)
    }

    @Test
    fun `going back to the clean draft asks nothing`() {
        type("$a $b")
        vm.setInputText("$a $b Extra")
        advance(300) // cancelled before it is asked
        type("$a $b")
        assertEquals(1, ai.inputs.size)
    }

    @Test
    fun `taking the correction asks nothing more`() {
        val draft = "$a $b They are going to bring their own snaks."
        type("$a $b")
        type(draft)
        assertEquals("$a $b $c", vm.proofreadHint.value?.corrected)
        type("$a $b $c") // the writer took it
        assertEquals(2, ai.inputs.size)
        assertNull(vm.proofreadHint.value)
        type("$a $b $c Okay then, see you there.")
        assertEquals("Okay then, see you there.", ai.inputs.last())
    }

    @Test
    fun `a trailing space asks nothing`() {
        type("$a $b")
        type("$a $b ")
        assertEquals(1, ai.inputs.size)
    }

    @Test
    fun `a cut-off answer for a window is dropped and not marked clean`() {
        type("$a $b")
        ai.fixes = emptyMap()
        val long = "They are going to bring their own snacks and drinks for everyone."
        // An answer far shorter than the window: AiResultGuard drops it.
        val cut = object : OnDeviceAi by ai {
            override suspend fun proofread(text: String): String? {
                ai.inputs += text
                return "They are"
            }
        }
        GeminiManager.onDeviceAi = cut
        type("$a $b $long")
        assertNull(vm.proofreadHint.value)
        GeminiManager.onDeviceAi = ai
        type("$a $b $long ")
        // Not clean, so the next check still covers that sentence.
        assertEquals(long, ai.inputs.last())
    }

    // --- the clean-text memory is dropped whenever a gate closes -------------------

    @Test
    fun `a new editor starts from the whole draft again`() {
        type("$a $b")
        vm.onEditorStarted(null, "", plain)
        type("$a $b $c")
        assertEquals(listOf("$a $b", "$a $b $c"), ai.inputs)
    }

    @Test
    fun `a sensitive editor drops it and sends nothing`() {
        type("$a $b")
        vm.onEditorStarted(null, "", plain or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        type("$a $b $c")
        assertEquals(1, ai.inputs.size)
        vm.onEditorStarted(null, "", plain)
        type("$a $b $c")
        assertEquals(listOf("$a $b", "$a $b $c"), ai.inputs)
    }

    @Test
    fun `turning the setting off drops it`() {
        type("$a $b")
        vm.setProofreadEnabled(false)
        type("$a $b $c")
        assertEquals(1, ai.inputs.size)
        vm.setProofreadEnabled(true)
        type("$a $b $c ")
        assertEquals(listOf("$a $b", "$a $b $c "), ai.inputs)
    }

    @Test
    fun `the twin privacy block drops it`() {
        type("$a $b")
        vm.applyTwinPrivacyBlock(true)
        type("$a $b $c")
        assertEquals(1, ai.inputs.size)
        vm.onEditorStarted(null, "", plain) // a new editor lifts the block
        type("$a $b $c ")
        assertEquals(listOf("$a $b", "$a $b $c "), ai.inputs)
    }

    @Test
    fun `text shorter than the minimum drops it`() {
        type("$a $b")
        type("Hi")
        type("$a $b $c")
        assertEquals(listOf("$a $b", "$a $b $c"), ai.inputs)
    }

    // --- LAT-003: a long first check goes in short chunks ---------------------------

    private val longDraft = (1..16).joinToString(" ") {
        "I recieve the mesage number $it from Dana yesterday and replyed to it right away."
    }

    @Test
    fun `a long first check is sent in chunks and the answers are joined`() {
        type(longDraft)
        assertEquals(true, ai.inputs.size >= 3)
        assertEquals(true, ai.inputs.all { it.length <= ProofreadChunks.TARGET_CHARS + 90 })
        val hint = vm.proofreadHint.value
        assertNotNull(hint)
        assertEquals(longDraft, hint!!.original)
        assertEquals(longDraft.replace("recieve", "receive").replace("mesage", "message"), hint.corrected)
        assertEquals(32, hint.correctionsCount)
    }

    @Test
    fun `a long draft that checks clean is remembered, then only the new sentence is sent`() {
        val clean = longDraft.replace("recieve", "receive").replace("mesage", "message")
        type(clean)
        assertNull(vm.proofreadHint.value)
        val before = ai.inputs.size
        type("$clean They are going to bring their own snacks.")
        assertEquals(listOf("They are going to bring their own snacks."), ai.inputs.drop(before))
    }

    @Test
    fun `a chunk with no answer gives no hint and nothing is marked clean`() {
        val clean = longDraft.replace("recieve", "receive").replace("mesage", "message")
        var call = 0
        val flaky = object : OnDeviceAi by ai {
            override suspend fun proofread(text: String): String? {
                ai.inputs += text
                return if (++call == 2) "x" else text
            }
        }
        GeminiManager.onDeviceAi = flaky
        type(clean)
        assertNull(vm.proofreadHint.value)
        GeminiManager.onDeviceAi = ai
        val before = ai.inputs.size
        type("$clean More words here to check.")
        // Not clean: the whole draft again, in chunks.
        assertEquals(true, ai.inputs.drop(before).size >= 3)
    }

    @Test
    fun `a gate closing between chunks stops the remaining chunks`() {
        var call = 0
        val closing = object : OnDeviceAi by ai {
            override suspend fun proofread(text: String): String? {
                ai.inputs += text
                if (++call == 1) GeminiManager.privacyBlocked = true
                return text
            }
        }
        GeminiManager.onDeviceAi = closing
        type(longDraft)
        assertEquals(1, ai.inputs.size)
        assertNull(vm.proofreadHint.value)
    }
}
