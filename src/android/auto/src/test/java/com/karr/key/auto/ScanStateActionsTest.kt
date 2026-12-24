package com.karr.key.auto

import com.karr.key.ble.BleSessionState
import org.junit.Assert.assertEquals
import org.junit.Test

/** Every car connection state that isn't self-resolving offers a way out from the head unit. */
class ScanStateActionsTest {

    private val address = "11:22:33:44:55:66"

    @Test
    fun inProgressStatesCanBeCancelled() {
        listOf(
            BleSessionState.Connecting(address),
            BleSessionState.DiscoveringUart(address),
            BleSessionState.UartSubscribed(address, name = null),
            BleSessionState.AuthenticationRequired(address, name = null, challengeBytes = 4),
            BleSessionState.Authenticating(address, name = null, step = "step"),
            BleSessionState.Reconnecting("serial", attempt = 1, maxAttempts = 3, step = "step"),
        ).forEach { state ->
            assertEquals(state.toString(), listOf(ScanStateAction.CANCEL), scanStateActions(state))
        }
    }

    @Test
    fun stuckStatesOfferANewScan() {
        assertEquals(
            listOf(ScanStateAction.SCAN),
            scanStateActions(BleSessionState.PatchedUnitDetected(address, name = null, evidence = "silent")),
        )
        assertEquals(
            listOf(ScanStateAction.RETRY, ScanStateAction.SCAN),
            scanStateActions(BleSessionState.ReconnectFailed("serial", attempts = 3, message = "gone")),
        )
    }

    @Test
    fun aRunningScanCanBeStopped() {
        // Auto-scan for a favorite can open the car straight into Scanning, so it needs an off switch.
        assertEquals(listOf(ScanStateAction.STOP), scanStateActions(BleSessionState.Scanning))
    }
}
