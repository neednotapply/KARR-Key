package com.karr.key.desktop.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.karr.key.protocol.QtCommandRisk
import com.karr.key.protocol.RecoveredDeviceAction
import com.karr.key.protocol.profile

/** The one send confirmation, shared by the Command Console and the guided operation screens. */
@Composable
internal fun SendConfirmationDialog(
    title: String,
    message: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("command-confirm-send")) {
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
        else -> "a ${profile.risk.label.lowercase()}"
    }
    val payload = if (action.payload.isEmpty()) {
        ""
    } else {
        action.payload.joinToString(" ", prefix = " with payload ") { value ->
            value.toString(16).uppercase().padStart(2, '0')
        }
    }
    val detail = if (action.experimental) action.description else profile.note ?: action.description
    SendConfirmationDialog(
        title = "Send ${action.label}?",
        message = "This is $kind command (${action.command.name}$payload) on the " +
            "${profile.layer.label} layer. $detail Send it to the connected unit?",
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}
