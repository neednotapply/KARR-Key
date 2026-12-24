package com.karr.key.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.karr.key.protocol.KarrUnitModel
import com.karr.key.protocol.ViolationInhibit
import com.karr.key.protocol.ViolationInhibitInput
import java.util.Locale

/** A no-hex editor over the violation-inhibit mask read from a unit. */
@Composable
fun InhibitEditor(
    currentMask: Int,
    model: KarrUnitModel,
    onWrite: (Set<ViolationInhibitInput>) -> Unit,
    onDismiss: () -> Unit,
) {
    val seed = remember(currentMask, model) { ViolationInhibit.parse(currentMask, model) }
    var selected by remember(seed) { mutableStateOf(seed) }
    var confirming by remember(seed) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("inhibit-editor"),
        title = { Text("Disable triggers — ${model.displayName}") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Turn a trigger on to inhibit (disable) it on the unit. Sending replaces the " +
                        "entire inhibit mask, setting exactly the selected triggers, the same as " +
                        "the customer app.",
                    style = MaterialTheme.typography.bodySmall,
                )
                val unmapped = ViolationInhibit.unmappedBits(currentMask, model)
                if (unmapped != 0) {
                    Text(
                        "This unit also has unrecognized inhibit flags " +
                            "(0x%04X".format(Locale.US, unmapped) + ") this editor can't show; " +
                            "writing will clear them — the customer app does the same.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                ViolationInhibitInput.entries.forEach { input ->
                    val checked = input in selected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = checked,
                                role = Role.Switch,
                                onValueChange = { on ->
                                    selected = if (on) selected + input else selected - input
                                },
                            )
                            .testTag("inhibit-switch:${input.name}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(input.label(model), modifier = Modifier.weight(1f))
                        Switch(checked = checked, onCheckedChange = null)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { confirming = true },
                enabled = selected != seed,
                modifier = Modifier.testTag("inhibit-editor-write"),
            ) {
                Text("Review & write…")
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                TextButton(onClick = { selected = seed }) { Text("Revert") }
            }
        },
    )

    if (confirming) {
        val changes = ViolationInhibitInput.entries.mapNotNull { input ->
            when {
                input in selected && input !in seed -> "${input.label(model)}: inhibit ON"
                input !in selected && input in seed -> "${input.label(model)}: inhibit OFF"
                else -> null
            }
        }
        SendConfirmationDialog(
            title = "Write violation inhibits to unit?",
            message = buildString {
                append("This replaces the ENTIRE inhibit mask on the connected unit. ")
                append("Physical effect is not confirmed.\n\n")
                append("Triggers changed: ${changes.size}")
                changes.forEach { append("\n$it") }
            },
            onConfirm = {
                confirming = false
                onWrite(selected)
            },
            onDismiss = { confirming = false },
        )
    }
}
