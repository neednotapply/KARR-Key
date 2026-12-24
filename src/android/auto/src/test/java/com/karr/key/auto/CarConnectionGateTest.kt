package com.karr.key.auto

import com.karr.key.ble.BleLinkDiagnostics
import com.karr.key.ble.BlePhy
import com.karr.key.ble.BleSessionState
import com.karr.key.protocol.KarrDeviceMode
import com.karr.key.protocol.KarrUnitModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The operations screens gate on the live connection, and give it up for good once it drops. */
@OptIn(ExperimentalCoroutinesApi::class)
class CarConnectionGateTest {

    private val address = "11:22:33:44:55:66"
    private val model = KarrUnitModel.QT6_CAN
    private val firstMode = KarrDeviceMode.entries.first()
    private val secondMode = KarrDeviceMode.entries.last()
    private val ready = BleSessionState.Ready(address, name = null, model, firstMode)
    private val states = MutableStateFlow<BleSessionState>(ready)
    private val gate = CarConnectionGate(states, address)
    private val lost = CarConnection(null, null, deviceAuthenticated = false)

    @Test
    fun followsAModeChange() {
        assertEquals(CarConnection(model, firstMode, true), gate.current())
        states.value = ready.copy(unitMode = secondMode)
        assertEquals(CarConnection(model, secondMode, true), gate.current())
    }

    @Test
    fun anythingButReadyForTheSameUnitLosesTheConnection() {
        listOf(
            BleSessionState.Idle,
            BleSessionState.Connecting(address),
            BleSessionState.Reconnecting("serial", attempt = 1, maxAttempts = 3, step = "step"),
            BleSessionState.Error("gone"),
            ready.copy(address = "AA:BB:CC:DD:EE:FF"),
        ).forEach { state ->
            val other = CarConnectionGate(MutableStateFlow(state), address)
            assertFalse(state.toString(), other.current().deviceAuthenticated)
        }
        assertTrue(gate.current().deviceAuthenticated)
    }

    @Test
    fun aReconnectDoesNotReviveALostConnection() {
        states.value = BleSessionState.Idle
        gate.current()
        states.value = ready
        assertEquals(lost, gate.current())
    }

    @Test
    fun emitsOnlyWhenGatingInputsChange() = runTest {
        val seen = mutableListOf<CarConnection>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { gate.changes.toList(seen) }

        states.value = ready.copy(linkDiagnostics = BleLinkDiagnostics(transmitPhy = BlePhy.LE_2M))
        states.value = ready.copy(unitMode = secondMode)
        states.value = BleSessionState.Idle
        states.value = ready

        assertEquals(
            listOf(
                CarConnection(model, firstMode, true),
                CarConnection(model, secondMode, true),
                lost,
            ),
            seen,
        )
        job.cancel()
    }
}
