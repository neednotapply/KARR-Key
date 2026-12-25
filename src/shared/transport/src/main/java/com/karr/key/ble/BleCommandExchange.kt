package com.karr.key.ble

import com.karr.key.core.KarrTrace
import com.karr.key.protocol.PacketParseResult
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtErrorCode
import com.karr.key.protocol.QtPacket
import com.karr.key.protocol.QtProtocolCodec
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

sealed interface BleCommandExchangeResult {
    data class Acknowledged(
        val response: QtPacket,
        val rawFrame: ByteArray,
    ) : BleCommandExchangeResult

    data class Rejected(
        val response: QtPacket,
        val rawFrame: ByteArray,
    ) : BleCommandExchangeResult

    data object TimedOut : BleCommandExchangeResult
    data class TransportFailure(val message: String) : BleCommandExchangeResult
}

class BleCommandExchange(
    private val controller: BleController,
) {
    suspend fun sendAndAwait(
        packet: ByteArray,
        expectedCommand: QtCommand,
        acceptGenericAck: Boolean = true,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        onGattAccepted: suspend () -> Unit = {},
    ): BleCommandExchangeResult =
        // One command-response cycle at a time per controller: a single BLE link carries one at a
        // time, so concurrent collectors could otherwise cross a shared ACK_OK/ACK_ERROR frame.
        controller.commandMutex.withLock {
            sendAndAwaitExclusive(packet, expectedCommand, acceptGenericAck, timeoutMillis, onGattAccepted)
        }

    /**
     * Re-reads READ_MODE purely to refresh. The controller folds the reply into
     * [BleSessionState.Ready] (armed / mode / unitVersion) via [withReadModeObservation], so callers
     * can ignore the result. READ_MODE carries the trusted armed byte (unlike READ_STATE), so this
     * is the one read a live-status poll may use to keep the security indicator fresh. The payload
     * is the single zero byte the unit's own apps send.
     */
    suspend fun refreshUnitMode(
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    ): BleCommandExchangeResult =
        sendAndAwait(
            packet = QtProtocolCodec.generateOriginal(QtCommand.READ_MODE, byteArrayOf(0)),
            expectedCommand = QtCommand.READ_MODE,
            acceptGenericAck = false,
            timeoutMillis = timeoutMillis,
        )

    private suspend fun sendAndAwaitExclusive(
        packet: ByteArray,
        expectedCommand: QtCommand,
        acceptGenericAck: Boolean,
        timeoutMillis: Long,
        onGattAccepted: suspend () -> Unit,
    ): BleCommandExchangeResult = coroutineScope {
        require(timeoutMillis > 0) { "Response timeout must be positive." }
        val acceptedCodes = buildSet {
            add(expectedCommand.code)
            add(QtCommand.ACK_ERROR.code)
            if (acceptGenericAck) {
                add(QtCommand.ACK_OK.code)
            }
        }
        val response = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(timeoutMillis) {
                controller.notifications
                    .mapNotNull { bytes ->
                        (QtProtocolCodec.parse(bytes) as? PacketParseResult.Success)
                            ?.let { parsed ->
                                ReceivedResponse(
                                    packet = parsed.packet,
                                    rawFrame = bytes.copyOf(),
                                )
                            }
                    }
                    .first { incoming -> incoming.packet.commandCode in acceptedCodes }
            }
        }

        // Fail fast if the unit link drops mid-command: once the session leaves Ready for the unit we
        // sent to (a disconnect, a reconnect, or a switch to a different unit), the awaited response
        // can never arrive on this link, so there is no point blocking the command lock until the
        // timeout elapses. Subscribed UNDISPATCHED before the send, like the response collector, so a
        // drop in the send/await window is not missed. A Ready->Ready heartbeat update keeps the same
        // address and does not trip it. Scanning is excluded: startScan() can publish it while a live
        // manual GATT is still connected (so a response may yet arrive), and a genuine drop never
        // surfaces as Scanning -- it always becomes Reconnecting/ReconnectFailed/Idle/Error, each of
        // which does trip the guard. This is best effort: a conflating StateFlow can coalesce away a
        // brief drop that re-settles on the same Ready(address), in which case we fall back to the
        // timeout. When we did not start from Ready (callers only send when Ready, so this is
        // defensive) the predicate never fires and behaviour falls back to the timeout alone.
        val startAddress = (controller.state.value as? BleSessionState.Ready)?.address
        val linkLost = async(start = CoroutineStart.UNDISPATCHED) {
            controller.state.first { current ->
                when (current) {
                    is BleSessionState.Ready -> startAddress != null && current.address != startAddress
                    is BleSessionState.Scanning -> false
                    else -> startAddress != null
                }
            }
        }

        KarrTrace.log(KarrTrace.CMD) {
            "send ${expectedCommand.name}, awaiting response"
        }
        val sendResult = runCatching {
            controller.send(packet).getOrThrow()
        }
        if (sendResult.isFailure) {
            response.cancel()
            linkLost.cancel()
            val message = sendResult.exceptionOrNull()?.message ?: "The BLE write failed."
            KarrTrace.warn(KarrTrace.CMD, "${expectedCommand.name} transport failure: $message")
            return@coroutineScope BleCommandExchangeResult.TransportFailure(message)
        }

        onGattAccepted()
        // Whichever happens first wins: a matching (or timed-out) response, or the link dropping. We
        // then cancel the loser so the surrounding coroutineScope returns at once instead of waiting
        // for the response collector's full timeout to elapse (which would re-introduce the stall this
        // guards against and keep the command lock held).
        val result = select<BleCommandExchangeResult> {
            response.onAwait { incoming -> incoming.toExchangeResult(expectedCommand) }
            linkLost.onAwait {
                KarrTrace.warn(KarrTrace.CMD, "${expectedCommand.name} aborted: unit link dropped")
                BleCommandExchangeResult.TransportFailure(
                    "The unit link dropped before a response arrived.",
                )
            }
        }
        response.cancel()
        linkLost.cancel()
        return@coroutineScope result
    }

    /** Maps a collected frame (or a null timeout) to the matching [BleCommandExchangeResult]. */
    private fun ReceivedResponse?.toExchangeResult(
        expectedCommand: QtCommand,
    ): BleCommandExchangeResult {
        if (this == null) {
            KarrTrace.warn(KarrTrace.CMD, "${expectedCommand.name} timed out")
            return BleCommandExchangeResult.TimedOut
        }
        return if (packet.command == QtCommand.ACK_ERROR) {
            KarrTrace.log(KarrTrace.CMD) {
                val error = QtErrorCode.fromAckError(packet)
                "${expectedCommand.name} rejected: ACK_ERROR " +
                    (error?.displayName ?: "code ${packet.payload.firstOrNull()?.toInt()?.and(0xFF)}")
            }
            BleCommandExchangeResult.Rejected(response = packet, rawFrame = rawFrame)
        } else {
            KarrTrace.log(KarrTrace.CMD) {
                val resp = packet.command?.name ?: "cmd=${packet.commandCode}"
                "${expectedCommand.name} acknowledged: $resp payload=${KarrTrace.hex(packet.payload)}"
            }
            BleCommandExchangeResult.Acknowledged(response = packet, rawFrame = rawFrame)
        }
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 5_000L
    }

    private data class ReceivedResponse(
        val packet: QtPacket,
        val rawFrame: ByteArray,
    )
}
