package com.karr.key

import com.karr.key.ble.BleController
import com.karr.key.ble.BleSessionState
import com.karr.key.ble.disconnectByUser
import com.karr.key.data.LocalOperationStore
import com.karr.key.data.journalDisconnect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
            journalDisconnect(controller.disconnectByUser(), unit, openStore)
        }
    }
}
