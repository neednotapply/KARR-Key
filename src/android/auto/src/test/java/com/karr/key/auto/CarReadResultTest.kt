package com.karr.key.auto

import com.karr.key.protocol.KarrDeviceMode
import com.karr.key.protocol.QtDecodedResponse
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Covers [readResult], the pure mapping from a tapped read's outcome to the title/body shown on
 * [CarReadResultScreen]. The point of the screen is that decoded lines are visible on the head
 * unit, so the body must carry every decoded line, not just the heading.
 */
class CarReadResultTest {

    @Test
    fun readShowsEveryDecodedLineUnderTheHeading() {
        val outcome = CarOperationOutcome.ReadCompleted(
            QtDecodedResponse(
                heading = "Vehicle state",
                lines = listOf("Ignition: Off", "Security: Armed", "Battery: 12.345 V"),
            ),
        )

        val result = outcome.readResult("Read unit state")

        assertEquals("Vehicle state", result.title)
        assertEquals("Ignition: Off\nSecurity: Armed\nBattery: 12.345 V", result.body)
    }

    @Test
    fun readWithNoDecodableLinesFallsBackToOperationLabel() {
        val undecodable = CarOperationOutcome.ReadCompleted(decoded = null)
        val empty = CarOperationOutcome.ReadCompleted(
            QtDecodedResponse(heading = "Unit settings", lines = emptyList()),
        )

        val fromNull = undecodable.readResult("Read all settings")
        val fromEmpty = empty.readResult("Read all settings")

        assertEquals("Read all settings", fromNull.title)
        assertEquals("Read all settings", fromEmpty.title)
        assertEquals(fromNull.body, fromEmpty.body)
        assertEquals("The unit responded, but there was nothing to decode.", fromNull.body)
    }

    @Test
    fun blockedAndFailedShowTheirReasonUnderTheLabel() {
        val blocked = CarOperationOutcome.Blocked("Connect and authenticate a unit.")
            .readResult("Read vehicle battery")
        val failed = CarOperationOutcome.Failed("No matching unit response was observed.")
            .readResult("Read vehicle battery")

        assertEquals("Read vehicle battery", blocked.title)
        assertEquals("Connect and authenticate a unit.", blocked.body)
        assertEquals("No matching unit response was observed.", failed.body)
    }

    @Test
    fun modeConfirmedReportsTheMode() {
        val result = CarOperationOutcome.ModeConfirmed(KarrDeviceMode.VALET)
            .readResult("Enter valet mode")

        assertEquals("Enter valet mode", result.title)
        assertEquals("Unit reports Valet mode.", result.body)
    }
}
