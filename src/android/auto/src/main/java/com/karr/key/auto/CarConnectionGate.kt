package com.karr.key.auto

import androidx.car.app.Screen
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.karr.key.ble.BleSessionState
import com.karr.key.protocol.KarrDeviceMode
import com.karr.key.protocol.KarrUnitModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/** What [CarOperationPolicy] needs to know about the connection, as of now. */
internal data class CarConnection(
    val unitModel: KarrUnitModel?,
    val unitMode: KarrDeviceMode?,
    /** Reaching Ready implies authentication; false once the connection is lost. */
    val deviceAuthenticated: Boolean,
)

private val LOST_CONNECTION = CarConnection(null, null, deviceAuthenticated = false)

/**
 * The connection the operations screens were opened on: the unit at [address]. One instance is
 * shared by the operations list, its groups and the confirm screen. Once that unit is seen not to
 * be Ready the gate stays lost, so a reconnect can't revive screens opened before the drop.
 * Main-thread only.
 */
internal class CarConnectionGate(
    private val states: StateFlow<BleSessionState>,
    private val address: String,
) {
    private var lost = false

    fun current(): CarConnection = observe(states.value)

    /** Emits only when something gating depends on changes, not on link-diagnostic ticks. */
    val changes: Flow<CarConnection> = states.map(::observe).distinctUntilChanged()

    private fun observe(state: BleSessionState): CarConnection {
        val ready = (state as? BleSessionState.Ready)?.takeIf { it.address.equals(address, ignoreCase = true) }
        if (ready == null) lost = true
        if (lost || ready == null) return LOST_CONNECTION
        return CarConnection(ready.unitModel, ready.unitMode, deviceAuthenticated = true)
    }
}

/**
 * Redraws this screen as [gate]'s connection changes and returns to the root connection screen once
 * it is lost. Only the top screen leaves; a covered one does so when it is revealed. While [isBusy]
 * the screen stays, because popping it would cancel the exchange it is running (or hide its result).
 */
internal fun Screen.followConnection(gate: CarConnectionGate, isBusy: () -> Boolean = { false }) {
    fun leaveIfLost() {
        if (!gate.current().deviceAuthenticated && !isBusy() && screenManager.top === this) {
            screenManager.popToRoot()
        }
    }
    gate.changes
        .onEach {
            invalidate()
            leaveIfLost()
        }
        .launchIn(lifecycleScope)
    lifecycle.addObserver(
        object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                // Deferred: this runs inside the ScreenManager's own push or pop.
                lifecycleScope.launch {
                    yield()
                    leaveIfLost()
                }
            }
        },
    )
}
