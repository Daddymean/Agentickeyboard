package io.github.daddymean.agentickeyboard.diagnostics

import java.util.IdentityHashMap

/**
 * Turns a throwable into a crash record that is safe to keep on the phone.
 *
 * Exception messages, [Throwable.toString] and [Throwable.localizedMessage]
 * often contain typed text, field values or file paths. Those are dropped.
 * The record keeps the exception class name, source-file stack frames, and
 * the app / OS versions supplied by the caller. It never reads twin data.
 */
object CrashScrubber {
    private val SAFE_FILE = Regex("^[A-Za-z0-9_.\\$-]+\\.(kt|java|kts)$")
    private val SAFE_CLASS = Regex("^[A-Za-z_][A-Za-z0-9_\\.\\$]*$")

    const val MAX_FRAMES = 80
    const val MAX_CAUSES = 8
    const val MAX_STACK_CHARS = 16_384

    fun className(throwable: Throwable): String = sanitizeClass(throwable.javaClass.name)

    fun scrubStack(throwable: Throwable): String {
        val out = StringBuilder()
        val seen = IdentityHashMap<Throwable, Boolean>()
        var current: Throwable? = throwable
        var depth = 0
        while (current != null && depth < MAX_CAUSES && seen.put(current, true) == null) {
            if (depth > 0) out.append("Caused by: ")
            out.append(className(current)).append('\n')
            val frames = current.stackTrace
            val limit = minOf(frames.size, MAX_FRAMES)
            for (i in 0 until limit) {
                appendFrame(out, frames[i])
            }
            if (frames.size > MAX_FRAMES) {
                out.append("  … ").append(frames.size - MAX_FRAMES).append(" more\n")
            }
            current = current.cause
            depth++
        }
        if (out.length > MAX_STACK_CHARS) {
            return out.substring(0, MAX_STACK_CHARS)
        }
        return out.toString()
    }

    fun toRecord(
        throwable: Throwable,
        appVersion: String,
        osVersion: String,
        timestampEpochMs: Long
    ): CrashRecord = CrashRecord(
        timestampEpochMs = timestampEpochMs,
        exceptionClass = className(throwable),
        stack = scrubStack(throwable),
        appVersion = sanitizeVersion(appVersion),
        osVersion = sanitizeVersion(osVersion)
    )

    private fun appendFrame(out: StringBuilder, frame: StackTraceElement) {
        out.append("  at ").append(sanitizeClass(frame.className)).append('.')
            .append(sanitizeMethod(frame.methodName))
        val file = frame.fileName
        if (file != null && SAFE_FILE.matches(file)) {
            out.append('(').append(file).append(':').append(frame.lineNumber.coerceAtLeast(-2)).append(')')
        } else {
            out.append("(Unknown Source)")
        }
        out.append('\n')
    }

    private fun sanitizeClass(name: String): String =
        if (SAFE_CLASS.matches(name)) name else "UnknownException"

    private fun sanitizeMethod(name: String): String =
        if (name.isNotEmpty() && name.all { it.isLetterOrDigit() || it == '_' || it == '$' || it == '<' || it == '>' || it == '-' }) {
            name
        } else {
            "unknown"
        }

    /** Versions are short identifiers we generate; strip anything that looks like free text. */
    internal fun sanitizeVersion(value: String): String {
        val trimmed = value.trim()
        if (trimmed.length > 64) return trimmed.take(64)
        return trimmed.filter { it.isLetterOrDigit() || it in " ._+-()/" }
    }
}
