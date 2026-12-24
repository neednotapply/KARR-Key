package com.karr.key.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveUnitStatusTest {
    private val known = LiveUnitStatus(
        armed = QtSecurityState.ARMED,
        batteryVolts = 12.461,
        unitVersion = 42,
    )

    @Test
    fun nullResponsePreservesPriorValues() {
        // The operation executor reports a null response before every send.
        assertEquals(known, known.mergedWith(null))
    }

    @Test
    fun latestNonNullValueWinsPerField() {
        val merged = known.mergedWith(
            response(
                securityState = QtSecurityState.DISARMED,
                batteryVolts = 11.9,
                unitVersion = 43,
            ),
        )

        assertEquals(LiveUnitStatus(QtSecurityState.DISARMED, 11.9, 43), merged)
    }

    @Test
    fun partialResponseLeavesOtherFieldsUntouched() {
        assertEquals(
            known.copy(batteryVolts = 11.9),
            known.mergedWith(response(batteryVolts = 11.9)),
        )
        assertEquals(
            known.copy(armed = QtSecurityState.DISARMED),
            known.mergedWith(response(securityState = QtSecurityState.DISARMED)),
        )
        assertEquals(known.copy(unitVersion = 43), known.mergedWith(response(unitVersion = 43)))
        assertEquals(known, known.mergedWith(response()))
    }

    @Test
    fun vehicleStateFieldsTakeLatestNonNullValue() {
        val read = known.mergedWith(
            QtDecodedResponse(
                heading = "Test",
                lines = emptyList(),
                ignitionOn = true,
                hoodOpen = true,
                trunkOpen = true,
                openDoors = listOf("Front driver"),
            ),
        )
        assertEquals(
            known.copy(
                ignitionOn = true,
                hoodOpen = true,
                trunkOpen = true,
                openDoors = listOf("Front driver"),
            ),
            read,
        )
        assertEquals(read, read.mergedWith(response()))

        // false and an empty door list are real readings and replace the prior values.
        val closed = read.mergedWith(
            QtDecodedResponse(
                heading = "Test",
                lines = emptyList(),
                ignitionOn = false,
                hoodOpen = false,
                trunkOpen = false,
                openDoors = emptyList(),
            ),
        )
        assertEquals(
            known.copy(
                ignitionOn = false,
                hoodOpen = false,
                trunkOpen = false,
                openDoors = emptyList(),
            ),
            closed,
        )
    }

    @Test
    fun stateFieldMergeNeverTouchesArmedOrVersion() {
        // The live-status poll must not let READ_STATE's armed (a different byte+mask than READ_MODE)
        // overwrite the heartbeat-owned security state, nor touch unitVersion.
        val merged = known.mergedWithStateFields(
            QtDecodedResponse(
                heading = "Test",
                lines = emptyList(),
                securityState = QtSecurityState.DISARMED,
                unitVersion = 99,
                batteryVolts = 11.8,
                ignitionOn = true,
                hoodOpen = true,
                trunkOpen = true,
                openDoors = listOf("Front driver"),
            ),
        )
        assertEquals(
            known.copy(
                batteryVolts = 11.8,
                ignitionOn = true,
                hoodOpen = true,
                trunkOpen = true,
                openDoors = listOf("Front driver"),
            ),
            merged,
        )
        // armed and unitVersion stay at `known` (ARMED, 42) despite the response carrying DISARMED/99.
        assertEquals(QtSecurityState.ARMED, merged.armed)
        assertEquals(42, merged.unitVersion)
    }

    @Test
    fun stateFieldMergeOfNullIsANoOp() {
        assertEquals(known, known.mergedWithStateFields(null))
    }

    private fun response(
        securityState: QtSecurityState? = null,
        batteryVolts: Double? = null,
        unitVersion: Int? = null,
    ) = QtDecodedResponse(
        heading = "Test",
        lines = emptyList(),
        securityState = securityState,
        batteryVolts = batteryVolts,
        unitVersion = unitVersion,
    )
}
