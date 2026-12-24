package com.karr.key.auto

import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtSecurityState
import com.karr.key.protocol.RecoveredDeviceOperation

/**
 * The connected screen's lock/unlock shortcut. The row's title is fixed (see ConnectionScreen) and
 * only [detail] and the tap target vary with the armed state, so a change stays a ListTemplate
 * refresh rather than spending one of the task's five template steps. Both kinds confirm before
 * anything sends.
 */
internal sealed interface CarSecurityEntry {
    /** The line shown under the fixed row title. */
    val detail: String

    /** One state-appropriate action, named in [detail]; tapping opens that action's confirmation. */
    data class Direct(
        val operation: RecoveredDeviceOperation,
        override val detail: String,
    ) : CarSecurityEntry

    /** Tapping opens the operations list: the state is unknown, or the action isn't available here. */
    data class Choose(override val detail: String) : CarSecurityEntry
}

/**
 * Unlock while armed, lock while disarmed, and a choice while [armed] is unknown (never a guess).
 * ALWAYS returns an entry so the row is a fixed presence (never appears or disappears): when the
 * state-appropriate action isn't among [operations] or isn't [isAvailable], it becomes a [Choose]
 * that routes to the full list instead of vanishing.
 */
internal fun securityEntry(
    armed: QtSecurityState?,
    operations: List<RecoveredDeviceOperation>,
    isAvailable: (RecoveredDeviceOperation) -> Boolean,
): CarSecurityEntry {
    val commands = when (armed) {
        QtSecurityState.ARMED -> listOf(QtCommand.UNLOCK_DOORS)
        QtSecurityState.DISARMED -> listOf(QtCommand.LOCK_DOORS)
        null -> listOf(QtCommand.LOCK_DOORS, QtCommand.UNLOCK_DOORS)
    }
    val offered = commands
        .mapNotNull { command -> operations.firstOrNull { it.command == command } }
        .filter(isAvailable)
    return when {
        offered.size == 1 -> CarSecurityEntry.Direct(offered.single(), offered.single().label)
        offered.isEmpty() -> CarSecurityEntry.Choose("Not available here")
        else -> CarSecurityEntry.Choose("Choose lock or unlock")
    }
}

/** The everyday car actions, most urgent first. */
private val FREQUENT_COMMANDS = listOf(
    QtCommand.LOCK_DOORS,
    QtCommand.UNLOCK_DOORS,
    QtCommand.SILENT_LOCK,
    QtCommand.SILENT_UNLOCK,
    QtCommand.VEHICLE_CONTROL,
    QtCommand.CHANGE_MODE,
    QtCommand.READ_STATE,
    QtCommand.READ_VEHICLE_BATTERY_VOLTAGE,
)

/** Everyday actions first, then the other reads, then the rest, alphabetical within each. */
internal fun List<RecoveredDeviceOperation>.frequentFirst(): List<RecoveredDeviceOperation> =
    sortedWith(
        compareBy<RecoveredDeviceOperation> { operation ->
            FREQUENT_COMMANDS.indexOf(operation.command).takeIf { it >= 0 } ?: FREQUENT_COMMANDS.size
        }
            .thenBy { it.category != "Reads" }
            .thenBy { it.label },
    )
