package io.github.daddymean.agentickeyboard.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files

class DiagnosticsStoreTest {
    private lateinit var store: DiagnosticsStore

    @Before
    fun setUp() {
        store = DiagnosticsStore(Files.createTempDirectory("diagnostics-test").toFile())
    }

    @Test
    fun storedCrashKeepsNoUserTextAndRotates() {
        val secret = "user typed: hunter2-SECRET-otp-4417"
        val record = CrashScrubber.toRecord(
            IllegalStateException(secret),
            "1.0 (2)",
            "Android 15 (SDK 35)",
            timestampEpochMs = 1000L
        )
        store.recordCrash(record)
        val loaded = store.listCrashes()
        assertEquals(1, loaded.size)
        assertEquals(record, loaded.single())
        assertFalse(loaded.single().toStoredString().contains(secret))
        assertFalse(loaded.single().stack.contains(secret))

        repeat(DiagnosticsStore.MAX_CRASHES + 5) { i ->
            store.recordCrash(
                CrashRecord(
                    timestampEpochMs = 2000L + i,
                    exceptionClass = "java.lang.RuntimeException",
                    stack = "java.lang.RuntimeException\n  at Foo.bar(Foo.kt:1)\n",
                    appVersion = "1.0 (2)",
                    osVersion = "Android 15 (SDK 35)"
                )
            )
        }
        val all = store.listCrashes()
        assertEquals(DiagnosticsStore.MAX_CRASHES, all.size)
        assertTrue(all.none { it.timestampEpochMs == 1000L })
        assertEquals((2000L + 5 until 2000L + DiagnosticsStore.MAX_CRASHES + 5).toList().reversed(), all.map { it.timestampEpochMs })
    }

    @Test
    fun clearRemovesCrashesAndSamplesButKeepsTheSession() {
        store.recordSessionStart(nowEpochMs = 10_000L, elapsedRealtimeMs = 1_000L)
        store.recordCrash(
            CrashRecord(1L, "java.lang.RuntimeException", "java.lang.RuntimeException\n", "1.0", "Android 15")
        )
        store.addSample(MetricSample(10_000L, 0L, 5L, 80, false))
        val before = store.snapshot(20_000L, elapsedRealtimeMs = 6_000L, processCpuMs = 50L, battery = null)
        assertEquals(1, before.sessionCount)
        assertEquals(5_000L, before.sessionElapsedMs)

        store.clear()
        assertTrue(store.listCrashes().isEmpty())
        assertTrue(store.listSamples().isEmpty())

        val after = store.snapshot(30_000L, elapsedRealtimeMs = 8_000L, processCpuMs = 70L, battery = null)
        assertEquals(1, after.sessionCount)
        assertEquals(7_000L, after.sessionElapsedMs)
    }

    @Test
    fun samplesCapAndSessionLifetimeRollForward() {
        store.recordSessionStart(nowEpochMs = 1L, elapsedRealtimeMs = 100L)
        store.snapshot(2L, elapsedRealtimeMs = 1_100L, processCpuMs = 10L, battery = null)
        // New process: previous 1000ms session is added to lifetime.
        store.recordSessionStart(nowEpochMs = 3L, elapsedRealtimeMs = 0L)
        val snap = store.snapshot(4L, elapsedRealtimeMs = 250L, processCpuMs = 20L, battery = null)
        assertEquals(2, snap.sessionCount)
        assertEquals(250L, snap.sessionElapsedMs)
        assertEquals(1_250L, snap.lifetimeSessionMs)

        repeat(DiagnosticsStore.MAX_SAMPLES + 3) { i ->
            store.addSample(MetricSample(i.toLong(), i.toLong(), 1L, 50, false))
        }
        val samples = store.listSamples()
        assertEquals(DiagnosticsStore.MAX_SAMPLES, samples.size)
        assertEquals(3L, samples.first().timestampEpochMs)
        assertEquals((DiagnosticsStore.MAX_SAMPLES + 2).toLong(), samples.last().timestampEpochMs)
    }
}
