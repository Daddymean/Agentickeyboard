package io.github.daddymean.agentickeyboard.diagnostics

import io.github.daddymean.agentickeyboard.CrashBatteryActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProcessHealthTest {

    @Test
    fun batteryPercentAndLabelsComeFromStickyExtras() {
        val charging = BatteryReading.fromSticky(
            level = 47,
            scale = 100,
            status = 2,
            plugged = 2,
            temperatureTenthsC = 315
        )
        assertEquals(47, charging.percent)
        assertEquals(BatteryReading.STATUS_CHARGING, charging.status)
        assertEquals(BatteryReading.PLUGGED_USB, charging.plugged)
        assertEquals(31.5, charging.temperatureC)

        val half = BatteryReading.fromSticky(level = 1, scale = 2, status = 3, plugged = 0, temperatureTenthsC = 200)
        assertEquals(50, half.percent)
        assertEquals(BatteryReading.STATUS_DISCHARGING, half.status)
        assertEquals(BatteryReading.PLUGGED_UNPLUGGED, half.plugged)

        val missing = BatteryReading.fromSticky(level = -1, scale = -1, status = 99, plugged = 99, temperatureTenthsC = 50_000)
        assertNull(missing.percent)
        assertEquals(BatteryReading.STATUS_UNKNOWN, missing.status)
        assertEquals(BatteryReading.PLUGGED_UNKNOWN, missing.plugged)
        assertNull(missing.temperatureC)
    }

    @Test
    fun sessionFormatsAreStable() {
        assertEquals("5s", CrashBatteryActivity.formatDuration(5_400))
        assertEquals("2m 3s", CrashBatteryActivity.formatDuration(123_000))
        assertEquals("1h 1m 1s", CrashBatteryActivity.formatDuration(3_661_000))
        assertEquals("25.0%", CrashBatteryActivity.cpuPercent(cpuMs = 250, sessionMs = 1_000))
        assertEquals("—", CrashBatteryActivity.cpuPercent(cpuMs = 10, sessionMs = 0))
    }
}
