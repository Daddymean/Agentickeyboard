package io.github.daddymean.agentickeyboard.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashScrubberTest {

    @Test
    fun crashRecordHoldsNoUserText() {
        val secret = "user typed: hunter2-SECRET-otp-4417 and field=ssn:123-45-6789"
        val cause = IllegalArgumentException("while parsing \"$secret\"")
        val crash = NoisyException(secret, cause)

        val record = CrashScrubber.toRecord(
            crash,
            appVersion = "1.0 (2)",
            osVersion = "Android 15 (SDK 35)",
            timestampEpochMs = 1_700_000_000_000L
        )

        val stored = record.toStoredString()
        assertNoUserText(record.stack, secret)
        assertNoUserText(record.exceptionClass, secret)
        assertNoUserText(record.appVersion, secret)
        assertNoUserText(record.osVersion, secret)
        assertNoUserText(stored, secret)
        assertFalse(stored.contains(crash.toString()))
        assertFalse(stored.contains(crash.localizedMessage!!))

        assertEquals("io.github.daddymean.agentickeyboard.diagnostics.CrashScrubberTest\$NoisyException", record.exceptionClass)
        assertTrue(record.stack.startsWith(record.exceptionClass + "\n"))
        assertTrue(record.stack.contains("Caused by: java.lang.IllegalArgumentException\n"))
        assertTrue(record.stack.contains("CrashScrubberTest"))
        assertEquals("1.0 (2)", record.appVersion)
        assertEquals("Android 15 (SDK 35)", record.osVersion)
        assertEquals(1_700_000_000_000L, record.timestampEpochMs)

        val roundTrip = CrashRecord.fromStoredString(stored)
        requireNotNull(roundTrip)
        assertEquals(record, roundTrip)
        assertNoUserText(roundTrip.toStoredString(), secret)
    }

    @Test
    fun unsafeFileNamesAreDroppedFromFrames() {
        val frame = StackTraceElement(
            "io.github.daddymean.agentickeyboard.Foo",
            "bar",
            "/storage/emulated/0/Download/typed-note.txt",
            12
        )
        val crash = Throwable("ignore me")
        crash.stackTrace = arrayOf(frame)
        val stack = CrashScrubber.scrubStack(crash)
        assertFalse(stack.contains("typed-note"))
        assertFalse(stack.contains("Download"))
        assertFalse(stack.contains("ignore me"))
        assertTrue(stack.contains("at io.github.daddymean.agentickeyboard.Foo.bar(Unknown Source)"))
    }

    @Test
    fun causeCyclesDoNotLoopForever() {
        val a = RuntimeException("alpha-secret")
        val b = RuntimeException("beta-secret")
        a.initCause(b)
        b.initCause(a)
        val stack = CrashScrubber.scrubStack(a)
        assertFalse(stack.contains("alpha-secret"))
        assertFalse(stack.contains("beta-secret"))
        assertTrue(stack.contains("java.lang.RuntimeException"))
        assertEquals(1, Regex("Caused by:").findAll(stack).count())
    }

    private fun assertNoUserText(haystack: String, secret: String) {
        assertFalse(haystack, haystack.contains(secret))
        for (token in listOf("hunter2-SECRET-otp-4417", "ssn:123-45-6789", "user typed:")) {
            assertFalse("leaked '$token' in:\n$haystack", haystack.contains(token))
        }
    }

    /** [toString] and [getLocalizedMessage] deliberately leak the user text. */
    private class NoisyException(message: String, cause: Throwable) : RuntimeException(message, cause) {
        override fun toString(): String = "NoisyException:$message"
        override fun getLocalizedMessage(): String = "localized:$message"
    }
}
