package com.karr.key.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.karr.key.protocol.KarrUnitModel
import com.karr.key.protocol.QtSettingField
import com.karr.key.protocol.QtUnitSettings
import com.karr.key.protocol.SETTINGS_WRITE_UNVERIFIED_NOTICE
import com.karr.key.protocol.editableFields
import com.karr.key.protocol.writePatch
import com.karr.key.protocol.writePatchChangedOffsets

/** How many changed settings the write confirmation names before summarising the rest. */
private const val MAX_LISTED_CHANGES = 6

/**
 * A no-hex editor over a settings snapshot read from a unit. [baseline] is the raw payload
 * [current] was parsed from; [onWrite] receives that payload with only the edited bytes replaced,
 * and is never called when no byte would change. A non-null [writeBlockReason] disables writing.
 */
@Composable
fun UnitSettingsEditor(
    current: QtUnitSettings,
    baseline: ByteArray,
    model: KarrUnitModel,
    onWrite: (ByteArray) -> Unit,
    onDismiss: () -> Unit,
    writeBlockReason: String? = null,
) {
    var edited by remember(current) { mutableStateOf(current) }
    var confirming by remember(current) { mutableStateOf(false) }
    // Derived from the edited values each time: some fields and option lists depend on others.
    val fields = edited.editableFields(model)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit unit settings — ${model.displayName}") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                writeBlockReason?.let { reason ->
                    Text(reason, color = MaterialTheme.colorScheme.error)
                }
                fields.groupBy { it.section }.forEach { (section, sectionFields) ->
                    Text(
                        section.label,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.semantics { heading() },
                    )
                    sectionFields.forEach { field ->
                        key(field.id) {
                            when (field) {
                                is QtSettingField.Choice -> {
                                    var expanded by remember { mutableStateOf(false) }
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(field.label)
                                        Box {
                                            OutlinedButton(
                                                onClick = { expanded = true },
                                                modifier = Modifier.semantics {
                                                    contentDescription =
                                                        "${field.label}: ${field.selected.label}"
                                                },
                                            ) {
                                                Text(field.selected.label)
                                            }
                                            DropdownMenu(
                                                expanded = expanded,
                                                onDismissRequest = { expanded = false },
                                            ) {
                                                field.options.forEach { option ->
                                                    DropdownMenuItem(
                                                        text = { Text(option.label) },
                                                        onClick = {
                                                            expanded = false
                                                            edited = field.select(edited, option)
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                is QtSettingField.Number -> Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(field.label, modifier = Modifier.weight(1f))
                                    IconButton(
                                        onClick = {
                                            val value = (field.value - 1)
                                                .coerceIn(field.min, field.max)
                                            edited = field.set(edited, value)
                                        },
                                        enabled = field.value > field.min,
                                        modifier = Modifier.semantics {
                                            contentDescription = "Decrease ${field.label}"
                                        },
                                    ) {
                                        Text("−")
                                    }
                                    Text(
                                        field.value.toString(),
                                        modifier = Modifier.semantics {
                                            liveRegion = LiveRegionMode.Polite
                                            contentDescription = "${field.label}: ${field.value}"
                                        },
                                    )
                                    IconButton(
                                        onClick = {
                                            val value = (field.value + 1)
                                                .coerceIn(field.min, field.max)
                                            edited = field.set(edited, value)
                                        },
                                        enabled = field.value < field.max,
                                        modifier = Modifier.semantics {
                                            contentDescription = "Increase ${field.label}"
                                        },
                                    ) {
                                        Text("+")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { confirming = true },
                enabled = writeBlockReason == null,
            ) { Text("Review & write…") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                TextButton(onClick = { edited = current }) { Text("Revert") }
            }
        },
    )

    if (confirming) {
        val before = current.editableFields(model).associateBy { it.id }
        val changes = fields.mapNotNull { field ->
            val old = before[field.id]
            when {
                field is QtSettingField.Choice && old is QtSettingField.Choice &&
                    field.selected != old.selected ->
                    "${field.label}: ${old.selected.label} → ${field.selected.label}"
                field is QtSettingField.Number && old is QtSettingField.Number &&
                    field.value != old.value ->
                    "${field.label}: ${old.value} → ${field.value}"
                else -> null
            }
        }
        val changedOffsets =
            QtUnitSettings.writePatchChangedOffsets(baseline, current, edited, model)
        SendConfirmationDialog(
            title = "Write settings to unit?",
            message = buildString {
                append("This overwrites ALL unit settings on the connected unit. ")
                append("Physical effect is not confirmed.\n")
                append("$SETTINGS_WRITE_UNVERIFIED_NOTICE\n\n")
                append("Fields changed: ${changes.size}")
                changes.take(MAX_LISTED_CHANGES).forEach { append("\n$it") }
                if (changes.size > MAX_LISTED_CHANGES) {
                    append("\n+${changes.size - MAX_LISTED_CHANGES} more")
                }
                if (changedOffsets.isEmpty()) {
                    append("\n\nNo changes to write.")
                } else {
                    append("\n\nByte offsets changed: ${changedOffsets.joinToString(", ")}")
                }
                writeBlockReason?.let { append("\n\n$it") }
            },
            confirmEnabled = changedOffsets.isNotEmpty() && writeBlockReason == null,
            onConfirm = {
                confirming = false
                val patch = QtUnitSettings.writePatch(baseline, current, edited, model)
                if (patch != null) onWrite(patch)
            },
            onDismiss = { confirming = false },
        )
    }
}
