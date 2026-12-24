package com.karr.key.auto

import com.karr.key.protocol.KarrDeviceMode
import com.karr.key.protocol.LiveUnitStatus
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtDecodedResponse
import com.karr.key.protocol.QtSecurityState
import com.karr.key.protocol.RecoveredWorkflowCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CarVehicleStatusTest {

    private val address = "11:22:33:44:55:66"
    private val other = "66:55:44:33:22:11"

    private fun stateRead(batteryVolts: Double = 12.612, doors: List<String> = emptyList()) =
        QtDecodedResponse(
            heading = "Vehicle state",
            lines = emptyList(),
            securityState = QtSecurityState.ARMED,
            batteryVolts = batteryVolts,
            ignitionOn = false,
            hoodOpen = false,
            trunkOpen = true,
            openDoors = doors,
        )

    @Test
    fun unreadStatusSaysSo() {
        assertEquals(
            listOf(
                "Ignition: Not yet read · Hood: Not yet read · Trunk: Not yet read",
                "Battery: Not yet read · Doors: Not yet read",
            ),
            vehicleStatusLines(LiveUnitStatus()),
        )
        assertEquals("Armed: Not yet read · Mode: Not yet read", securityLine(null, null))
    }

    @Test
    fun readStatusIsRendered() {
        val live = CarLiveStatus(address).observed(address, stateRead(doors = listOf("Front passenger")))

        assertEquals(
            listOf(
                "Ignition: Off · Hood: Closed · Trunk: Open",
                "Battery: 12.6 V · Doors: Open: Front passenger",
            ),
            vehicleStatusLines(live.status),
        )
        assertEquals(
            "Armed: ${QtSecurityState.DISARMED.displayName} · Mode: ${KarrDeviceMode.entries.first().displayName}",
            securityLine(QtSecurityState.DISARMED, KarrDeviceMode.entries.first()),
        )
    }

    @Test
    fun pollNeverSetsTheArmedState() {
        val live = CarLiveStatus(address).observed(address, stateRead())

        assertNull(live.status.armed)
        assertTrue(live.recorded)
    }

    @Test
    fun statusResetsOnDisconnectOrUnitChange() {
        val live = CarLiveStatus(address).observed(address, stateRead())

        assertSame(live, live.connectedTo(address))
        assertEquals(CarLiveStatus(), live.connectedTo(null))
        assertEquals(CarLiveStatus(other), live.connectedTo(other))
    }

    @Test
    fun lateReplyFromAnotherUnitIsDropped() {
        val live = CarLiveStatus(other)

        assertSame(live, live.observed(address, stateRead()))
    }

    @Test
    fun onlyAVisibleChangeRedraws() {
        val first = CarLiveStatus(address).observed(address, stateRead(batteryVolts = 12.612))
        val jitter = first.observed(address, stateRead(batteryVolts = 12.598))
        val doorOpened = jitter.observed(address, stateRead(doors = listOf("Rear driver")))

        assertTrue(vehicleStatusChanged(LiveUnitStatus(), first.status))
        assertFalse(vehicleStatusChanged(first.status, jitter.status))
        assertTrue(vehicleStatusChanged(jitter.status, doorOpened.status))
    }

    @Test
    fun onlyLockAndUnlockCommandsRefreshTheSecurityState() {
        val refreshing = RecoveredWorkflowCatalog.operations
            .mapNotNull { CarOperationPolicy.customerBinding(it)?.action }
            .filter(::changesSecurityState)
            .map { it.command }
            .toSet()

        assertEquals(
            setOf(
                QtCommand.LOCK_DOORS,
                QtCommand.UNLOCK_DOORS,
                QtCommand.SILENT_LOCK,
                QtCommand.SILENT_UNLOCK,
            ),
            refreshing,
        )
    }
}
