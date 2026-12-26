package com.karr.key.ble

import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtProtocolCodec

/**
 * A "listening" command (remote test or remote learning) that the unit acknowledged, after which
 * its unsolicited pushes are worth showing next to the operation that started it. Display state
 * only: it sends nothing and reads nothing from the unit.
 */
data class ListeningSession(
    val command: QtCommand,
    val unitAddress: String,
    val startedAtMillis: Long,
)

/**
 * The session in effect after [command] with [payload], sent at [sentAtMillis], was acknowledged.
 * A start (payload 1) of a listening command replaces [current], its stop (payload 0) ends it, and
 * anything else leaves [current] unchanged.
 */
fun listeningSessionAfter(
    current: ListeningSession?,
    command: QtCommand,
    payload: List<Int>,
    unitAddress: String,
    sentAtMillis: Long,
): ListeningSession? {
    if (command != QtCommand.REMOTE_TEST_MODE && command != QtCommand.REMOTE_LEARN) return current
    return when (payload) {
        listOf(1) -> ListeningSession(command, unitAddress, sentAtMillis)
        listOf(0) -> current?.takeUnless { it.command == command }
        else -> current
    }
}

/** Whether the link is ready on the unit this session was started on. */
fun ListeningSession.targetsReadyUnit(bleState: BleSessionState): Boolean =
    unitAddress == (bleState as? BleSessionState.Ready)?.address

/**
 * The stop that ends this listening session: the same command carried with payload 0 — the stop
 * both REMOTE_LEARN and REMOTE_TEST_MODE use (see [listeningSessionAfter]). This only builds the
 * packet; a caller in the UI layer sends it on the live link. [ListeningSession] itself still sends
 * nothing.
 */
fun ListeningSession.stopPacket(): ByteArray =
    QtProtocolCodec.generateOriginal(command, byteArrayOf(0))

/**
 * The entries of the newest-first unit event [log] received since this session's start was sent, so
 * a push that beats the command's own acknowledgement is still included.
 */
fun ListeningSession.pushes(log: List<TimedVehicleEvent>): List<TimedVehicleEvent> =
    log.filter { it.receivedAtMillis >= startedAtMillis }
