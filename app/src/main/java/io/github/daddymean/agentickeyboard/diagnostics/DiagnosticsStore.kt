package io.github.daddymean.agentickeyboard.diagnostics

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * App-private crash records and session health samples. Everything lives under
 * [Context.getFilesDir]/diagnostics, which is excluded from backup by the
 * existing data-extraction rules. Nothing is uploaded.
 */
class DiagnosticsStore(private val root: File) {
    private val lock = ReentrantLock()
    private val crashesDir get() = File(root, CRASHES_DIR)
    private val samplesFile get() = File(root, SAMPLES_FILE)
    private val stateFile get() = File(root, STATE_FILE)

    fun recordCrash(record: CrashRecord, nowEpochMs: Long = record.timestampEpochMs) {
        lock.withLock {
            crashesDir.mkdirs()
            val name = "crash-${record.timestampEpochMs}-${System.nanoTime()}.txt"
            val file = File(crashesDir, name)
            val body = record.toStoredString()
            val trimmed = if (body.length > MAX_CRASH_CHARS) body.take(MAX_CRASH_CHARS) else body
            file.writeText(trimmed)
            expireCrashesLocked(nowEpochMs)
            rotateCrashesLocked()
        }
    }

    fun listCrashes(nowEpochMs: Long = System.currentTimeMillis()): List<CrashRecord> = lock.withLock {
        expireCrashesLocked(nowEpochMs)
        val files = crashesDir.listFiles()?.sortedByDescending { it.name }.orEmpty()
        files.mapNotNull { file ->
            runCatching { CrashRecord.fromStoredString(file.readText()) }.getOrNull()
        }
    }

    /** Drops crash records older than [CRASH_TTL_MS]. Called on write, list, and process start. */
    fun expireCrashes(nowEpochMs: Long) {
        lock.withLock { expireCrashesLocked(nowEpochMs) }
    }

    fun recordSessionStart(nowEpochMs: Long, elapsedRealtimeMs: Long) {
        lock.withLock {
            root.mkdirs()
            val previous = readStateLocked()
            val completed = previous.lifetimeSessionMs + previous.lastKnownSessionElapsedMs
            writeStateLocked(
                SessionState(
                    sessionCount = previous.sessionCount + 1,
                    lifetimeSessionMs = completed,
                    startElapsedRealtimeMs = elapsedRealtimeMs,
                    startEpochMs = nowEpochMs,
                    lastKnownSessionElapsedMs = 0L
                )
            )
        }
    }

    fun snapshot(
        nowEpochMs: Long,
        elapsedRealtimeMs: Long,
        processCpuMs: Long,
        battery: BatteryReading?
    ): SessionSnapshot = lock.withLock {
        val state = readStateLocked()
        val start = if (state.sessionCount == 0) {
            val fresh = SessionState(
                sessionCount = 1,
                lifetimeSessionMs = 0L,
                startElapsedRealtimeMs = elapsedRealtimeMs,
                startEpochMs = nowEpochMs,
                lastKnownSessionElapsedMs = 0L
            )
            writeStateLocked(fresh)
            fresh
        } else {
            state
        }
        val elapsed = (elapsedRealtimeMs - start.startElapsedRealtimeMs).coerceAtLeast(0L)
        writeStateLocked(start.copy(lastKnownSessionElapsedMs = elapsed))
        SessionSnapshot(
            sessionCount = start.sessionCount,
            sessionElapsedMs = elapsed,
            lifetimeSessionMs = start.lifetimeSessionMs + elapsed,
            processCpuMs = processCpuMs,
            battery = battery
        )
    }

    fun addSample(sample: MetricSample) {
        lock.withLock {
            root.mkdirs()
            val existing = readSamplesLocked()
            val next = (existing + sample).takeLast(MAX_SAMPLES)
            samplesFile.writeText(next.joinToString("\n") { it.toStoredLine() } + "\n")
        }
    }

    fun listSamples(): List<MetricSample> = lock.withLock { readSamplesLocked() }

    /** Deletes crash records, health samples, and session state (count and lifetime). */
    fun clear() {
        lock.withLock {
            crashesDir.listFiles()?.forEach { it.delete() }
            samplesFile.delete()
            stateFile.delete()
        }
    }

