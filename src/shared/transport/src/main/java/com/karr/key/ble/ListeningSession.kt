package com.karr.key.ble

import com.karr.key.protocol.QtCommand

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

/**
 * The entries of the newest-first unit event [log] received since this session's start was sent, so
 * a push that beats the command's own acknowledgement is still included.
 */
fun ListeningSession.pushes(log: List<TimedVehicleEvent>): List<TimedVehicleEvent> =
    log.filter { it.receivedAtMillis >= startedAtMillis }
