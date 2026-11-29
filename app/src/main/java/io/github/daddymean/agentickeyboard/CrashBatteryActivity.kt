package io.github.daddymean.agentickeyboard

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.format.DateFormat
import android.util.TypedValue
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.daddymean.agentickeyboard.diagnostics.CrashRecord
import io.github.daddymean.agentickeyboard.diagnostics.DiagnosticsStore
import io.github.daddymean.agentickeyboard.diagnostics.MetricSample
import io.github.daddymean.agentickeyboard.diagnostics.ProcessHealth
import io.github.daddymean.agentickeyboard.diagnostics.SessionSnapshot
import io.github.daddymean.agentickeyboard.util.SafeLog
import java.util.Date
import java.util.Locale

/**
 * Local crash and battery dashboard. Reads only this app's process CPU time,
 * the sticky battery broadcast, and a session timer. Crash records are written
 * by the uncaught-exception handler into app-private storage and hold a
 * scrubbed stack plus app/OS versions — never typed text, field contents or
 * twin data. No network, no new permission, no telemetry leaves the device.
 */
class CrashBatteryActivity : Activity() {
    private lateinit var root: LinearLayout
    private val pad by lazy { (20 * resources.displayMetrics.density).toInt() }
    private val store by lazy { DiagnosticsStore.of(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val snapshot = runCatching { capture() }.getOrNull()
        val crashes = runCatching { store.listCrashes() }.getOrElse { emptyList() }
        val samples = runCatching { store.listSamples() }.getOrElse { emptyList() }
        root.removeAllViews()
        root.addView(heading("Crash and battery"))
        root.addView(body(NOTICE))
        if (snapshot != null) {
            root.addView(subheading("This session"))
            root.addView(body(formatSnapshot(snapshot)))
            if (samples.isNotEmpty()) {
                root.addView(body("Recent samples (newest last):\n" + samples.takeLast(8).joinToString("\n") { formatSample(it) }))
            }
        } else {
            root.addView(body("Health readings are unavailable right now."))
        }
        root.addView(subheading("Crashes on this phone"))
        if (crashes.isEmpty()) {
            root.addView(body("No crashes recorded."))
        } else {
            root.addView(body("${crashes.size} saved, newest first. Cap is ${DiagnosticsStore.MAX_CRASHES}."))
            crashes.forEach { root.addView(body(formatCrash(it))) }
        }
        root.addView(
            Button(this).apply {
                text = "Clear crash and battery data"
                setOnClickListener { confirmClear() }
            }
        )
    }

    private fun capture(): SessionSnapshot {
        val battery = ProcessHealth.readBattery(this)
        val snapshot = store.snapshot(
            nowEpochMs = System.currentTimeMillis(),
            elapsedRealtimeMs = ProcessHealth.elapsedRealtimeMs(),
            processCpuMs = ProcessHealth.processCpuMs(),
            battery = battery
        )
        store.addSample(
            MetricSample(
                timestampEpochMs = System.currentTimeMillis(),
                sessionElapsedMs = snapshot.sessionElapsedMs,
                processCpuMs = snapshot.processCpuMs,
                batteryPercent = battery?.percent,
                charging = battery?.let { it.status == "charging" || it.plugged != "unplugged" }
            )
        )
        return snapshot
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle("Clear this data?")
            .setMessage("Deletes crash records and battery samples stored on this phone. This cannot be undone. The current session timer keeps running.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Clear") { _, _ ->
                runCatching { store.clear() }
                    .onSuccess {
                        Toast.makeText(this, "Cleared.", Toast.LENGTH_SHORT).show()
                        render()
                    }
                    .onFailure {
                        SafeLog.w(TAG, "Clear failed")
                        Toast.makeText(this, "Unable to clear.", Toast.LENGTH_SHORT).show()
                    }
            }
            .show()
    }

    private fun heading(text: String) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
        setPadding(0, 0, 0, pad / 2)
    }

    private fun subheading(text: String) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setPadding(0, pad / 2, 0, pad / 4)
    }

    private fun body(text: String) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setPadding(0, 0, 0, pad / 3)
        setTextIsSelectable(true)
    }

    private fun formatSnapshot(snapshot: SessionSnapshot): String {
        val battery = snapshot.battery
        val batteryLine = if (battery == null) {
            "Battery: unavailable"
        } else {
            val pct = battery.percent?.let { "$it%" } ?: "unknown"
            val temp = battery.temperatureC?.let { String.format(Locale.US, "%.1f°C", it) } ?: "unknown"
            "Battery: $pct, ${battery.status}, ${battery.plugged}, $temp"
        }
        return buildString {
            append("Session ").append(snapshot.sessionCount)
            append(" running ").append(formatDuration(snapshot.sessionElapsedMs)).append('\n')
            append("Time this app has been running (all sessions): ")
            append(formatDuration(snapshot.lifetimeSessionMs)).append('\n')
            append("This process CPU time: ").append(formatDuration(snapshot.processCpuMs))
            append(" (").append(cpuPercent(snapshot.processCpuMs, snapshot.sessionElapsedMs)).append(" of the session)\n")
            append(batteryLine)
        }
    }

    private fun formatSample(sample: MetricSample): String {
        val whenText = DateFormat.format("MMM d, h:mm a", Date(sample.timestampEpochMs))
        val batt = sample.batteryPercent?.let { "$it%" } ?: "—"
        val charge = when (sample.charging) {
            true -> "charging"
            false -> "unplugged"
            null -> "battery unknown"
        }
        return "$whenText  CPU ${formatDuration(sample.processCpuMs)} in ${formatDuration(sample.sessionElapsedMs)}, $batt $charge"
    }

    private fun formatCrash(record: CrashRecord): String {
        val whenText = DateFormat.format("yyyy-MM-dd HH:mm:ss", Date(record.timestampEpochMs))
        return buildString {
            append(whenText).append("  ").append(record.exceptionClass).append('\n')
            append("App ").append(record.appVersion).append(" · ").append(record.osVersion).append('\n')
            append(record.stack.trimEnd())
        }
    }

    companion object {
        private const val TAG = "CrashBattery"
        const val NOTICE =
            "These readings stay on this phone. Crashes save a scrubbed stack trace and the app and Android versions only. " +
                "Exception messages are dropped, because they can contain something you typed. Typed text, field contents and twin data are never stored here. " +
                "Battery and CPU come from this app's own process and the system's sticky battery status — no extra permission, and nothing is sent off the device."

        fun formatDuration(ms: Long): String {
            val totalSec = (ms / 1000).coerceAtLeast(0)
            val h = totalSec / 3600
            val m = (totalSec % 3600) / 60
            val s = totalSec % 60
            return when {
                h > 0 -> "${h}h ${m}m ${s}s"
                m > 0 -> "${m}m ${s}s"
                else -> "${s}s"
            }
        }

        fun cpuPercent(cpuMs: Long, sessionMs: Long): String {
            if (sessionMs <= 0L) return "—"
            val pct = (cpuMs * 100.0 / sessionMs).coerceIn(0.0, 100.0)
            return String.format(Locale.US, "%.1f%%", pct)
        }
    }
}
