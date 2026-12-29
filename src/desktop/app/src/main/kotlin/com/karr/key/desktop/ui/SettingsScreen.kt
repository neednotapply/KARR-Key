package com.karr.key.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.karr.key.ble.BleController
import com.karr.key.ble.BleSessionState
import com.karr.key.ble.KarrGatt
import com.karr.key.data.LocalOperation
import com.karr.key.data.MapHistoryImportSummary
import com.karr.key.data.OperationHistoryFormatter
import com.karr.key.desktop.data.DesktopDeviceProfileStore
import com.karr.key.desktop.data.DesktopDeviceReadStore
import com.karr.key.desktop.data.DesktopMapHistoryStore
import com.karr.key.desktop.data.DesktopOperationStore
import com.karr.key.protocol.DeviceKeyProvisioning
import com.karr.key.protocol.DeviceKeyPurpose
import com.karr.key.protocol.PacketParseResult
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtProtocolCodec
import com.karr.key.protocol.ResearchKeyEncoding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant

@Composable
internal fun SettingsScreen(
    controller: BleController,
    deviceKeys: DeviceKeyProvisioning,
    mapHistoryStore: DesktopMapHistoryStore,
    deviceReadStore: DesktopDeviceReadStore,
    deviceProfileStore: DesktopDeviceProfileStore,
    operationStore: DesktopOperationStore,
    section: SettingsSection,
    onSectionSelected: (SettingsSection) -> Unit,
    onProvisioningChanged: () -> Unit,
    requestMapHistoryExport: (((Result<Int>) -> Unit) -> Unit),
    requestMapHistoryImport: (((Result<MapHistoryImportSummary>) -> Unit) -> Unit),
    requestKeyFileImport: (((Result<String>) -> Unit) -> Unit),
    snackbar: SnackbarHostState,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val state by controller.state.collectAsState()

    var historyCount by remember { mutableStateOf<Int?>(null) }
    // Covers de-duplication only: a cancelled export/import picker never calls back.
    var mapBusy by remember { mutableStateOf(false) }
    var pasteKeyFileOpen by remember { mutableStateOf(false) }

    // Credential text intentionally uses remember, never rememberSaveable.
    var customerKeyInput by remember { mutableStateOf("") }
    var dealerKeyInput by remember { mutableStateOf("") }
    var customerSaveAttempted by remember { mutableStateOf(false) }
    var dealerSaveAttempted by remember { mutableStateOf(false) }
    var customerKeyProvisioned by remember(deviceKeys) {
        mutableStateOf(deviceKeys.isProvisioned(DeviceKeyPurpose.CUSTOMER))
    }
    var dealerKeyProvisioned by remember(deviceKeys) {
        mutableStateOf(deviceKeys.isProvisioned(DeviceKeyPurpose.DEALER))
    }
    var pendingClear by remember { mutableStateOf<DeviceKeyPurpose?>(null) }
    var pendingMapHistoryClear by remember { mutableStateOf(false) }

    var lastNotification by remember { mutableStateOf<String?>(null) }
    var selfTest by remember { mutableStateOf<String?>(null) }

    fun saveKey(
        purpose: DeviceKeyPurpose,
        input: String,
        clearInput: () -> Unit,
        markProvisioned: () -> Unit,
    ) {
        val parsed = ResearchKeyEncoding.parseLegacyHex(input)
        val key = parsed.getOrElse { failure ->
            scope.launch {
                snackbar.showSnackbar(
                    failure.message ?: "The research key is invalid.",
                )
            }
            return
        }
        val saved = try {
            deviceKeys.provision(purpose, key)
        } finally {
            key.fill(0)
        }
        saved.onSuccess {
            clearInput()
            markProvisioned()
            onProvisioningChanged()
            scope.launch {
                snackbar.showSnackbar("Key encrypted locally.")
            }
        }.onFailure { failure ->
            scope.launch {
                snackbar.showSnackbar(
                    failure.message ?: "The key could not be stored.",
                )
            }
        }
    }

    // Mirrors the Android key-file import: parse the delivery JSON with the shared core, provision
    // whichever of Customer/Dealer it carries, then wipe the key material. The file's text is never
    // retained — only the encrypted keys are stored.
    // Returns why nothing was imported, so the caller can show it where the input came from, or
    // null once at least one key is stored.
    fun importKeyFile(content: String): String? {
        val file = parseResearchKeyFile(content).getOrElse { failure ->
            return failure.message ?: "The key file is invalid."
        }
        val imported = mutableListOf<String>()
        var failureMessage: String? = null
        try {
            file.customer?.let { key ->
                deviceKeys.provision(DeviceKeyPurpose.CUSTOMER, key)
                    .onSuccess {
                        customerKeyInput = ""
                        customerSaveAttempted = false
                        customerKeyProvisioned = true
                        imported += "Customer"
                    }
                    .onFailure { failureMessage = it.message }
            }
            file.dealer?.let { key ->
                deviceKeys.provision(DeviceKeyPurpose.DEALER, key)
                    .onSuccess {
                        dealerKeyInput = ""
                        dealerSaveAttempted = false
                        dealerKeyProvisioned = true
                        imported += "Dealer"
                    }
                    .onFailure { failureMessage = it.message }
            }
        } finally {
            file.wipe()
        }
        if (imported.isEmpty()) return failureMessage ?: "The key could not be stored."
        onProvisioningChanged()
        scope.launch {
            snackbar.showSnackbar(
                when {
                    failureMessage != null ->
                        "Imported ${imported.joinToString(" and ")} key; the other could not be stored."
                    else -> "${imported.joinToString(" and ")} key encrypted locally."
                },
            )
        }
        return null
    }

    LaunchedEffect(mapHistoryStore) {
        historyCount = withContext(Dispatchers.IO) { mapHistoryStore.count() }
    }

    LaunchedEffect(controller) {
        controller.notifications.collectLatest { bytes ->
            lastNotification = when (val parsed = QtProtocolCodec.parse(bytes)) {
                is PacketParseResult.Success -> {
                    val command = parsed.packet.command?.name
                        ?: "COMMAND_${parsed.packet.commandCode}"
                    "${bytes.toHex()} → $command (${parsed.packet.payload.size} data bytes)"
                }
                is PacketParseResult.Failure -> "${bytes.toHex()} → ${parsed.reason}"
            }
        }
    }

    pendingClear?.let { purpose ->
        AlertDialog(
            onDismissRequest = { pendingClear = null },
            title = { Text("Clear stored key?") },
            text = {
                Text(
                    "This removes the encrypted ${purpose.displayName()} key from this device, " +
                        "along with any damaged key file the app has kept. " +
                        "The corresponding operations will lock again.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingClear = null
                        val failure = runCatching { deviceKeys.remove(purpose) }.exceptionOrNull()
                        if (failure != null) {
                            scope.launch {
                                snackbar.showSnackbar(
                                    failure.message ?: "The key could not be cleared.",
                                )
                            }
                            return@TextButton
                        }
                        when (purpose) {
                            DeviceKeyPurpose.CUSTOMER -> {
                                customerKeyInput = ""
                                customerKeyProvisioned = false
                                customerSaveAttempted = false
                            }
                            DeviceKeyPurpose.DEALER -> {
                                dealerKeyInput = ""
                                dealerKeyProvisioned = false
                                dealerSaveAttempted = false
                            }
                            DeviceKeyPurpose.PER_UNIT_ENCRYPTION -> Unit
                        }
                        onProvisioningChanged()
                        scope.launch { snackbar.showSnackbar("Stored key cleared.") }
                    },
                ) {
                    Text("Clear key")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingClear = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    if (pasteKeyFileOpen) {
        PasteKeyFileDialog(
            onDismiss = { pasteKeyFileOpen = false },
            onImport = { text ->
                importKeyFile(text).also { error ->
                    if (error == null) pasteKeyFileOpen = false
                }
            },
        )
    }

    if (pendingMapHistoryClear) {
        AlertDialog(
            onDismissRequest = { pendingMapHistoryClear = false },
            title = { Text("Clear map history?") },
            text = {
                Text(
                    "This permanently removes all saved map observations, stored unit reads, " +
                        "and device profiles. This cannot be undone.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingMapHistoryClear = false
                        scope.launch {
                            // Each on its own: one that fails must not leave the rest behind.
                            val failure = withContext(Dispatchers.IO) {
                                listOf(
                                    mapHistoryStore::clear,
                                    deviceReadStore::clear,
                                    deviceProfileStore::clear,
                                ).mapNotNull { clear -> runCatching { clear() }.exceptionOrNull() }
                                    .firstOrNull()
                            }
                            historyCount = withContext(Dispatchers.IO) { mapHistoryStore.count() }
                            snackbar.showSnackbar(
                                if (failure == null) {
                                    "Map history cleared."
                                } else {
                                    failure.message ?: "Some map history could not be cleared."
                                },
                            )
                        }
                    },
                ) {
                    Text("Clear history")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingMapHistoryClear = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    val runSelfTest = {
        val packet = QtProtocolCodec.generateOriginal(QtCommand.READ_STATE)
        selfTest = when (val parsed = QtProtocolCodec.parse(packet)) {
            is PacketParseResult.Success ->
                "${packet.toHex()} → ${parsed.packet.command?.name}"
            is PacketParseResult.Failure -> parsed.reason
        }
    }
    val sendReadState: () -> Unit = {
        scope.launch {
            controller.send(
                QtProtocolCodec.generateOriginal(QtCommand.READ_STATE),
            ).onSuccess {
                snackbar.showSnackbar("READ_STATE sent.")
            }.onFailure { failure ->
                snackbar.showSnackbar(failure.message ?: "Command send failed.")
            }
        }
        Unit
    }

    @Composable
    fun SelectedSection(sectionModifier: Modifier) {
        when (section) {
            SettingsSection.ACCESS_KEYS -> AccessKeysSection(
                customerInput = customerKeyInput,
                dealerInput = dealerKeyInput,
                customerProvisioned = customerKeyProvisioned,
                dealerProvisioned = dealerKeyProvisioned,
                customerSaveAttempted = customerSaveAttempted,
                dealerSaveAttempted = dealerSaveAttempted,
                onCustomerInputChanged = {
                    customerKeyInput = it
                    customerSaveAttempted = false
                },
                onDealerInputChanged = {
                    dealerKeyInput = it
                    dealerSaveAttempted = false
                },
                onSaveCustomer = {
                    customerSaveAttempted = true
                    saveKey(
                        purpose = DeviceKeyPurpose.CUSTOMER,
                        input = customerKeyInput,
                        clearInput = {
                            customerKeyInput = ""
                            customerSaveAttempted = false
                        },
                        markProvisioned = { customerKeyProvisioned = true },
                    )
                },
                onSaveDealer = {
                    dealerSaveAttempted = true
                    saveKey(
                        purpose = DeviceKeyPurpose.DEALER,
                        input = dealerKeyInput,
                        clearInput = {
                            dealerKeyInput = ""
                            dealerSaveAttempted = false
                        },
                        markProvisioned = { dealerKeyProvisioned = true },
                    )
                },
                onClearCustomer = { pendingClear = DeviceKeyPurpose.CUSTOMER },
                onClearDealer = { pendingClear = DeviceKeyPurpose.DEALER },
                onChooseKeyFile = {
                    requestKeyFileImport { result ->
                        result.onSuccess { content ->
                            importKeyFile(content)?.let { error ->
                                scope.launch { snackbar.showSnackbar(error) }
                            }
                        }
                            .onFailure { failure ->
                                scope.launch {
                                    snackbar.showSnackbar(
                                        failure.message ?: "The key file could not be read.",
                                    )
                                }
                            }
                    }
                },
                onPasteKeyFile = { pasteKeyFileOpen = true },
                modifier = sectionModifier,
            )
            SettingsSection.MAP -> MapSettingsSection(
                historyCount = historyCount,
                busy = mapBusy,
                onDeduplicate = {
                    mapBusy = true
                    scope.launch {
                        val removed = try {
                            withContext(Dispatchers.IO) { mapHistoryStore.deduplicate() }
                                .also {
                                    historyCount =
                                        withContext(Dispatchers.IO) { mapHistoryStore.count() }
                                }
                        } catch (failure: IOException) {
                            // Before the message, which waits until it is dismissed.
                            mapBusy = false
                            snackbar.showSnackbar(
                                failure.message ?: "Duplicates could not be removed.",
                            )
                            return@launch
                        } finally {
                            mapBusy = false
                        }
                        snackbar.showSnackbar(
                            when (removed) {
                                0 -> "No duplicate observations found."
                                1 -> "Removed 1 duplicate observation."
                                else -> "Removed $removed duplicate observations."
                            },
                        )
                    }
                },
                onClear = { pendingMapHistoryClear = true },
                onExport = {
                    requestMapHistoryExport { result ->
                        scope.launch {
                            result.onSuccess { count ->
                                snackbar.showSnackbar(
                                    when {
                                        count == 1 -> "Exported 1 map observation."
                                        else -> "Exported $count map observations."
                                    },
                                )
                            }.onFailure { failure ->
                                snackbar.showSnackbar(failure.message ?: "Export failed.")
                            }
                        }
                    }
                },
                onImport = {
                    requestMapHistoryImport { result ->
                        scope.launch {
                            result.onSuccess { summary ->
                                historyCount = withContext(Dispatchers.IO) {
                                    mapHistoryStore.count()
                                }
                                snackbar.showSnackbar(summary.toSnackbarMessage())
                            }.onFailure { failure ->
                                snackbar.showSnackbar(failure.message ?: "Import failed.")
                            }
                        }
                    }
                },
                modifier = sectionModifier,
            )
            SettingsSection.DIAGNOSTICS -> DiagnosticsSection(
                state = state,
                selfTest = selfTest,
                lastNotification = lastNotification,
                onRunSelfTest = runSelfTest,
                onSendReadState = sendReadState,
                modifier = sectionModifier,
            )
            SettingsSection.ACTIVITY -> ActivitySection(
                operationStore = operationStore,
                modifier = sectionModifier,
            )
        }
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        if (maxWidth >= 840.dp) {
            Row(Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .width(280.dp)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SettingsSection.entries.forEach { item ->
                        NavigationDrawerItem(
                            label = { Text(item.label) },
                            selected = item == section,
                            onClick = { onSectionSelected(item) },
                        )
                    }
                }
                VerticalDivider()
                SelectedSection(Modifier.weight(1f))
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                PrimaryScrollableTabRow(
                    selectedTabIndex = SettingsSection.entries.indexOf(section),
                ) {
                    SettingsSection.entries.forEach { item ->
                        Tab(
                            selected = item == section,
                            onClick = { onSectionSelected(item) },
                            text = { Text(item.label) },
                        )
                    }
                }
                SelectedSection(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ActivitySection(
    operationStore: DesktopOperationStore,
    modifier: Modifier = Modifier,
) {
    var loaded by remember(operationStore) {
        mutableStateOf<Pair<List<LocalOperation>, Instant>?>(null)
    }
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    var showClearConfirm by remember { mutableStateOf(false) }
    LaunchedEffect(operationStore, reload) {
        loaded = withContext(Dispatchers.IO) { operationStore.recent(limit = 200) } to Instant.now()
    }
    ActivityHistory(
        operations = loaded?.first.orEmpty(),
        now = loaded?.second,
        modifier = modifier,
        onClear = { showClearConfirm = true },
    )
    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Clear operation history?") },
            text = { Text("This permanently removes every operation recorded on this device. It can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    showClearConfirm = false
                    scope.launch {
                        withContext(Dispatchers.IO + NonCancellable) {
                            // A failure is reported by the store.
                            runCatching { operationStore.clear() }
                        }
                        reload++
                    }
                }) { Text("Clear") }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
internal fun ActivityHistory(
    operations: List<LocalOperation>,
    now: Instant?,
    modifier: Modifier = Modifier,
    onClear: () -> Unit = {},
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(start = 16.dp, top = 20.dp, end = 16.dp, bottom = 32.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SectionHeader(
                    title = "Operation history",
                    supportingText = "Commands sent from this device, newest first. " +
                        "Stored only on this device.",
                    modifier = Modifier.weight(1f),
                )
                if (now != null) {
                    if (operations.isNotEmpty()) {
                        CopyButton(
                            text = OperationHistoryFormatter.plainTextReport(operations, now),
                            modifier = Modifier.testTag("operation-history-copy"),
                            contentDescription = "Copy operation history",
                        )
                    }
                    // Even with nothing listed: an earlier clear may have left a file behind.
                    TextButton(
                        onClick = onClear,
                        modifier = Modifier.testTag("operation-history-clear"),
                    ) {
                        Text(
                            "Clear",
                            modifier = Modifier.clearAndSetSemantics {
                                contentDescription = "Clear operation history"
                            },
                        )
                    }
                }
            }
        }
        item {
            Text(
                text = if (now == null) {
                    "Loading operation history."
                } else {
                    OperationHistoryFormatter.summaryLabel(operations.size)
                },
                modifier = Modifier
                    .testTag(if (now == null) "operation-history-loading" else "operation-history-status")
                    .semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (now != null) {
            items(operations, key = { it.id }) { operation ->
                OperationHistoryRow(operation, now)
            }
        }
    }
}

@Composable
private fun OperationHistoryRow(operation: LocalOperation, now: Instant) {
    val failed = OperationHistoryFormatter.isFailure(operation.state)
    OutlinedCard(
        Modifier
            .fillMaxWidth()
            .testTag("operation-history-row")
            .semantics(mergeDescendants = true) {},
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                OperationHistoryFormatter.title(operation),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                OperationHistoryFormatter.markedStateLabel(operation.state),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (failed) FontWeight.Bold else FontWeight.Normal,
                fontStyle = if (OperationHistoryFormatter.isPending(operation.state)) {
                    FontStyle.Italic
                } else {
                    FontStyle.Normal
                },
            )
            Text(
                OperationHistoryFormatter.relativeTime(operation.createdUtc, now),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                OperationHistoryFormatter.detail(operation),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun MapSettingsSection(
    historyCount: Int?,
    busy: Boolean,
    onDeduplicate: () -> Unit,
    onClear: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(
            start = 16.dp,
            top = 20.dp,
            end = 16.dp,
            bottom = 32.dp,
        ),
    ) {
        item {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Map history",
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = historyCount.mapHistorySummary(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onDeduplicate,
                            enabled = !busy && (historyCount ?: 0) > 0,
                        ) {
                            Text("Remove duplicates")
                        }
                        OutlinedButton(
                            onClick = onClear,
                            // Even with nothing counted: this also clears unit reads and
                            // profiles, and what an earlier clear may have left behind.
                            enabled = !busy && historyCount != null,
                        ) {
                            Text("Clear map history")
                        }
                    }
                    if (busy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }
        }
        item {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Import / export",
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "Export uses a WiGLE-compatible CSV format. Import reads CSV or " +
                            "KML. Importing a WiGLE file only keeps devices that match KARR's " +
                            "discovery logic.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onExport,
                            enabled = !busy && (historyCount ?: 0) > 0,
                        ) {
                            Text("Export")
                        }
                        OutlinedButton(onClick = onImport, enabled = !busy) {
                            Text("Import")
                        }
                    }
                }
            }
        }
    }
}

private fun Int?.mapHistorySummary(): String = when (this) {
    null -> "Checking stored map history."
    0 -> "No map history stored."
    1 -> "1 stored map observation."
    else -> "$this stored map observations."
}

private fun MapHistoryImportSummary.toSnackbarMessage(): String {
    val skippedNote = when (skipped) {
        0 -> ""
        1 -> " 1 entry skipped."
        else -> " $skipped entries skipped."
    }
    if (total == 0) return "No KARR-matching devices found in that file.$skippedNote"
    val parts = buildList {
        if (inserted > 0) add(if (inserted == 1) "1 new" else "$inserted new")
        if (updated > 0) add(if (updated == 1) "1 updated" else "$updated updated")
    }
    return "Imported: ${parts.joinToString(", ")}.$skippedNote"
}

/**
 * A dialog for pasting a key-delivery JSON document directly (the desktop counterpart of dropping
 * the file in). The pasted text is held only for the dialog's lifetime — it is cleared when the
 * dialog closes and never hoisted into the screen's own state.
 */
@Composable
private fun PasteKeyFileDialog(
    onDismiss: () -> Unit,
    onImport: (String) -> String?,
) {
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Paste key file") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Paste the JSON delivered with your keys, for example " +
                        "{\"Customer_Key\": \"…\", \"Dealer_Key\": \"…\"}.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    label = { Text("Key file JSON") },
                    isError = error != null,
                    supportingText = error?.let { message ->
                        {
                            Text(
                                message,
                                modifier = Modifier.semantics {
                                    liveRegion = LiveRegionMode.Polite
                                },
                            )
                        }
                    },
                    // Keeps the IME from rewriting the JSON or learning the secrets.
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false,
                    ),
                    minLines = 3,
                    maxLines = 6,
                    // A multiline field would otherwise swallow Tab and trap keyboard focus.
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .onPreviewKeyEvent { event ->
                            if (event.key == Key.Tab) {
                                if (event.type == KeyEventType.KeyDown) {
                                    focusManager.moveFocus(
                                        if (event.isShiftPressed) FocusDirection.Previous else FocusDirection.Next,
                                    )
                                }
                                true
                            } else {
                                false
                            }
                        },
                )
                LaunchedEffect(Unit) { focusRequester.requestFocus() }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { error = onImport(text) },
                enabled = text.isNotBlank(),
            ) {
                Text("Import")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun AccessKeysSection(
    customerInput: String,
    dealerInput: String,
    customerProvisioned: Boolean,
    dealerProvisioned: Boolean,
    customerSaveAttempted: Boolean,
    dealerSaveAttempted: Boolean,
    onCustomerInputChanged: (String) -> Unit,
    onDealerInputChanged: (String) -> Unit,
    onSaveCustomer: () -> Unit,
    onSaveDealer: () -> Unit,
    onClearCustomer: () -> Unit,
    onClearDealer: () -> Unit,
    onChooseKeyFile: () -> Unit,
    onPasteKeyFile: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val customerValid = customerInput.isBlank() ||
        ResearchKeyEncoding.parseLegacyHex(customerInput).isSuccess
    val dealerValid = dealerInput.isBlank() ||
        ResearchKeyEncoding.parseLegacyHex(dealerInput).isSuccess

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(
            start = 16.dp,
            top = 20.dp,
            end = 16.dp,
            bottom = 32.dp,
        ),
    ) {
        item {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "Import from JSON",
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        "Load a key file containing Customer_Key and/or Dealer_Key as 16-byte " +
                            "hex strings. Keys are encrypted locally and the file is not retained.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = onChooseKeyFile) { Text("Choose key file") }
                        OutlinedButton(onClick = onPasteKeyFile) { Text("Paste key file") }
                    }
                }
            }
        }
        item {
            KeyProvisioningCard(
                title = "Customer",
                supportingText = "Unlocks Customer device operations.",
                fieldLabel = "Customer key (16-byte hex)",
                input = customerInput,
                provisioned = customerProvisioned,
                isError = customerSaveAttempted && !customerValid,
                onInputChanged = onCustomerInputChanged,
                onSave = onSaveCustomer,
                onClear = onClearCustomer,
            )
        }
        item {
            KeyProvisioningCard(
                title = "Dealer / Installer",
                supportingText = "Unlocks Dealer and Installer device operations.",
                fieldLabel = "Dealer key (16-byte hex)",
                input = dealerInput,
                provisioned = dealerProvisioned,
                isError = dealerSaveAttempted && !dealerValid,
                onInputChanged = onDealerInputChanged,
                onSave = onSaveDealer,
                onClear = onClearDealer,
            )
        }
        item {
            Text(
                "Catalog access does not authorize live commands. Safety-sensitive " +
                    "operations still require this unit to return AUTH_SUCCESS.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun KeyProvisioningCard(
    title: String,
    supportingText: String,
    fieldLabel: String,
    input: String,
    provisioned: Boolean,
    isError: Boolean,
    onInputChanged: (String) -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit,
) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                title,
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                supportingText,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            StatusPill(
                if (provisioned) {
                    FeatureAvailability.Available
                } else {
                    FeatureAvailability.Locked("Not provisioned")
                },
            )
            if (!provisioned) {
                OutlinedTextField(
                    value = input,
                    onValueChange = onInputChanged,
                    label = { Text(fieldLabel) },
                    supportingText = {
                        Text(
                            if (isError) {
                                "Enter exactly 16 bytes as hexadecimal."
                            } else {
                                "Spaces and separators are accepted."
                            },
                        )
                    },
                    isError = isError,
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!provisioned) {
                    Button(
                        onClick = onSave,
                        enabled = input.isNotBlank(),
                    ) {
                        Text("Save key")
                    }
                }
                OutlinedButton(
                    onClick = onClear,
                    enabled = provisioned,
                ) {
                    Text("Clear stored key")
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsSection(
    state: BleSessionState,
    selfTest: String?,
    lastNotification: String?,
    onRunSelfTest: () -> Unit,
    onSendReadState: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(
            start = 16.dp,
            top = 20.dp,
            end = 16.dp,
            bottom = 32.dp,
        ),
    ) {
        item {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "Protocol checks",
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        "The self-test builds and parses READ_STATE locally without " +
                            "contacting a device.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(onClick = onRunSelfTest) {
                            Text("Run self-test")
                        }
                        Button(
                            onClick = onSendReadState,
                            enabled = state is BleSessionState.Ready,
                        ) {
                            Text("Send READ_STATE")
                        }
                    }
                    if (state is BleSessionState.AuthenticationRequired ||
                        state is BleSessionState.Authenticating
                    ) {
                        Text(
                            "The unit requested authentication. KARR Key reads its " +
                                "mode, uses matching local key material, and waits for " +
                                "AUTH_SUCCESS.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (state !is BleSessionState.Ready &&
                        state !is BleSessionState.AuthenticationRequired &&
                        state !is BleSessionState.Authenticating
                    ) {
                        Text(
                            "Connect to a unit on the Device screen to send READ_STATE.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    selfTest?.let {
                        Column(
                            modifier = Modifier.semantics(mergeDescendants = true) {
                                liveRegion = LiveRegionMode.Polite
                            },
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                "Self-test result",
                                style = MaterialTheme.typography.labelLarge,
                            )
                            CodeSurface(it)
                        }
                    }
                }
            }
        }
        item {
            val ready = state as? BleSessionState.Ready
            TechnicalDetails(title = "Bluetooth link") {
                Text("Negotiated PHY", style = MaterialTheme.typography.labelLarge)
                CodeSurface(
                    ready?.linkDiagnostics?.let { diagnostics ->
                        "TX ${diagnostics.transmitPhy.displayName}  •  " +
                            "RX ${diagnostics.receivePhy.displayName}"
                    } ?: "Not reported",
                )
                Text(
                    "This reports the observed Bluetooth link. KARR Key does not request " +
                        "LE Coded PHY or increase radio transmit power.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        item {
            TechnicalDetails(title = "Bluetooth UUIDs") {
                Text("UART service", style = MaterialTheme.typography.labelLarge)
                CodeSurface(KarrGatt.UART_SERVICE.toString())
                Text("UART characteristic", style = MaterialTheme.typography.labelLarge)
                CodeSurface(KarrGatt.UART_CHARACTERISTIC.toString())
                Text(
                    "Client configuration descriptor",
                    style = MaterialTheme.typography.labelLarge,
                )
                CodeSurface(KarrGatt.CLIENT_CONFIGURATION.toString())
            }
        }
        item {
            SectionHeader(
                title = "Last notification",
                supportingText = "Selectable decoded packet output from the connected unit.",
            )
            CodeSurface(lastNotification ?: "No notifications received.")
        }
    }
}

private fun DeviceKeyPurpose.displayName(): String = when (this) {
    DeviceKeyPurpose.CUSTOMER -> "Customer"
    DeviceKeyPurpose.DEALER -> "Dealer / Installer"
    DeviceKeyPurpose.PER_UNIT_ENCRYPTION -> "per-unit encryption"
}

private fun ByteArray.toHex(): String =
    joinToString(separator = " ") { byte -> "%02X".format(byte.toInt() and 0xff) }