    private fun expireCrashesLocked(nowEpochMs: Long) {
        val cutoff = nowEpochMs - CRASH_TTL_MS
        crashesDir.listFiles()?.forEach { file ->
            val timestamp = runCatching { CrashRecord.fromStoredString(file.readText()) }.getOrNull()?.timestampEpochMs
                ?: file.name.removePrefix("crash-").substringBefore('-').toLongOrNull()
            if (timestamp != null && timestamp < cutoff) file.delete()
        }
    }

    private fun rotateCrashesLocked() {
        val files = crashesDir.listFiles()?.sortedBy { it.name }.orEmpty()
        val overflow = files.size - MAX_CRASHES
        if (overflow > 0) {
            files.take(overflow).forEach { it.delete() }
        }
    }

    private fun readSamplesLocked(): List<MetricSample> {
        if (!samplesFile.isFile) return emptyList()
        return samplesFile.readLines().mapNotNull { line ->
            if (line.isBlank()) null else MetricSample.fromStoredLine(line)
        }
    }

    private fun readStateLocked(): SessionState {
        val text = if (stateFile.isFile) stateFile.readText() else return SessionState()
        val map = mutableMapOf<String, Long>()
        text.lineSequence().forEach { line ->
            val eq = line.indexOf('=')
            if (eq > 0) map[line.substring(0, eq)] = line.substring(eq + 1).toLongOrNull() ?: 0L
        }
        return SessionState(
            sessionCount = (map["sessionCount"] ?: 0L).toInt(),
            lifetimeSessionMs = map["lifetimeSessionMs"] ?: 0L,
            startElapsedRealtimeMs = map["startElapsedRealtimeMs"] ?: 0L,
            startEpochMs = map["startEpochMs"] ?: 0L,
            lastKnownSessionElapsedMs = map["lastKnownSessionElapsedMs"] ?: 0L
        )
    }

    private fun writeStateLocked(state: SessionState) {
        root.mkdirs()
        stateFile.writeText(
            buildString {
                append("sessionCount=").append(state.sessionCount).append('\n')
                append("lifetimeSessionMs=").append(state.lifetimeSessionMs).append('\n')
                append("startElapsedRealtimeMs=").append(state.startElapsedRealtimeMs).append('\n')
                append("startEpochMs=").append(state.startEpochMs).append('\n')
                append("lastKnownSessionElapsedMs=").append(state.lastKnownSessionElapsedMs).append('\n')
            }
        )
    }

    private data class SessionState(
        val sessionCount: Int = 0,
        val lifetimeSessionMs: Long = 0L,
        val startElapsedRealtimeMs: Long = 0L,
        val startEpochMs: Long = 0L,
        val lastKnownSessionElapsedMs: Long = 0L
    )

    companion object {
        const val DIR = "diagnostics"
        const val CRASHES_DIR = "crashes"
        const val SAMPLES_FILE = "samples.txt"
        const val STATE_FILE = "state.txt"
        const val MAX_CRASHES = 20
        const val MAX_CRASH_CHARS = 32_768
        const val MAX_SAMPLES = 60
        const val CRASH_TTL_MS = 30L * 24 * 60 * 60 * 1000

        fun of(context: Context): DiagnosticsStore =
            DiagnosticsStore(File(context.applicationContext.filesDir, DIR))
    }
}

/** Permission-free readings for this process only. */
object ProcessHealth {
    fun processCpuMs(): Long = Process.getElapsedCpuTime()

    fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()

    /**
     * Reads the sticky [Intent.ACTION_BATTERY_CHANGED] broadcast. This does not
     * register a receiver and needs no Android permission.
     */
    fun readBattery(context: Context): BatteryReading? {
        val intent = runCatching {
            context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return null
        return BatteryReading.fromSticky(
            level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
            scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
            status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN),
            plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1),
            temperatureTenthsC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        )
    }
}

object CrashHandler {
    @Volatile
    private var installed = false

    fun install(context: Context, appVersion: String, osVersion: String) {
        if (installed) return
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val store = DiagnosticsStore.of(app)
                val record = CrashScrubber.toRecord(
                    throwable,
                    appVersion,
                    osVersion,
                    System.currentTimeMillis()
                )
                store.recordCrash(record)
            }
            if (previous != null) {
                previous.uncaughtException(thread, throwable)
            } else if (!Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) {
                Process.killProcess(Process.myPid())
                System.exit(10)
            }
        }
        installed = true
    }
}
