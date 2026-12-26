package com.karr.key.desktop.ui
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.karr.key.ble.BleController
import com.karr.key.ble.BleSessionState
import com.karr.key.ble.DiscoveredDevice
import com.karr.key.ble.KarrCandidateTier
import com.karr.key.ble.TimedVehicleEvent
import com.karr.key.ble.disconnectByUser
import com.karr.key.ble.orderedForConnection
import com.karr.key.ble.vehicleEventAgeLabel
import com.karr.key.data.journalDisconnect
import com.karr.key.desktop.data.DesktopOperationStore
import com.karr.key.desktop.resources.*
import com.karr.key.protocol.KarrVulnerabilityStatus
import com.karr.key.protocol.RecoveredDeviceOperation
import com.karr.key.protocol.RecoveredWorkflowCatalog
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.painterResource

@Composable
internal fun DeviceCenterScreen(
    controller: BleController,
    accessConfigured: Boolean,
    vulnerabilityByAddress: Map<String, KarrVulnerabilityStatus>,
    autoConnectReadEnabled: Boolean,
    onAutoConnectReadEnabledChanged: (Boolean) -> Unit,
    autoConnectSendOperationId: String,
    onAutoConnectSendOperationSelected: (String) -> Unit,
    favoriteAddress: String?,
    onToggleFavorite: (DiscoveredDevice) -> Unit,
    favoriteAutoConnectEnabled: Boolean,
    onFavoriteAutoConnectEnabledChanged: (Boolean) -> Unit,
    requestPermissions: (((Boolean) -> Unit) -> Unit),
    snackbar: SnackbarHostState,
    operationStore: DesktopOperationStore,
    vehicleEventLog: List<TimedVehicleEvent> = emptyList(),
    onClearVehicleEvents: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val devices by controller.devices.collectAsState()
    val karrDevices = karrDevicesForConnection(devices, favoriteAddress)
    val otherDevices = otherDevicesForConnection(devices)
    val karrUnitCount = karrDevices.size
    val nearbyCount = devices.size
    val scope = rememberCoroutineScope()
    var showOtherDevices by remember { mutableStateOf(false) }

    val startScan = {
        requestPermissions { granted ->
            if (granted) {
                controller.startScan().onFailure { failure ->
                    scope.launch {
                        snackbar.showSnackbar(failure.message ?: "BLE scan failed.")
                    }
                }
            } else {
                scope.launch {
                    snackbar.showSnackbar("Bluetooth permission was not granted.")
                }
            }
        }
    }

    ConnectionSection(
        state = state,
        accessConfigured = accessConfigured,
        vulnerabilityByAddress = vulnerabilityByAddress,
        nearbyCount = nearbyCount,
        karrDevices = karrDevices,
        otherDevices = otherDevices,
        karrUnitCount = karrUnitCount,
        showOtherDevices = showOtherDevices,
        onShowOtherDevicesChanged = { showOtherDevices = it },
        autoConnectReadEnabled = autoConnectReadEnabled,
        onAutoConnectReadEnabledChanged = onAutoConnectReadEnabledChanged,
        autoConnectSendOperationId = autoConnectSendOperationId,
        onAutoConnectSendOperationSelected = onAutoConnectSendOperationSelected,
        favoriteAddress = favoriteAddress,
        onToggleFavorite = onToggleFavorite,
        favoriteAutoConnectEnabled = favoriteAutoConnectEnabled,
        onFavoriteAutoConnectEnabledChanged = onFavoriteAutoConnectEnabledChanged,
        onScan = startScan,
        onStopScan = controller::stopScan,
        onDisconnect = {
            val unit = (controller.state.value as? BleSessionState.Ready)?.let { it.name ?: it.address }
            // Starts at once and cannot be cancelled, so leaving the screen never strands the link.
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                withContext(NonCancellable) {
                    journalDisconnect(controller.disconnectByUser(), unit) { operationStore }
                }
            }
        },
        onRetryReconnect = {
            controller.retryReconnect().onFailure { failure ->
                scope.launch {
                    snackbar.showSnackbar(
                        failure.message ?: "Automatic reconnect could not be retried.",
                    )
                }
            }
        },
        onConnect = { device ->
            controller.connect(device.address).onFailure { failure ->
                scope.launch {
                    snackbar.showSnackbar(
                        failure.message ?: "Connection failed.",
                    )
                }
            }
        },
        vehicleEventLog = vehicleEventLog,
        onClearVehicleEvents = onClearVehicleEvents,
        modifier = modifier,
    )
}

