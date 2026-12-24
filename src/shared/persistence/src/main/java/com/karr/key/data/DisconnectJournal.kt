package com.karr.key.data

import com.karr.key.ble.DisconnectSignal

/** Journal type for the polite disconnect, shared so both hosts record it alike. */
const val DISCONNECT_OPERATION_TYPE = "BLE_DISCONNECT_BT"

/**
 * The journal state for a disconnect signal, or null when nothing was attempted. Failures are
 * permanent: the link is gone, so there is nothing to retry.
 */
fun DisconnectSignal.journalState(): LocalOperationState? = when (this) {
    DisconnectSignal.SKIPPED -> null
    DisconnectSignal.ACKNOWLEDGED -> LocalOperationState.SUCCEEDED
    DisconnectSignal.SENT -> LocalOperationState.DELIVERED_TO_GATT
    DisconnectSignal.REJECTED,
    DisconnectSignal.NOT_SENT,
    -> LocalOperationState.FAILED_PERMANENT
}
