package com.karr.key

import com.karr.key.ble.BleController
import com.karr.key.ble.BleSessionState
import com.karr.key.ble.disconnectByUser
import com.karr.key.core.UserRole
import com.karr.key.data.DISCONNECT_OPERATION_TYPE
import com.karr.key.data.LocalOperationStore
import com.karr.key.data.journalState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runs the polite disconnect and journals it. Starts at once and cannot be cancelled, so leaving
 * the screen or stopping the service never strands a live link.
 */
internal fun CoroutineScope.launchUserDisconnect(
    controller: BleController,
    openStore: () -> LocalOperationStore,
) {
    val unit = (controller.state.value as? BleSessionState.Ready)?.let { it.name ?: it.address }
    launch(start = CoroutineStart.UNDISPATCHED) {
        withContext(NonCancellable) {
            val state = controller.disconnectByUser().journalState() ?: return@withContext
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
    }
}