@Composable
internal fun FavoriteAutoConnectCard(
    favoriteAddress: String?,
    enabled: Boolean,
    accessConfigured: Boolean,
    onEnabledChange: (Boolean) -> Unit,
) {
    val hasFavorite = !favoriteAddress.isNullOrBlank()
    OutlinedCard(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .toggleable(
                    value = enabled,
                    enabled = (accessConfigured || enabled) && hasFavorite,
                    role = Role.Switch,
                    onValueChange = onEnabledChange,
                ),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "Auto-connect to my vehicle",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    if (hasFavorite) {
                        "Connects automatically when your starred vehicle is nearby, then " +
                            "stays connected. Turns off the research sweep."
                    } else {
                        "Star a vehicle in the list below to enable this."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = enabled && hasFavorite,
                enabled = (accessConfigured || enabled) && hasFavorite,
                onCheckedChange = null,
            )
        }
    }
}

@Composable
private fun AutoConnectCard(
    enabled: Boolean,
    accessConfigured: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    selectedOperationId: String,
    onOperationSelected: (String) -> Unit,
) {
    val operations = remember { RecoveredWorkflowCatalog.autoConnectOperations }
    val selectedOperation = remember(selectedOperationId, operations) {
        operations.firstOrNull { it.id == selectedOperationId } ?: operations.firstOrNull()
    }
    val selectedLabel = selectedOperation?.label ?: "Read unit state"
    var expanded by remember { mutableStateOf(false) }
    var pendingArm by remember { mutableStateOf<PendingSweepArm?>(null) }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val onAutoConnectToggle: (Boolean) -> Unit = { want ->
                val operation = selectedOperation
                if (want && operation != null && operation.requiresSendConfirmation) {
                    pendingArm = PendingSweepArm(operation) { onEnabledChange(true) }
                } else {
                    onEnabledChange(want)
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = enabled,
                        enabled = accessConfigured || enabled,
                        role = Role.Switch,
                        onValueChange = onAutoConnectToggle,
                    ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        "Auto-connect & send",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        "While scanning, automatically connects to each confirmed KARR unit " +
                            "found, sends the selected operation once connected, then disconnects " +
                            "and resumes scanning. Any read result is saved to the map.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = enabled,
                    enabled = accessConfigured || enabled,
                    onCheckedChange = null,
                )
            }
            Text(
                "Operation to send",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Box(Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { expanded = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("auto-connect-operation"),
                ) {
                    Text(selectedLabel, modifier = Modifier.weight(1f))
                    Text("▾", modifier = Modifier.clearAndSetSemantics {})
                }
                DropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                ) {
                    operations.forEach { operation ->
                        DropdownMenuItem(
                            text = { Text(operation.label) },
                            onClick = {
                                expanded = false
                                if (enabled && operation.requiresSendConfirmation) {
                                    pendingArm = PendingSweepArm(operation) {
                                        onOperationSelected(operation.id)
                                    }
                                } else {
                                    onOperationSelected(operation.id)
                                }
                            },
                            modifier = Modifier.testTag("auto-connect-operation:${operation.id}"),
                        )
                    }
                }
            }
        }
    }

    pendingArm?.let { arm ->
        ConfirmArmSweepDialog(
            operationLabel = arm.operation.label,
            command = arm.operation.command,
            payload = arm.operation.payload,
            onConfirm = {
                pendingArm = null
                arm.commit()
            },
            onDismiss = { pendingArm = null },
        )
    }
}

private class PendingSweepArm(
    val operation: RecoveredDeviceOperation,
    val commit: () -> Unit,
)

/**
 * The device-list placeholder shown while no KARR unit is in range: a status line plus, once a
 * scan has finished empty, a brief cause hint so a first-run user knows what to check. Extracted so
 * the render harness screenshots the real composable.
 */
