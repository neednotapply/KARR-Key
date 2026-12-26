package com.karr.key.data

import com.karr.key.ble.BleCommandExchangeResult
import com.karr.key.core.UserRole
import com.karr.key.protocol.QtCommand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The journal state for a remote learn/test stop. A timeout means it was sent but not confirmed.
 * The other failures are permanent: nothing retries the stop.
 */
fun BleCommandExchangeResult.remoteStopJournalState(): LocalOperationState = when (this) {
    is BleCommandExchangeResult.Acknowledged -> LocalOperationState.SUCCEEDED
    BleCommandExchangeResult.TimedOut -> LocalOperationState.DELIVERED_TO_GATT
    is BleCommandExchangeResult.Rejected,
    is BleCommandExchangeResult.TransportFailure,
    -> LocalOperationState.FAILED_PERMANENT
}

/**
 * Records the stop sent by dismissing a listening session, best effort, off the caller's thread.
 * The type and payload descriptor match an explicit "stop" operation's row, and [unit] is the
 * same connected-unit scope those rows use.
 */
suspend fun journalRemoteStop(
    command: QtCommand,
    result: BleCommandExchangeResult,
    unit: String,
    openStore: () -> OperationJournal,
) {
    withContext(Dispatchers.IO) {
        runCatching {
            val store = openStore()
            // Match the stop to its operation's required-role floor so the row agrees with an
            // explicitly executed stop: remote test is installer-only, while remote learn's floor
            // is customer (both customer and dealer reach it). Only these two commands open a
            // listening session, so the else arm is REMOTE_LEARN.
            val role = when (command) {
                QtCommand.REMOTE_TEST_MODE -> UserRole.INSTALLER
                else -> UserRole.CUSTOMER
            }
            val created = store.enqueue(
                role = role,
                type = "BLE_${command.name}",
                scope = unit,
                payload = "payload_bytes=1",
            )
            store.updateState(created.id, result.remoteStopJournalState(), attempts = 1)
        }
    }
}
