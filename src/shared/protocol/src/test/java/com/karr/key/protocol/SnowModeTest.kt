package com.karr.key.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SnowModeTest {

    @Test
    fun payloadIsOneByteOfHours() {
        assertEquals(listOf(24), SnowMode.payloadForHours(24))
    }

    @Test
    fun outOfRangeHoursProduceEmptyPayload() {
        assertEquals(emptyList<Int>(), SnowMode.payloadForHours(0))
        assertEquals(emptyList<Int>(), SnowMode.payloadForHours(256))
    }

    @Test
    fun hoursReadBackFromSingleByte() {
        assertEquals(24, SnowMode.hoursFromPayload(listOf(24)))
    }

    @Test
    fun nonSingleOrOutOfRangePayloadHasNoHours() {
        assertNull(SnowMode.hoursFromPayload(listOf(0)))
        assertNull(SnowMode.hoursFromPayload(listOf(24, 1)))
        assertNull(SnowMode.hoursFromPayload(emptyList()))
    }

    @Test
    fun hoursRoundTripThroughPayload() {
        listOf(1, 2, 24, 127, 128, 255).forEach { hours ->
            assertEquals(hours, SnowMode.hoursFromPayload(SnowMode.payloadForHours(hours)))
        }
    }
}
