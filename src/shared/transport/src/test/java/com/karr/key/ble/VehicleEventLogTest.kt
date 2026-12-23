package com.karr.key.ble

import org.junit.Assert.assertEquals
import org.junit.Test

class VehicleEventLogTest {
    private val receivedAt = 1_000_000_000L

    private fun labelAfter(deltaMillis: Long): String =
        vehicleEventAgeLabel(receivedAt + deltaMillis, receivedAt)

    @Test
    fun underFiveSecondsReadsJustNow() {
        assertEquals("just now", labelAfter(0L))
        assertEquals("just now", labelAfter(4_999L))
    }

    @Test
    fun secondsAreReportedUnderOneMinute() {
        assertEquals("5s ago", labelAfter(5_000L))
        assertEquals("59s ago", labelAfter(59_999L))
    }

    @Test
    fun minutesAreReportedUnderOneHour() {
        assertEquals("1m ago", labelAfter(60_000L))
        assertEquals("59m ago", labelAfter(3_599_999L))
    }

    @Test
    fun hoursAreReportedUnderOneDay() {
        assertEquals("1h ago", labelAfter(3_600_000L))
        assertEquals("23h ago", labelAfter(86_399_999L))
    }

    @Test
    fun daysAreReportedFromOneDayOn() {
        assertEquals("1d ago", labelAfter(86_400_000L))
        assertEquals("4d ago", labelAfter(4L * 86_400_000L))
    }

    @Test
    fun negativeDeltaClampsToJustNow() {
        assertEquals("just now", labelAfter(-60_000L))
    }
}
