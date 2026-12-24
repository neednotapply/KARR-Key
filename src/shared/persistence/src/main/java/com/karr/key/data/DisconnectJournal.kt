package com.karr.key.data

import com.karr.key.ble.DisconnectSignal
import com.karr.key.core.UserRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

/**
 * Records a user disconnect, best effort, off the caller's thread. [unit] names the unit that was
 * ready before the disconnect. The store is not opened when nothing was attempted.
 */
suspend fun journalDisconnect(
    signal: DisconnectSignal,
    unit: String?,
    openStore: () -> OperationJournal,
) {
    val state = signal.journalState() ?: return
    withContext(Dispatchers.IO) {
        runCatching {
            val store = openStore()
            val created = store.enqueue(
                role = UserRole.CUSTOMER,
                type = DISCONNECT_OPERATION_TYPE,
                scope = unit ?: "no-ready-device",
                payload = "payload_bytes=0",
            )
            store.updateState(created.id, state, attempts = 1)
        }
    }
}
