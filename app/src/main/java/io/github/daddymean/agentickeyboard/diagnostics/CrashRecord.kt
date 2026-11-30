package io.github.daddymean.agentickeyboard.diagnostics

/**
 * A locally stored crash. Only stack frames and app/OS versions — never an
 * exception message, typed text, field contents or twin data.
 */
data class CrashRecord(
    val timestampEpochMs: Long,
    val exceptionClass: String,
    val stack: String,
    val appVersion: String,
    val osVersion: String
) {
    fun toStoredString(): String = buildString {
        append("timestampEpochMs=").append(timestampEpochMs).append('\n')
        append("exceptionClass=").append(escapeLine(exceptionClass)).append('\n')
        append("appVersion=").append(escapeLine(appVersion)).append('\n')
        append("osVersion=").append(escapeLine(osVersion)).append('\n')
        append("stack:\n")
        append(stack)
        if (!stack.endsWith('\n')) append('\n')
    }

    companion object {
        fun fromStoredString(text: String): CrashRecord? {
            val lines = text.split('\n')
            if (lines.size < 5 || !lines[0].startsWith("timestampEpochMs=")) return null
            if (!lines[1].startsWith("exceptionClass=")) return null
            if (!lines[2].startsWith("appVersion=")) return null
            if (!lines[3].startsWith("osVersion=")) return null
            if (lines[4] != "stack:") return null
            val timestamp = lines[0].substringAfter("=").toLongOrNull() ?: return null
            val stack = lines.drop(5).joinToString("\n").let { if (it.endsWith('\n')) it else "$it\n" }
            return CrashRecord(
                timestampEpochMs = timestamp,
                exceptionClass = unescapeLine(lines[1].substringAfter("=")),
                appVersion = unescapeLine(lines[2].substringAfter("=")),
                osVersion = unescapeLine(lines[3].substringAfter("=")),
                stack = stack
            )
        }

        private fun escapeLine(value: String): String =
            value.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "")

        private fun unescapeLine(value: String): String =
            value.replace("\\n", "\n").replace("\\\\", "\\")
    }
}

data class BatteryReading(
    val percent: Int?,
    val status: String,
    val plugged: String,
    val temperatureC: Double?
) {
    companion object {
        const val STATUS_CHARGING = "charging"
        const val STATUS_DISCHARGING = "discharging"
        const val STATUS_FULL = "full"
        const val STATUS_NOT_CHARGING = "not_charging"
        const val STATUS_UNKNOWN = "unknown"

        const val PLUGGED_UNPLUGGED = "unplugged"
        const val PLUGGED_AC = "ac"
        const val PLUGGED_USB = "usb"
        const val PLUGGED_WIRELESS = "wireless"
        const val PLUGGED_UNKNOWN = "unknown"

        /**
         * Parses the extras of a sticky [android.content.Intent.ACTION_BATTERY_CHANGED]
         * broadcast. Those extras are device power state, not app text, and reading
         * the sticky intent needs no permission.
         *
         * Status/plugged integers match [android.os.BatteryManager] constants so this
         * stays unit-testable on the JVM.
         */
        fun fromSticky(
            level: Int,
            scale: Int,
            status: Int,
            plugged: Int,
            temperatureTenthsC: Int
        ): BatteryReading {
            val percent = if (level >= 0 && scale > 0) {
                ((level * 100L) / scale).toInt().coerceIn(0, 100)
            } else {
                null
            }
            val temp = if (temperatureTenthsC in -2000..2000) temperatureTenthsC / 10.0 else null
            return BatteryReading(
                percent = percent,
                status = when (status) {
                    2 -> STATUS_CHARGING
                    3 -> STATUS_DISCHARGING
                    4 -> STATUS_NOT_CHARGING
                    5 -> STATUS_FULL
                    else -> STATUS_UNKNOWN
                },
                plugged = when (plugged) {
                    0 -> PLUGGED_UNPLUGGED
                    1 -> PLUGGED_AC
                    2 -> PLUGGED_USB
                    4 -> PLUGGED_WIRELESS
                    else -> PLUGGED_UNKNOWN
                },
                temperatureC = temp
            )
        }
    }
}

data class MetricSample(
    val timestampEpochMs: Long,
    val sessionElapsedMs: Long,
    val processCpuMs: Long,
    val batteryPercent: Int?,
    val charging: Boolean?
) {
    fun toStoredLine(): String = listOf(
        timestampEpochMs.toString(),
        sessionElapsedMs.toString(),
        processCpuMs.toString(),
        batteryPercent?.toString() ?: "",
        when (charging) {
            true -> "1"
            false -> "0"
            null -> ""
        }
    ).joinToString("|")

    companion object {
        fun fromStoredLine(line: String): MetricSample? {
            val parts = line.split('|')
            if (parts.size != 5) return null
            val ts = parts[0].toLongOrNull() ?: return null
            val session = parts[1].toLongOrNull() ?: return null
            val cpu = parts[2].toLongOrNull() ?: return null
            val percent = parts[3].ifEmpty { null }?.toIntOrNull()
            val charging = when (parts[4]) {
                "1" -> true
                "0" -> false
                "" -> null
                else -> return null
            }
            return MetricSample(ts, session, cpu, percent, charging)
        }
    }
}

data class SessionSnapshot(
    val sessionCount: Int,
    val sessionElapsedMs: Long,
    val lifetimeSessionMs: Long,
    val processCpuMs: Long,
    val battery: BatteryReading?
)
