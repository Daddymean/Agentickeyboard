package io.github.daddymean.agentickeyboard.dictation

import android.text.InputType
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class DictationPrivacyAndLifecycleTest {

    @Test
    fun privacyGateBlocksSensitiveNoMicCallPermissionAndUnstagedModel() {
        val text = InputType.TYPE_CLASS_TEXT
        val password = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

        assertEquals(
            DictationBlockReason.SENSITIVE_EDITOR,
            DictationPrivacyGate.evaluate(password, 0, audioMode = 0, hasRecordPermission = true, modelStaged = true, dictationEnabled = true).blockReason
        )
        assertEquals(
            DictationBlockReason.SENSITIVE_EDITOR,
            DictationPrivacyGate.evaluate(text, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, audioMode = 0, hasRecordPermission = true, modelStaged = true, dictationEnabled = true).blockReason
        )
        assertEquals(
            DictationBlockReason.SENSITIVE_EDITOR,
            DictationPrivacyGate.evaluate(text, 0, privateImeOptions = "com.example.noPersonalizedLearning", audioMode = 0, hasRecordPermission = true, modelStaged = true, dictationEnabled = true).blockReason
        )
        assertEquals(
            DictationBlockReason.SENSITIVE_EDITOR,
            DictationPrivacyGate.evaluate(InputType.TYPE_CLASS_NUMBER, 0, hints = listOf("verification code"), audioMode = 0, hasRecordPermission = true, modelStaged = true, dictationEnabled = true).blockReason
        )
        assertEquals(
            DictationBlockReason.SENSITIVE_EDITOR,
            DictationPrivacyGate.evaluate(InputType.TYPE_NULL, 0, audioMode = 0, hasRecordPermission = true, modelStaged = true, dictationEnabled = true).blockReason
        )
        assertEquals(
            DictationBlockReason.SENSITIVE_EDITOR,
            DictationPrivacyGate.evaluate(text, 0, packageName = "com.termux", audioMode = 0, hasRecordPermission = true, modelStaged = true, dictationEnabled = true).blockReason
        )
        assertEquals(
            DictationBlockReason.NO_MICROPHONE_OPTION,
            DictationPrivacyGate.evaluate(text, 0, privateImeOptions = "nm", audioMode = 0, hasRecordPermission = true, modelStaged = true, dictationEnabled = true).blockReason
        )
        assertEquals(
            DictationBlockReason.NO_MICROPHONE_OPTION,
            DictationPrivacyGate.evaluate(text, 0, privateImeOptions = "com.google.android.inputmethod.latin.noMicrophoneKey", audioMode = 0, hasRecordPermission = true, modelStaged = true, dictationEnabled = true).blockReason
        )
        assertEquals(
            DictationBlockReason.VOICE_CALL_ACTIVE,
            DictationPrivacyGate.evaluate(text, 0, audioMode = 2, hasRecordPermission = true, modelStaged = true, dictationEnabled = true).blockReason
        )
        assertEquals(
            DictationBlockReason.PERMISSION_MISSING,
            DictationPrivacyGate.evaluate(text, 0, hasRecordPermission = false, audioMode = 0, modelStaged = true, dictationEnabled = true).blockReason
        )
        assertEquals(
            DictationBlockReason.MODEL_NOT_STAGED,
            DictationPrivacyGate.evaluate(text, 0, modelStaged = false, audioMode = 0, hasRecordPermission = true, dictationEnabled = true).blockReason
        )
        val allowed = DictationPrivacyGate.evaluate(text, 0, audioMode = 0, hasRecordPermission = true, modelStaged = true, dictationEnabled = true)
        assertTrue(allowed.allowed)
        assertNull(allowed.blockReason)
    }

    @Test
    fun lifecycleGuardsDurationPolicyAndWaveformWork() {
        assertTrue(DictationStartGuard.canStartNewDictation(DictationState.Idle, startPending = false))
        assertFalse(DictationStartGuard.canStartNewDictation(DictationState.Idle, startPending = true))
        assertFalse(DictationStartGuard.canStartNewDictation(DictationState.Recording(DictationSource.KEYBOARD)))
        assertFalse(DictationStartGuard.canStartNewDictation(DictationState.Transcribing))

        assertFalse(RecordingDurationPolicy.canTranscribe(7_999))
        assertTrue(RecordingDurationPolicy.canTranscribe(8_000))

        assertFalse(DictationCallGuard.isCallMode(0))
        assertTrue(DictationCallGuard.isCallMode(2))
        assertEquals(
            DictationCallGuard.CallDecision.TRANSCRIBE_CAPTURED,
            DictationCallGuard.decideOnIncomingCall(DictationState.Recording(DictationSource.KEYBOARD), 8_000)
        )
        assertEquals(
            DictationCallGuard.CallDecision.DISCARD_TOO_SHORT,
            DictationCallGuard.decideOnIncomingCall(DictationState.Recording(DictationSource.KEYBOARD), 4_000)
        )
        assertEquals(
            DictationCallGuard.CallDecision.LET_TRANSCRIPTION_FINISH,
            DictationCallGuard.decideOnIncomingCall(DictationState.Transcribing, 12_000)
        )

        val energy = WaveformEnergy()
        val speech = FloatArray(1365) { i -> if (i % 2 == 0) 0.25f else -0.25f }
        energy.push(speech)
        val bars = energy.snapshot()
        assertEquals(WaveformEnergy.BAR_COUNT, bars.size)
        assertTrue(bars.all { it in 0f..1f })
        assertTrue(bars.any { it > 0.1f })
        energy.reset()
        assertTrue(energy.snapshot().all { it == 0f })
    }

    @Test
    fun coordinatorHandlesRoundtripSensitiveBlockTooShortAndCancel() {
        val openCount = AtomicInteger(0)
        var pendingSamples = FloatArray(8_500) { 0.2f }
        var delivered = false
        val capture = DictationAudioCapture(
            openRecorder = {
                openCount.incrementAndGet()
                delivered = false
                object : Pcm16kRecorder {
                    override fun read(buffer: FloatArray, size: Int): Int {
                        if (!delivered) {
                            delivered = true
                            val n = minOf(size, pendingSamples.size)
                            System.arraycopy(pendingSamples, 0, buffer, 0, n)
                            return n
                        }
                        Thread.sleep(5)
                        return 0
                    }

                    override fun stop() {}
                    override fun release() {}
                }
            }
        )
        val engine = ParakeetDictationEngine(
            decoder = object : ParakeetWindowDecoder {
                override fun decodeWindow(samples16k: FloatArray): WindowTranscript =
                    WindowTranscript("hello world")
            },
            punctuationRestorer = NeuralPunctuationRestorer(
                object : WordPunctuationClassifier {
                    override fun classifyWords(cleanWords: List<String>): List<PunctLabel> =
                        listOf(PunctLabel.NONE, PunctLabel.PERIOD)
                }
            )
        )
        val coordinator = OfflineDictationCoordinator(capture, engine)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val blocked = coordinator.start(
                DictationSource.KEYBOARD,
                DictationPrivacyGate.evaluate(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, audioMode = 0, hasRecordPermission = true, modelStaged = true, dictationEnabled = true),
                scope,
                dictationEnabled = true
            )
            assertEquals(DictationOutcome.Blocked(DictationBlockReason.SENSITIVE_EDITOR), blocked)
            assertEquals(0, openCount.get())

            pendingSamples = FloatArray(1_365) { 0.2f }
            assertNull(coordinator.start(DictationSource.KEYBOARD, DictationGateResult(allowed = true), scope, dictationEnabled = true))
            waitForSamples(capture, 1_365)
            val shortOutcome = coordinator.stopAndTranscribe()
            assertEquals(DictationOutcome.TooShort, shortOutcome)
            assertEquals(DictationState.Idle, coordinator.state.value)

            pendingSamples = FloatArray(1_000) { 0.2f }
            val multiCapture = DictationAudioCapture(
                openRecorder = {
                    var left = 8_500
                    object : Pcm16kRecorder {
                        override fun read(buffer: FloatArray, size: Int): Int {
                            if (left <= 0) {
                                Thread.sleep(5)
                                return 0
                            }
                            val n = minOf(size, left)
                            for (i in 0 until n) buffer[i] = 0.2f
                            left -= n
                            return n
                        }

                        override fun stop() {}
                        override fun release() {}
                    }
                }
            )
            val fullCoord = OfflineDictationCoordinator(multiCapture, engine)
            assertNull(fullCoord.start(DictationSource.KEYBOARD, DictationGateResult(allowed = true), scope, dictationEnabled = true))
            waitForSamples(multiCapture, 8_000)
            val transcript = fullCoord.stopAndTranscribe(enablePunctuation = true)
            assertEquals(DictationOutcome.Transcript("Hello world."), transcript)
            assertEquals(DictationState.Idle, fullCoord.state.value)

            assertNull(fullCoord.start(DictationSource.KEYBOARD, DictationGateResult(allowed = true), scope, dictationEnabled = true))
            fullCoord.cancel()
            assertEquals(DictationState.Idle, fullCoord.state.value)
        } finally {
            scope.cancel()
            engine.close()
        }
    }

    @Test
    fun dictationPackageEnforcesZeroWhisperZeroNetworkAndNoPermissionRequests() {
        val dictationDir = listOf(
            File("src/main/java/io/github/daddymean/agentickeyboard/dictation"),
            File("app/src/main/java/io/github/daddymean/agentickeyboard/dictation")
        ).first { it.isDirectory }
        val files = dictationDir.listFiles { f -> f.isFile && f.extension == "kt" }.orEmpty()
        assertTrue("Expected dictation sources", files.size >= 7)

        val bannedImports = listOf(
            "import okhttp3",
            "import retrofit2",
            "import java.net",
            "import javax.net",
            "import dev.context",
            "agentickeyboard.twin.",
            "onnxruntime",
            "com.k2fsa.sherpa",
            "ai.desertant"
        )
        val bannedTokens = listOf("requestPermissions(", "WhisperLiteRt", "WhisperRecognizer")
        for (file in files) {
            val codeOnly = file.readText()
                .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
                .replace(Regex("//.*"), "")
            for (b in bannedImports) {
                assertFalse("${file.name} must not contain $b", codeOnly.contains(b))
            }
            for (t in bannedTokens) {
                assertFalse("${file.name} must not contain $t", codeOnly.contains(t))
            }
            assertFalse(
                "${file.name} must not import whisper packages",
                Regex("import\\s+.*whisper", RegexOption.IGNORE_CASE).containsMatchIn(codeOnly)
            )
        }
    }

    private fun waitForSamples(capture: DictationAudioCapture, target: Int) {
        val deadline = System.currentTimeMillis() + 2_000L
        while (capture.capturedSampleCount < target && System.currentTimeMillis() < deadline) {
            Thread.sleep(5)
        }
        assertTrue(
            "Timed out waiting for $target samples (got ${capture.capturedSampleCount})",
            capture.capturedSampleCount >= target
        )
    }
}