@Composable
internal fun ScanEmptyState(scanning: Boolean, modifier: Modifier = Modifier) {
    if (scanning) {
        Text(
            "Scanning for KARR signals.",
            modifier = modifier,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "No KARR signals found.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Make sure the unit is powered and within Bluetooth range.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ConnectionSection(
    state: BleSessionState,
    accessConfigured: Boolean,
    vulnerabilityByAddress: Map<String, KarrVulnerabilityStatus>,
    nearbyCount: Int,
    karrDevices: List<DiscoveredDevice>,
    otherDevices: List<DiscoveredDevice>,
    karrUnitCount: Int,
    showOtherDevices: Boolean,
    onShowOtherDevicesChanged: (Boolean) -> Unit,
    autoConnectReadEnabled: Boolean,
    onAutoConnectReadEnabledChanged: (Boolean) -> Unit,
    autoConnectSendOperationId: String,
    onAutoConnectSendOperationSelected: (String) -> Unit,
    favoriteAddress: String?,
    onToggleFavorite: (DiscoveredDevice) -> Unit,
    favoriteAutoConnectEnabled: Boolean,
    onFavoriteAutoConnectEnabledChanged: (Boolean) -> Unit,
    onScan: () -> Unit,
    onStopScan: () -> Unit,
    onDisconnect: () -> Unit,
    onRetryReconnect: () -> Unit,
    onConnect: (DiscoveredDevice) -> Unit,
    vehicleEventLog: List<TimedVehicleEvent> = emptyList(),
    onClearVehicleEvents: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 16.dp,
            top = 20.dp,
            end = 16.dp,
            bottom = 32.dp,
        ),
    ) {
        item {
            SectionHeader(
                title = "Connection",
                supportingText = "Unexpected drops reconnect automatically.",
            )
        }
        item {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = state.connectionStatusLabel(),
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (!accessConfigured) {
                        Text(
                            "Enter an access key before connecting to a KARR unit.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = if (state is BleSessionState.Scanning) {
                                onStopScan
                            } else {
                                onScan
                            },
                            enabled = state is BleSessionState.Scanning || state.canScan(),
                        ) {
                            Icon(
                                painter = painterResource(
                                    if (state is BleSessionState.Scanning) {
                                        Res.drawable.ic_stop
                                    } else {
                                        Res.drawable.ic_wifi
                                    },
                                ),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = if (state is BleSessionState.Scanning) "Stop" else "Scan",
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                        if (state is BleSessionState.ReconnectFailed) {
                            OutlinedButton(onClick = onRetryReconnect) {
                                Text("Retry reconnect")
                            }
                        }
                        OutlinedButton(
                            onClick = onDisconnect,
                            enabled = state.canDisconnect(),
                        ) {
                            Icon(
                                painter = painterResource(Res.drawable.ic_block),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = if (
                                    state is BleSessionState.Reconnecting ||
                                    state is BleSessionState.ReconnectFailed
                                ) {
                                    "Cancel reconnect"
                                } else {
                                    "Disconnect"
                                },
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                    }
                }
            }
        }
        item {
            FavoriteAutoConnectCard(
                favoriteAddress = favoriteAddress,
                enabled = favoriteAutoConnectEnabled,
                accessConfigured = accessConfigured,
                onEnabledChange = onFavoriteAutoConnectEnabledChanged,
            )
        }
        item {
            AutoConnectCard(
                enabled = autoConnectReadEnabled,
                accessConfigured = accessConfigured,
                onEnabledChange = onAutoConnectReadEnabledChanged,
                selectedOperationId = autoConnectSendOperationId,
                onOperationSelected = onAutoConnectSendOperationSelected,
            )
        }
        item {
            SectionHeader(
                title = scanCountLabel(
                    karrUnitCount,
                    nearbyCount,
                ),
            )
        }
        if (karrDevices.isEmpty()) {
            item {
                ScanEmptyState(scanning = state is BleSessionState.Scanning)
            }
        } else {
            items(karrDevices, key = { "karr:${it.address}" }) { device ->
                DiscoveredDeviceCard(
                    device = device,
                    vulnerability = vulnerabilityByAddress[device.address.uppercase()],
                    onConnect = if (device.manualProbeEligible) {
                        { onConnect(device) }
                    } else {
                        null
                    },
                    isFavorite = device.address.equals(favoriteAddress, ignoreCase = true),
                    onToggleFavorite = { onToggleFavorite(device) },
                    connectEnabled = accessConfigured,
                )
            }
        }
        if (otherDevices.isNotEmpty()) {
            item {
                OutlinedButton(
                    onClick = {
                        onShowOtherDevicesChanged(!showOtherDevices)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (showOtherDevices) {
                            "Hide other nearby (${otherDevices.size})"
                        } else {
                            "Show other nearby (${otherDevices.size})"
                        },
                    )
                }
            }
        }
        if (showOtherDevices) {
            item {
                SectionHeader(
                    title = "Other nearby advertisements",
                    supportingText = "No recovered KARR identifier was found.",
                )
            }
            items(otherDevices, key = { "other:${it.address}" }) { device ->
                DiscoveredDeviceCard(device = device, vulnerability = null, onConnect = null)
            }
        }
        if (vehicleEventLog.isNotEmpty()) {
            item {
                VehicleEventLogCard(
                    vehicleEventLog = vehicleEventLog,
                    onClearVehicleEvents = onClearVehicleEvents,
                )
            }
        }
    }
}

/**
 * The live "Recent unit events" readout. Lives on the Device screen (not Home) so the scrolling
 * command/event log sits alongside the connection it describes; Home keeps only the one-line
 * glance inside [UnitStatusCard].
 */
@Composable
private fun VehicleEventLogCard(
    vehicleEventLog: List<TimedVehicleEvent>,
    onClearVehicleEvents: () -> Unit,
) {
    // Gentle ticker so the age labels stay fresh without a new event.
    var nowMillis by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            nowMillis = System.currentTimeMillis()
        }
    }
    OutlinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("device-vehicle-events-card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Recent unit events",
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                CopyButton(
                    text = buildString {
                        appendLine("Recent unit events")
                        vehicleEventLog.forEach { event ->
                            appendLine()
                            appendLine(
                                "${event.record.description} — " +
                                    vehicleEventAgeLabel(nowMillis, event.receivedAtMillis),
                            )
                            appendLine(event.record.rawHex)
                        }
                    }.trim(),
                    contentDescription = "Copy unit events",
                )
                TextButton(
                    onClick = onClearVehicleEvents,
                    modifier = Modifier.semantics { contentDescription = "Clear unit events" },
                ) {
                    Text("Clear")
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                vehicleEventLog.forEach { event ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = event.record.description,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = vehicleEventAgeLabel(nowMillis, event.receivedAtMillis),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = event.record.rawHex,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DiscoveredDeviceCard(
    device: DiscoveredDevice,
    vulnerability: KarrVulnerabilityStatus?,
    onConnect: (() -> Unit)?,
    isFavorite: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null,
    connectEnabled: Boolean = true,
) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    device.name ?: "Unnamed BLE device",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isFavorite) {
                    Text(
                        "Favorite",
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                if (onToggleFavorite != null) {
                    IconButton(
                        onClick = onToggleFavorite,
                        modifier = Modifier.testTag("favorite-toggle:${device.address}"),
                    ) {
                        Icon(
                            painter = painterResource(
                                if (isFavorite) {
                                    Res.drawable.ic_star
                                } else {
                                    Res.drawable.ic_star_border
                                },
                            ),
                            contentDescription = if (isFavorite) {
                                "Remove ${device.name ?: device.address} from favorites"
                            } else {
                                "Set ${device.name ?: device.address} as favorite"
                            },
                            tint = if (isFavorite) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
            CodeSurface("${device.address}  RSSI ${device.rssi}")
            val isConfirmed =
                device.classification.tier == KarrCandidateTier.CONFIRMED_FORMAT
            Text(
                device.classificationDescription(),
                color = if (isConfirmed) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                style = MaterialTheme.typography.bodySmall,
            )
            device.vulnerabilityBadgeStatus(vulnerability)?.let { status ->
                VulnerabilityBadge(status, canConnect = device.manualProbeEligible)
            }
            if (device.classification.isCandidate && !device.connectable) {
                Text(
                    "Broadcast-only advertisement; connection unavailable.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (onConnect != null) {
                val actionLabel = device.connectionActionLabel()
                OutlinedButton(
                    onClick = onConnect,
                    enabled = connectEnabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription = "$actionLabel ${device.name ?: device.address}"
                        },
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}

/**
 * A proven-status chip on a scanned unit's card. Both units advertise identically, so this is the
 * only at-a-glance tell between the vulnerable unit and a patched one; it appears once a connection
 * has proved the unit's status (and persists via its stored profile across later scans). Until
 * then a KARR candidate carries a neutral "unknown" chip.
 */
@Composable
private fun VulnerabilityBadge(status: KarrVulnerabilityStatus, canConnect: Boolean) {
    val (label, color) = when (status) {
        KarrVulnerabilityStatus.VULNERABLE ->
            "⚠️ Vulnerable — answers the legacy challenge" to
                MaterialTheme.colorScheme.error
        KarrVulnerabilityStatus.PATCHED ->
            "🛡️ Patched — refused the legacy handshake" to
                MaterialTheme.colorScheme.primary
        KarrVulnerabilityStatus.UNKNOWN ->
            (if (canConnect) "Status unknown — connect to test" else "Status unknown") to
                MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        label,
        color = color,
        style = MaterialTheme.typography.labelLarge,
        // Only a proven verdict is announced; every untested card would otherwise speak up.
        modifier = if (status == KarrVulnerabilityStatus.UNKNOWN) {
            Modifier
        } else {
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        },
    )
}

/** The status chip for a scan result, or null for devices that are not KARR candidates. */
internal fun DiscoveredDevice.vulnerabilityBadgeStatus(
    recorded: KarrVulnerabilityStatus?,
): KarrVulnerabilityStatus? =
    if (classification.isCandidate) recorded ?: KarrVulnerabilityStatus.UNKNOWN else null

private fun BleSessionState.canDisconnect(): Boolean =
    this is BleSessionState.Ready ||
        this is BleSessionState.Reconnecting ||
        this is BleSessionState.ReconnectFailed ||
        this is BleSessionState.Connecting ||
        this is BleSessionState.DiscoveringUart ||
        this is BleSessionState.UartSubscribed ||
        this is BleSessionState.AuthenticationRequired ||
        this is BleSessionState.Authenticating

private fun BleSessionState.canScan(): Boolean =
    this is BleSessionState.Idle ||
        this is BleSessionState.Error ||
        this is BleSessionState.PatchedUnitDetected ||
        this is BleSessionState.ReconnectFailed

internal fun BleSessionState.connectionStatusLabel(): String = when (this) {
    BleSessionState.Idle -> "Not connected"
    BleSessionState.Scanning -> "Scanning"
    is BleSessionState.Reconnecting ->
        "Reconnecting to $serial (attempt $attempt of $maxAttempts): $step"
    is BleSessionState.ReconnectFailed ->
        "Reconnect to $serial stopped after $attempts attempts: $message"
    is BleSessionState.Connecting -> "Connecting to $address"
    is BleSessionState.DiscoveringUart -> "Discovering KARR UART on $address"
    is BleSessionState.UartSubscribed ->
        "Bluetooth connected: ${name ?: address}; waiting for KARR authentication"
    is BleSessionState.AuthenticationRequired ->
        "KARR authentication required: ${name ?: address} " +
            "($challengeBytes-byte challenge). Bluetooth link is healthy."
    is BleSessionState.Authenticating ->
        "Authenticating ${name ?: address}: $step"
    is BleSessionState.Ready ->
        "Authenticated and ready: ${name ?: address}; " +
            listOfNotNull(
                unitModel?.displayName,
                unitMode?.let { mode -> "${mode.displayName} mode" },
            ).ifEmpty {
                listOf("compatibility details not identified")
            }.joinToString("; ")
    is BleSessionState.PatchedUnitDetected ->
        "Patched unit: ${name ?: address} — refused the legacy authentication handshake, so it is " +
            "not vulnerable to this technique. $evidence"
    is BleSessionState.Error -> "Error: $message"
}

/** Short form of [connectionStatusLabel] for an operation button that cannot run yet. */
internal fun BleSessionState.blockedActionLabel(): String = when (this) {
    BleSessionState.Idle -> "Not connected"
    BleSessionState.Scanning -> "Scanning"
    is BleSessionState.Reconnecting -> "Reconnecting"
    is BleSessionState.ReconnectFailed -> "Reconnect failed"
    is BleSessionState.Connecting,
    is BleSessionState.DiscoveringUart,
    -> "Connecting"
    is BleSessionState.UartSubscribed,
    is BleSessionState.Authenticating,
    -> "Authenticating"
    is BleSessionState.AuthenticationRequired -> "Auth required"
    is BleSessionState.Ready -> "Ready"
    is BleSessionState.PatchedUnitDetected -> "Patched unit"
    is BleSessionState.Error -> "Error"
}

internal fun scanCountLabel(
    karrUnitCount: Int,
    nearbyCount: Int,
): String {
    val karrUnits = if (karrUnitCount == 1) {
        "1 KARR unit"
    } else {
        "$karrUnitCount KARR units"
    }
    return "$karrUnits / $nearbyCount nearby"
}

internal fun karrDevicesForConnection(
    devices: List<DiscoveredDevice>,
    favoriteAddress: String? = null,
): List<DiscoveredDevice> = devices
    .filter { it.classification.isCandidate }
    .orderedForConnection(favoriteAddress)

internal fun DiscoveredDevice.classificationDescription(): String =
    when (classification.tier) {
        KarrCandidateTier.CONFIRMED_FORMAT ->
            "Confirmed KARR format: ${classification.evidence}"
        KarrCandidateTier.POSSIBLE ->
            "Possible KARR match: ${classification.evidence}"
        KarrCandidateTier.OTHER -> classification.evidence
    }

internal fun DiscoveredDevice.connectionActionLabel(): String =
    if (classification.tier == KarrCandidateTier.CONFIRMED_FORMAT) {
        "Connect"
    } else {
        "Probe connection"
    }

internal fun otherDevicesForConnection(
    devices: List<DiscoveredDevice>,
): List<DiscoveredDevice> = devices.filter {
    it.classification.tier == KarrCandidateTier.OTHER
}
