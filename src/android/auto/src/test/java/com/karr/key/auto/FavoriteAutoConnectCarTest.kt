package com.karr.key.auto

import com.karr.key.ble.BleSessionState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The gate for the car-only scan that looks for the favorite. */
class FavoriteAutoConnectCarTest {

    private val address = "11:22:33:44:55:66"

    private fun gate(
        state: BleSessionState = BleSessionState.Idle,
        enabled: Boolean = true,
        favoriteAddress: String? = address,
        hasPermissions: Boolean = true,
    ): Boolean = shouldAutoScanForFavorite(state, enabled, favoriteAddress, hasPermissions)

    @Test
    fun scansWhenIdleOptedInFavoritedAndPermitted() {
        assertTrue(gate())
    }

    @Test
    fun doesNotScanWhenOptedOut() {
        assertFalse(gate(enabled = false))
    }

    @Test
    fun doesNotScanWithoutAFavorite() {
        assertFalse(gate(favoriteAddress = null))
        assertFalse(gate(favoriteAddress = "  "))
    }

    @Test
    fun doesNotScanWithoutBluetoothPermission() {
        assertFalse(gate(hasPermissions = false))
    }

    @Test
    fun doesNotScanInAnyStateButIdle() {
        listOf(
            BleSessionState.Scanning,
            BleSessionState.Connecting(address),
            BleSessionState.DiscoveringUart(address),
            BleSessionState.UartSubscribed(address, name = null),
            BleSessionState.AuthenticationRequired(address, name = null, challengeBytes = 4),
            BleSessionState.Authenticating(address, name = null, step = "step"),
            BleSessionState.Ready(address, name = null),
            BleSessionState.Reconnecting("serial", attempt = 1, maxAttempts = 3, step = "step"),
            BleSessionState.ReconnectFailed("serial", attempts = 3, message = "gone"),
            BleSessionState.PatchedUnitDetected(address, name = null, evidence = "silent"),
            BleSessionState.Error("failed"),
        ).forEach { state ->
            assertFalse(state.toString(), gate(state = state))
        }
    }
}
