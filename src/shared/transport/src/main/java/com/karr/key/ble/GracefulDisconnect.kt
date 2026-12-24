package com.karr.key.ble

import com.karr.key.core.KarrTrace
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtProtocolCodec
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** What became of the DISCONNECT_BT signal that precedes a user-initiated teardown. */
enum class DisconnectSignal {
    /** No signal was due: the session was not Ready, or a disconnect was already under way. */
    SKIPPED,
    ACKNOWLEDGED,

    /** The link accepted the write, but no reply arrived before the teardown. */
    SENT,
    REJECTED,
    NOT_SENT,
}

private const val SIGNAL_BUDGET_MILLIS = 1_500L
private const val RESPONSE_TIMEOUT_MILLIS = 1_200L

private val disconnecting = ConcurrentHashMap.newKeySet<BleController>()

/**
 * The user's Disconnect control: politely asks the unit to drop the Bluetooth link, then tears the
 * local session down. The signal is best effort and can hold the teardown back by at most
 * [SIGNAL_BUDGET_MILLIS]. Automatic disconnects use [BleController.disconnect] directly.
 */
suspend fun BleController.disconnectByUser(): DisconnectSignal {
    // A repeated tap leaves the teardown to the call already in progress.
    if (!disconnecting.add(this)) return DisconnectSignal.SKIPPED
    try {
        // Before the frame can be sent: the unit may drop the link before the teardown below.
        beginUserDisconnect()
        return if (state.value is BleSessionState.Ready) signalDisconnect() else DisconnectSignal.SKIPPED
    } finally {
        try {
            disconnect()
        } finally {
            endUserDisconnect()
            disconnecting.remove(this)
        }
    }
}

private suspend fun BleController.signalDisconnect(): DisconnectSignal {
    var accepted = false
    val result = try {
        withTimeoutOrNull(SIGNAL_BUDGET_MILLIS) {
            BleCommandExchange(this@signalDisconnect).sendAndAwait(
                packet = QtProtocolCodec.generateOriginal(QtCommand.DISCONNECT_BT),
                expectedCommand = QtCommand.DISCONNECT_BT,
                timeoutMillis = RESPONSE_TIMEOUT_MILLIS,
                onGattAccepted = { accepted = true },
            )
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        KarrTrace.warn(KarrTrace.CMD, "DISCONNECT_BT signal failed: ${failure.message}")
        null
    }
    return when {
        result is BleCommandExchangeResult.Acknowledged -> DisconnectSignal.ACKNOWLEDGED
        result is BleCommandExchangeResult.Rejected -> DisconnectSignal.REJECTED
        // The unit usually drops the link at once, which ends the exchange without a reply.
        accepted -> DisconnectSignal.SENT
        else -> DisconnectSignal.NOT_SENT
    }
}
