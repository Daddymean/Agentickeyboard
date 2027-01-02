package io.github.daddymean.agentickeyboard.dictation

import android.text.InputType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Regression tests for the PR #274 review findings on dictation. */
class DictationReviewFixesTest {

    /**
     * A recorder whose read blocks until [stop] and then returns a full chunk of audio,
     * i.e. the read completes after stop/cancel has already wiped the buffer.
     */
    private class LateReadRecorder(private val releaseCount: AtomicInteger) : Pcm16kRecorder {
        val entered = CountDownLatch(1)
        private val unblock = CountDownLatch(1)

        override fun read(buffer: FloatArray, size: Int): Int {
            entered.countDown()
            unblock.await(5, TimeUnit.SECONDS)
            // Give stop/cancel time to wipe before this read returns.
            Thread.sleep(50)
            for (i in 0 until size) buffer[i] = 0.5f
            return size
        }

        override fun stop() {
            unblock.countDown()
        }

        override fun release() {
            releaseCount.incrementAndGet()
            unblock.countDown()
        }
    }

    private fun assertBufferStaysWiped(capture: DictationAudioCapture) {
        val deadline = System.currentTimeMillis() + 1_500
        while (System.currentTimeMillis() < deadline) {
            assertEquals("audio was written back after the wipe", 0, capture.capturedSampleCount)
            Thread.sleep(10)
        }
    }

    @Test
    fun cancelDiscardsAReadThatReturnsAfterTheWipe() {
        val recorder = LateReadRecorder(AtomicInteger(0))
        val capture = DictationAudioCapture(openRecorder = { recorder })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            assertTrue(capture.start(scope))
            assertTrue(recorder.entered.await(2, TimeUnit.SECONDS))
            capture.cancel()
            assertBufferStaysWiped(capture)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun stopAndDrainDiscardsAReadThatReturnsAfterTheWipe() {
        val recorder = LateReadRecorder(AtomicInteger(0))
        val capture = DictationAudioCapture(openRecorder = { recorder })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            assertTrue(capture.start(scope))
            assertTrue(recorder.entered.await(2, TimeUnit.SECONDS))
            val drained = capture.stopAndDrain()
            assertTrue(drained.all { it == 0f })
            assertBufferStaysWiped(capture)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun durationCapReleasesTheRecorder() {
        val releases = AtomicInteger(0)
        val capture = DictationAudioCapture(
            openRecorder = {
                object : Pcm16kRecorder {
                    override fun read(buffer: FloatArray, size: Int): Int {
                        for (i in 0 until size) buffer[i] = 0.3f
                        return size
                    }
                    override fun stop() {}
                    override fun release() {
                        releases.incrementAndGet()
                    }
                }
            },
            maxSamples = 2_000
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            assertTrue(capture.start(scope))
            val deadline = System.currentTimeMillis() + 2_000
            while (releases.get() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(5)
            assertEquals(1, releases.get())
            assertEquals(2_000, capture.capturedSampleCount)
        } finally {
            capture.cancel()
            scope.cancel()
        }
    }

    @Test
    fun dictationSettingOffBlocksGateAndCoordinatorBeforeOpeningTheMicrophone() {
        val text = InputType.TYPE_CLASS_TEXT
        val disabled = DictationPrivacyGate.evaluate(
            text, 0,
            audioMode = 0,
            hasRecordPermission = true,
            modelStaged = true,
            dictationEnabled = false
        )
        assertFalse(disabled.allowed)
        assertEquals(DictationBlockReason.DICTATION_DISABLED, disabled.blockReason)

        val opens = AtomicInteger(0)
        val capture = DictationAudioCapture(openRecorder = {
            opens.incrementAndGet()
            null
        })
        val engine = ParakeetDictationEngine(object : ParakeetWindowDecoder {
            override fun decodeWindow(samples16k: FloatArray) = WindowTranscript("")
        })
        val coordinator = OfflineDictationCoordinator(capture, engine)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val outcome = coordinator.start(
                DictationSource.KEYBOARD,
                DictationGateResult(allowed = true),
                scope,
                dictationEnabled = false
            )
            assertEquals(DictationOutcome.Blocked(DictationBlockReason.DICTATION_DISABLED), outcome)
            assertEquals(0, opens.get())
            assertEquals(DictationState.Idle, coordinator.state.value)
        } finally {
            scope.cancel()
            engine.close()
        }
    }

    @Test
    fun sourceManifestRemovesDataSyncPermission() {
        val source = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
            .first { it.isFile }.readText()
        val pattern = Regex(
            """<uses-permission\s+android:name="android\.permission\.FOREGROUND_SERVICE_DATA_SYNC"\s+tools:node="remove"\s*/>"""
        )
        assertTrue(pattern.containsMatchIn(source))
    }
}
