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
import io.github.daddymean.agentickeyboard.util.OnDeviceEngineKind
import io.github.daddymean.agentickeyboard.util.OnDeviceTone
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Keystroke-to-suggestion cost of the as-you-type proofread (LAT-001).
 *
 * Three parts, printed for a human (the numbers vary by machine; nothing is asserted):
 *
 * 1. Per-keystroke work on the main thread: `setInputText` at several draft lengths.
 * 2. What one proofread sends to the model: a writer types six sentences, pauses after
 *    each, and takes the correction. Records how many calls and how many characters the
 *    model is given.
 * 3. That turned into seconds with a measured model cost. Local Gemma 4 E2B on the box
 *    CPU (LiteRT-LM 0.19.1, the app's proofread prompt and sampler, 4 threads) took
 *    0.8 s for 60 characters, 1.4 s for 148, 3.0 s for 303 and 5.8 s for 600: about
 *    0.35 s plus 9 ms per character. Box CPU, not a phone; the phone is `not_run`.
 *
 * The debounce is virtual time (the looper clock), so it is exact; the model call is a fake.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProofreadLatencyBenchmark {

    private class RecordingAi : OnDeviceAi {
        override val status = MutableStateFlow(OnDeviceAiStatus.AVAILABLE)
        override val promptStatus = status
        val inputLengths = mutableListOf<Int>()
        private val typos = mapOf(
            "recieve" to "receive", "mesage" to "message", "replyed" to "replied", "meating" to "meeting",
            "becuase" to "because", "apointment" to "appointment", "snaks" to "snacks", "definately" to "definitely",
            "untill" to "until", "practise" to "practice", "erly" to "early", "photoes" to "photos", "grate" to "great",
            "shure" to "sure", "wether" to "whether", "frist" to "first"
        )

        override fun plannedTaskEngine() = OnDeviceEngineKind.NANO
        override suspend fun proofread(text: String): String? {
            inputLengths += text.length
            return typos.entries.fold(text) { acc, (bad, good) -> acc.replace(bad, good) }
        }
        override suspend fun rewrite(text: String, tone: OnDeviceTone): String? = null
        override suspend fun summarize(text: String): String? = null
        override suspend fun generate(prompt: String): String? = null
    }

    private val sentences = listOf(
        "I recieve the mesage yesterday and replyed to it right away.",
        "We was thinking about moving the meating to thursday becuase of the apointment.",
        "Their going to bring there own snaks, which is definately a good idea.",
        "Please let me know if you can make it, I dont want to book untill I know.",
        "The kids has soccer practise at five thirty so we will need to leave erly.",
        "Thanks for sending the photoes, they look grate and the family loved them."
    )

    private val longDraft = listOf(
        "I recieve the mesage from Dana yesterday and replyed to it right away.",
        "We was thinking about moving the meating to thursday becuase of the dentist.",
        "Their going to bring there own snaks to the park on saturday.",
        "Please let me know if you can make it, I dont want to book untill I know.",
        "The kids has soccer practise at five thirty so we will need to leave erly.",
        "Thanks for sending the photoes of the garden, they look grate.",
        "Im not shure wether the hardware store is open on sunday, so I will call frist.",
        "Can you pick up some milk, eggs and bread on you're way home tonight?",
        "My sister Maria are comming to visit next month with her two dogs.",
        "The plumber said he would of fixed the leak by now but he ran out of parts.",
        "Its been a long week and I realy need a quite weekend at home.",
        "Grandma's birthday dinner is at seven, dont forget to bring the cake from the bakery.",
        "He dont like the new schedual because it start so early in the morning.",
        "We recieved the invoice for the roof repair and it was higher then expected.",
        "Could you please send me the adress of the restraunt before friday afternoon?",
        "The train was delayed by forty minutes so I missed the begining of the movie."
    )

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
        vm.onEditorStarted(null, "", InputType.TYPE_CLASS_TEXT)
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
            Thread.sleep(6)
            left -= step
        }
        repeat(6) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(6)
        }
    }

    @Test
    fun benchmarkPerKeystrokeAndModelInput() {
        // 1. setInputText cost on the calling thread, one appended character at a time.
        val base = sentences.joinToString(" ")
        for (length in listOf(60, 300, 1_000, 4_000)) {
            val seed = generateSequence(base) { "$it $base" }.first { it.length >= length }.take(length)
            vm.setInputText(seed)
            advance(50)
            repeat(40) { vm.setInputText(seed + "x".repeat(it + 1)) } // warm-up
            val ns = LongArray(200)
            for (i in ns.indices) {
                val t = seed + "y".repeat(i + 1)
                val start = System.nanoTime()
                vm.setInputText(t)
                ns[i] = System.nanoTime() - start
            }
            ns.sort()
            println(
                "LAT-001 setInputText at $length chars: p50 ${"%.3f".format(ns[100] / 1e6)} ms, " +
                    "p95 ${"%.3f".format(ns[189] / 1e6)} ms (Robolectric, box JVM)"
            )
            advance(1_500)
            ai.inputLengths.clear()
            vm.setInputText("")
            advance(50)
        }

        // 1b. Pipeline cost with an instant model: virtual time from the last keystroke to the hint.
        vm.setInputText("")
        advance(100)
        vm.setInputText("I recieve the mesage yesterday and replyed to it")
        var waited = 0L
        while (vm.proofreadHint.value == null && waited < 5_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            Thread.sleep(4)
            waited += 10
        }
        println("LAT-001 last keystroke to hint with an instant model: ~$waited ms of looper time (debounce ${io.github.daddymean.agentickeyboard.util.ProofreadPolicy.NANO_DEBOUNCE_MS} ms)")
        vm.setInputText("")
        advance(100)

        // 2. Six sentences, a pause after each, the correction taken each time.
        ai.inputLengths.clear()
        var text = ""
        for (sentence in sentences) {
            text = if (text.isEmpty()) "" else "$text "
            for (c in sentence) {
                text += c
                vm.setInputText(text)
                advance(100) // fast typist, about 10 characters a second
            }
            advance(1_200) // pause: debounce 0.7 s, then the (fake, instant) model
            val hint = vm.proofreadHint.value
            if (hint != null) {
                text = hint.corrected // the writer takes the correction
                vm.setInputText(text)
                advance(1_200) // the corrected text is checked again
            }
        }
        val calls = ai.inputLengths.size
        val chars = ai.inputLengths.sum()
        val seconds = ai.inputLengths.sumOf { MODEL_FIXED_S + MODEL_S_PER_CHAR * it }
        val last = ai.inputLengths.lastOrNull() ?: 0
        println(
            "LAT-001 six sentences, pause after each, correction taken: $calls model calls, $chars chars sent " +
                "(per call ${chars / maxOf(calls, 1)}), longest call $last chars; " +
                "estimated Gemma time ${"%.1f".format(seconds)} s total, " +
                "${"%.1f".format(MODEL_FIXED_S + MODEL_S_PER_CHAR * last)} s for the last call; " +
                "per-call sizes ${ai.inputLengths}"
        )
        // 3. The first check of a long pasted draft (no clean text yet): what the model is given per call.
        vm.setInputText("")
        advance(100)
        ai.inputLengths.clear()
        val pasted = longDraft.joinToString(" ")
        vm.setInputText(pasted)
        advance(2_500)
        val sizes = ai.inputLengths.toList()
        println(
            "LAT-003 first check of a pasted ${pasted.length}-char draft: ${sizes.size} model call(s), sizes $sizes; " +
                "longest uninterruptible call estimate ${"%.1f".format(MODEL_FIXED_S + MODEL_S_PER_CHAR * (sizes.maxOrNull() ?: 0))} s, " +
                "total estimate ${"%.1f".format(sizes.sumOf { MODEL_FIXED_S + MODEL_S_PER_CHAR * it })} s " +
                "(Gemma 20 s timeout: a phone at half the box speed passes it above about ${(20.0 / 2 - MODEL_FIXED_S) / MODEL_S_PER_CHAR} chars)"
        )

        val lastEstimate = MODEL_FIXED_S + MODEL_S_PER_CHAR * last
        println(
            "LAT-001 keystroke-to-suggestion for the last pause, Nano debounce 0.7 s + Gemma model estimate: " +
                "${"%.1f".format(0.7 + lastEstimate)} s (Gemma path adds 1.8 s more debounce: " +
                "${"%.1f".format(2.5 + lastEstimate)} s)"
        )
    }

    private companion object {
        const val MODEL_FIXED_S = 0.35
        const val MODEL_S_PER_CHAR = 0.009
    }
}
