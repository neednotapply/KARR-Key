package com.karr.key.desktop.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtCommandRisk
import com.karr.key.protocol.RecoveredDeviceAction
import com.karr.key.protocol.profile

/** Article plus adjective for a risk level, for use before "command". */
internal fun QtCommandRisk.phrase(): String = when (this) {
    QtCommandRisk.SAFE_READ -> "a read"
    QtCommandRisk.STATE_CHANGE -> "a state-changing"
    QtCommandRisk.DESTRUCTIVE -> "a destructive"
}

/** The one send confirmation, shared by the Command Console and the guided operation screens. */
@Composable
internal fun SendConfirmationDialog(
    title: String,
    message: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmEnabled: Boolean = true,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message, modifier = Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = confirmEnabled,
                modifier = Modifier.testTag("command-confirm-send"),
            ) {
                Text("Send")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Confirmation for a guided action that [RecoveredDeviceAction.requiresSendConfirmation]. */
@Composable
internal fun ConfirmActionDialog(
    action: RecoveredDeviceAction,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val profile = action.command.profile
    val kind = when {
        action.experimental && profile.risk == QtCommandRisk.DESTRUCTIVE ->
            "a destructive, experimental"
        action.experimental -> "an experimental"
        else -> profile.risk.phrase()
    }
    val payload = if (action.payload.isEmpty()) {
        ""
    } else {
        action.payload.joinToString(" ", prefix = " with payload ") { value ->
            value.toString(16).uppercase().padStart(2, '0')
        }
    }
    val detail = if (action.experimental) action.description else profile.note ?: action.description
    val summary = "This is $kind command (${action.command.name}$payload) on the " +
        "${profile.layer.label} layer. $detail Send it to the connected unit?"
    SendConfirmationDialog(
        title = "Send ${action.label}?",
        // The original app's own question, when it had one, leads.
        message = action.confirmationPrompt?.let { prompt -> "$prompt\n\n$summary" } ?: summary,
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

/**
 * Confirmation for arming an auto-connect sweep whose selected operation
 * [com.karr.key.protocol.RecoveredDeviceOperation.requiresSendConfirmation]. Unlike a one-shot send,
 * an armed sweep sends the operation to every confirmed unit it finds, so the wording names that
 * repeated reach rather than a single connected unit.
 */
@Composable
internal fun ConfirmArmSweepDialog(
    operationLabel: String,
    command: QtCommand,
    payload: List<Int>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val profile = command.profile
    val payloadText = if (payload.isEmpty()) {
        ""
    } else {
        payload.joinToString(" ", prefix = " with payload ") { value ->
            value.toString(16).uppercase().padStart(2, '0')
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Arm auto-connect sweep?") },
        text = {
            Text(
                "While armed, this sends \"$operationLabel\" — ${profile.risk.phrase()} " +
                    "command (${command.name}$payloadText) — to every confirmed KARR unit it finds, " +
                    "then disconnects and scans for the next. It repeats on each unit until you turn " +
                    "it off.",
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("sweep-confirm-arm")) {
                Text("Arm")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
