package io.github.daddymean.agentickeyboard.dictation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ParakeetAndPunctuationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun tensorNpuDispatchGatesPrecompiledG5AtSdk37WithSdk36Fallback() {
        val g5Sdk37 = TensorNpuDispatch.resolveDispatch(
            socModel = "laguna",
            sdkInt = 37,
            hasCompilerPlugin = true,
            hasGpuOpenCl = true
        )
        assertEquals(TensorSoc.GOOGLE_TENSOR_G5, g5Sdk37.detectedSoc)
        assertEquals(TensorSoc.GOOGLE_TENSOR_G5, g5Sdk37.precompiledSoc)
        assertTrue(g5Sdk37.usePrecompiledEncoder)
        assertEquals(NpuExecutionPath.PRECOMPILED_NPU_AOT, g5Sdk37.orderedFallbacks.first())

        val g5Sdk36 = TensorNpuDispatch.resolveDispatch(
            socModel = "laguna",
            sdkInt = 36,
            hasCompilerPlugin = true,
            hasGpuOpenCl = true
        )
        assertEquals(TensorSoc.GOOGLE_TENSOR_G5, g5Sdk36.detectedSoc)
        assertNull(g5Sdk36.precompiledSoc)
        assertFalse(g5Sdk36.usePrecompiledEncoder)
        assertEquals(
            listOf(
                NpuExecutionPath.ON_DEVICE_JIT_AOT_NPU,
                NpuExecutionPath.GPU_OPENCL,
                NpuExecutionPath.CPU_XNNPACK
            ),
            g5Sdk36.orderedFallbacks
        )

        val nativeLibDir = tempFolder.newFolder("nativeLibs")
        val noBackupDir = tempFolder.newFolder("noBackup")
        File(nativeLibDir, TensorNpuDispatch.GOOGLE_TENSOR_DISPATCH_LIB).writeText("tensor")
        File(nativeLibDir, TensorNpuDispatch.GOOGLE_TENSOR_COMPILER_PLUGIN_LIB).writeText("plugin")
        File(nativeLibDir, "libLiteRtDispatch_Qualcomm.so").writeText("qcom")
        File(nativeLibDir, "libLiteRtDispatch_MediaTek.so").writeText("mtk")

        val staged = TensorNpuDispatch.stageGoogleTensorDispatchDir(nativeLibDir, noBackupDir)
        assertNotNull(staged)
        val names = staged!!.listFiles()!!.map { it.name }.sorted()
        assertEquals(
            listOf(
                TensorNpuDispatch.GOOGLE_TENSOR_COMPILER_PLUGIN_LIB,
                TensorNpuDispatch.GOOGLE_TENSOR_DISPATCH_LIB
            ),
            names
        )
        assertTrue(names.all { Files.isSymbolicLink(File(staged, it).toPath()) })
    }

    @Test
    fun parakeetWindowingRetryStitchingAndSingleModelAllowlist() {
        val total = ParakeetDictationEngine.SAMPLE_RATE_HZ * 8
        val windows = ParakeetDictationEngine.buildWindows(total)
        assertEquals(2, windows.size)
        assertEquals(AudioWindow(0, 80_000), windows[0])
        assertEquals(AudioWindow(48_000, 128_000), windows[1])

        val stitched = ParakeetDictationEngine.stitchTranscripts(
            listOf("I tested the offline mode,", "Offline mode works well")
        )
        assertEquals("I tested the offline mode, works well", stitched)

        val samples = FloatArray(total) { 0.1f }
        var callIndex = 0
        val engine = ParakeetDictationEngine(
            decoder = object : ParakeetWindowDecoder {
                override fun decodeWindow(samples16k: FloatArray): WindowTranscript {
                    callIndex++
                    return when (callIndex) {
                        1 -> WindowTranscript("") // blank on speech -> triggers widened retry
                        2 -> WindowTranscript("hello offline world")
                        else -> WindowTranscript("offline world today")
                    }
                }
            }
        )
        assertEquals("hello offline world today", engine.transcribe(samples))
        assertEquals(3, callIndex)

        val modelsDir = tempFolder.newFolder("models")
        File(modelsDir, "whisper_tiny.tflite").writeBytes(ByteArray(16))
        assertNull(ParakeetDictationEngine.findSingleParakeetModel(modelsDir, expectedSha256 = null))

        val parakeetFile = File(modelsDir, "parakeet_tdt_0.6b_v3_int8.tflite")
        parakeetFile.writeBytes(ByteArray(32))
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(parakeetFile.readBytes()).joinToString("") { "%02x".format(it) }
        // Name alone is not enough: no checksum, or a wrong one, rejects the file.
        assertNull(ParakeetDictationEngine.findSingleParakeetModel(modelsDir, expectedSha256 = null))
        assertNull(ParakeetDictationEngine.findSingleParakeetModel(modelsDir, expectedSha256 = "0".repeat(64)))
        assertEquals(parakeetFile, ParakeetDictationEngine.findSingleParakeetModel(modelsDir, expectedSha256 = digest))
    }

    @Test
    fun neuralPunctuationRestorerPreservesWordsReconcilesCasingAndWindowsLongText() {
        val restorer = NeuralPunctuationRestorer(
            object : WordPunctuationClassifier {
                override fun classifyWords(cleanWords: List<String>): List<PunctLabel> =
                    cleanWords.mapIndexed { idx, w ->
                        when {
                            w.equals("why", ignoreCase = true) -> PunctLabel.NONE
                            w.equals("wait", ignoreCase = true) -> PunctLabel.COMMA
                            w.equals("now", ignoreCase = true) -> PunctLabel.QUESTION
                            idx == cleanWords.lastIndex -> PunctLabel.PERIOD
                            else -> PunctLabel.NONE
                        }
                    }
            }
        )

        val input = "wait. Because I and BLE use litert on alterego and agentickeyboard now"
        val restored = restorer.restore(input, customVocabulary = listOf("Alterego", "Agentickeyboard"))
        assertEquals("Wait, because I and BLE use litert on Alterego and Agentickeyboard now?", restored)

        val inputWordCount = input.trim().split(Regex("\\s+")).size
        val outputWordCount = restored.trim().split(Regex("\\s+")).size
        assertEquals(inputWordCount, outputWordCount)

        // Mixed-case identifier preserved directly without custom vocabulary entry.
        val mixedCase = restorer.restore("LiteRT runs on NPU I'm ready")
        assertTrue(mixedCase.startsWith("LiteRT "))
        assertTrue(mixedCase.contains("NPU"))
        assertTrue(mixedCase.contains("I'm"))

        // Windowing across > 96 words preserves exact count and calls multiple windows.
        val windowCalls = mutableListOf<Int>()
        val longRestorer = NeuralPunctuationRestorer(
            object : WordPunctuationClassifier {
                override fun classifyWords(cleanWords: List<String>): List<PunctLabel> {
                    windowCalls.add(cleanWords.size)
                    return List(cleanWords.size) { PunctLabel.NONE }
                }
            }
        )
        val longText = (1..120).joinToString(" ") { "word$it" }
        val longOut = longRestorer.restore(longText)
        assertTrue("Expected sliding windows across 120 words", windowCalls.size >= 2)
        assertEquals(120, longOut.split(Regex("\\s+")).size)
    }
}
