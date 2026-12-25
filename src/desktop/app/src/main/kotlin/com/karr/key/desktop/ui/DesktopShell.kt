package com.karr.key.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.karr.key.ble.BleCommandExchange
import com.karr.key.ble.BleCommandExchangeResult
import com.karr.key.ble.BleController
import com.karr.key.ble.BleSessionState
import com.karr.key.ble.TimedVehicleEvent
import com.karr.key.ble.nextFavorite
import com.karr.key.ble.shouldConnectFavorite
import com.karr.key.ble.vehicleEventAgeLabel
import com.karr.key.ble.vehicleEvents
import com.karr.key.ble.ListeningSession
import com.karr.key.ble.listeningSessionAfter
import com.karr.key.protocol.QtCommand
import com.karr.key.core.KarrTrace
import com.karr.key.core.ResearchAccess
import com.karr.key.core.Session
import com.karr.key.data.KeyRepository
import com.karr.key.data.MapHistoryImportSummary
import com.karr.key.desktop.data.DesktopAutoConnectPreferences
import com.karr.key.desktop.data.DesktopDeviceProfileStore
import com.karr.key.desktop.data.DesktopDeviceReadStore
import com.karr.key.desktop.data.DesktopFavoriteDevicePreferences
import com.karr.key.desktop.data.DesktopMapHistoryStore
import com.karr.key.desktop.data.DesktopOperationStore
import com.karr.key.desktop.map.DesktopMapScreen
import com.karr.key.desktop.map.GeoPoint
import com.karr.key.desktop.resources.Res
import com.karr.key.desktop.resources.ic_arrow_back
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import com.karr.key.desktop.DESKTOP_VERSION
import com.karr.key.desktop.resources.watch_dogs_mark
import com.karr.key.desktop.resources.pirates_plunder_mark
import com.karr.key.desktop.terminal.TerminalPanel
import com.karr.key.desktop.terminal.TraceLog
import com.karr.key.protocol.DeviceKeyProvisioning
import com.karr.key.protocol.DeviceKeyPurpose
import com.karr.key.protocol.KarrDeviceMode
import com.karr.key.protocol.KarrUnitModel
import com.karr.key.protocol.KarrVulnerabilityStatus
import com.karr.key.protocol.LIVE_STATUS_POLL_INTERVAL_MILLIS
import com.karr.key.protocol.LIVE_STATUS_POLL_READ_TIMEOUT_MILLIS
import com.karr.key.protocol.LiveUnitStatus
import com.karr.key.protocol.QtResponseDecoder
import com.karr.key.protocol.RecoveredDeviceOperation
import com.karr.key.protocol.RecoveredWorkflowCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.painterResource

/**
 * The desktop shell. Mirrors the Android KarrKeyApp wiring (session derivation,
 * per-connection vulnerability tracking, operation execution, screen routing)
 * but with a mouse-first navigation rail and a collapsible Terminal dock instead
 * of the mobile navigation bar and swipe gestures. Real BLE permissions are an
 * OS concern the native controller handles, so the desktop permission shim just
 * grants.
 */
@Composable
fun KarrDesktopApp(
    repository: KeyRepository,
    controller: BleController,
    deviceKeys: DeviceKeyProvisioning,
    operationStore: DesktopOperationStore,
    mapHistoryStore: DesktopMapHistoryStore,
    deviceReadStore: DesktopDeviceReadStore,
    deviceProfileStore: DesktopDeviceProfileStore,
    autoConnectPreferences: DesktopAutoConnectPreferences,
    favoriteDevicePreferences: DesktopFavoriteDevicePreferences,
    traceLog: TraceLog,
    requestMapHistoryExport: (((Result<Int>) -> Unit) -> Unit),
    requestMapHistoryImport: (((Result<MapHistoryImportSummary>) -> Unit) -> Unit),
    requestKeyFileImport: (((Result<String>) -> Unit) -> Unit),
) {
    var provisioningRevision by remember { mutableIntStateOf(0) }
    val session = remember(repository, deviceKeys, provisioningRevision) {
        ResearchAccess.restrictSession(
            base = repository.localSession(),
            customerKeyProvisioned = deviceKeys.isProvisioned(DeviceKeyPurpose.CUSTOMER),
            dealerKeyProvisioned = deviceKeys.isProvisioned(DeviceKeyPurpose.DEALER),
        )
    }
    val bleState by controller.state.collectAsState()
    val deviceAuthenticated = bleState is BleSessionState.Ready
    val readyState = bleState as? BleSessionState.Ready
    val unitModel = readyState?.unitModel
    val unitMode = readyState?.unitMode

    val snackbar = remember { SnackbarHostState() }
    val navigation = remember { KarrNavigationState() }
    val scope = rememberCoroutineScope()
    var terminalVisible by remember { mutableStateOf(false) }
    // Hoisted so the map's estimated location survives leaving and returning to the Map tab.
    var mapLocation by remember { mutableStateOf<GeoPoint?>(null) }

    var autoConnectReadEnabled by remember { mutableStateOf(autoConnectPreferences.enabled) }
    var autoConnectSendOperationId by remember { mutableStateOf(autoConnectPreferences.operationId) }
    var favoriteAddress by remember { mutableStateOf(favoriteDevicePreferences.favoriteAddress) }
    // Opt-in personal-convenience feature: connect to the starred favorite the moment it appears
    // in a scan, then stay connected -- no command is ever sent automatically. Mutually exclusive
    // with the research sweep (autoConnectReadEnabled); enforced in both toggles' change handlers.
    var favoriteAutoConnectEnabled by remember {
        mutableStateOf(favoriteDevicePreferences.favoriteAutoConnectEnabled)
    }
    var operationsQuery by remember { mutableStateOf("") }
    var operationsFilters by remember { mutableStateOf(OperationFilters()) }
    val operationsListState = rememberLazyListState()

    val vulnerabilityBadges = remember { mutableStateMapOf<String, KarrVulnerabilityStatus>() }
    // Dedup guards for the status-recorder effect below, matching Android's KarrKeyApp.kt: without
    // them, a Ready re-emission (per READ_MODE heartbeat, far more frequent once the hands-free
    // sweep is active) would unconditionally rewrite the profile store on every emission.
    val lastVulnerability = remember { mutableMapOf<String, KarrVulnerabilityStatus>() }
    val lastModelWrite = remember { mutableMapOf<String, Int?>() }
    LaunchedEffect(deviceProfileStore) {
        withContext(Dispatchers.IO) { deviceProfileStore.all() }.forEach { (address, profile) ->
            if (profile.vulnerability != KarrVulnerabilityStatus.UNKNOWN) {
                vulnerabilityBadges[address.uppercase()] = profile.vulnerability
            }
        }
    }

    // Newest-first log of decoded unsolicited unit pushes (VEHICLE_EVENT, REMOTE_LEARNT, REMOTE_TEST_RECEIVED).
    // Independent collector on the same notifications SharedFlow, matching the Android wiring.
    val vehicleEventLog = remember { mutableStateListOf<TimedVehicleEvent>() }
    LaunchedEffect(controller) {
        vehicleEvents(controller.notifications).collect { record ->
            vehicleEventLog.add(0, TimedVehicleEvent(record, System.currentTimeMillis()))
            while (vehicleEventLog.size > 20) {
                vehicleEventLog.removeAt(vehicleEventLog.size - 1)
            }
        }
    }

    // Last-known unit status shown on the dashboard card. Battery is only ever known from an
    // explicit battery read and accumulates via [LiveUnitStatus.mergedWith]; armed state and unit
    // version mirror [BleSessionState.Ready], which the controller refreshes from every READ_MODE —
    // the connect handshake, passive heartbeats, reconciliation reads, and the live-status poll
    // below, which actively re-reads READ_MODE each tick. Reset whenever the session leaves Ready
    // or the connected address changes, matching Android.
    var liveUnitStatus by remember { mutableStateOf(LiveUnitStatus()) }
    // Set while a remote test / remote learning start is being watched on the operations screen.
    val listeningSession = remember { mutableStateOf<ListeningSession?>(null) }
    LaunchedEffect(readyState?.address) {
        listeningSession.value = null
        // New connection / disconnect / unit change: drop the previous unit's status, then seed
        // armed + version from the handshake snapshot (battery is not part of a READ_MODE response).
        liveUnitStatus = readyState
            ?.let { LiveUnitStatus(armed = it.armed, unitVersion = it.unitVersion) }
            ?: LiveUnitStatus()
    }
    LaunchedEffect(readyState?.armed, readyState?.unitVersion) {
        // Track later READ_MODE refreshes on the same connection (heartbeat / reconciliation reads
        // fold fresh values into Ready). A null — a short mode response — keeps the last known
        // value rather than blanking the card.
        readyState?.let { ready ->
            liveUnitStatus = liveUnitStatus.copy(
                armed = ready.armed ?: liveUnitStatus.armed,
                unitVersion = ready.unitVersion ?: liveUnitStatus.unitVersion,
            )
        }
    }

    // Live-status poll: while a unit is connected (and the DesktopAutoConnectSweep is off, since it
    // reads on its own Ready), re-read on a fixed interval: READ_MODE (the only trusted armed /
    // mode source) and then READ_STATE (state fields only; it never sets armed), so both stay
    // current on the card instead of freezing at the connect-time snapshot -- mirrors Android's
    // poll in KarrKeyApp.kt. The connect handshake (READ_MODE) only carries armed/mode/
    // unitVersion, so without this the state fields would stay blank until a manual read; the
    // first poll fires immediately (subsuming the old once-per-connection seed) and later
    // reads keep it live. Keyed on the connected address so it restarts on a unit change and stops
    // on disconnect; the reset effect above keys on the same address and runs first, so each read
    // merges onto a freshly cleared card. Read-only (never drives mode, disconnects, or retries) and
    // silently skips a tick whenever execution is blocked. Every read is serialized with the user's
    // own commands by the controller's command lock, so a poll never crosses a user command's reply.
    // Only the first successful read per connection is written to the read store (as the seed was);
    // later polls refresh only the in-memory card, so the cadence does not churn encrypted storage.
    // DesktopAutoConnectSweep and BleCommandExchange itself are untouched; this keeps its own small
    // exchange instance.
    val liveStatusReadOperation = remember { RecoveredWorkflowCatalog.operationById("read-state") }
    val liveStatusReadExchange = remember(controller) { BleCommandExchange(controller) }
    LaunchedEffect(readyState?.address, autoConnectReadEnabled) {
        if (autoConnectReadEnabled) return@LaunchedEffect
        readyState ?: return@LaunchedEffect
        val operation = liveStatusReadOperation ?: return@LaunchedEffect
        var recordedThisConnection = false
        while (true) {
            // A transient non-Ready blip just skips this tick (continue, never break): a real
            // disconnect changes readyState?.address and relaunches the effect, so the loop never
            // self-terminates and cannot silently stop on a coalesced state emission.
            val current = controller.state.value as? BleSessionState.Ready
            if (current != null) {
                val access = operation.executionAccess(
                    session = session,
                    deviceAuthenticated = true,
                    unitModel = current.unitModel,
                    unitMode = current.unitMode,
                )
                if (access.blockingReason == null) {
                    // The reply folds into Ready.armed / mode via the controller; not recorded.
                    liveStatusReadExchange.refreshUnitMode(LIVE_STATUS_POLL_READ_TIMEOUT_MILLIS)
                    val action = access.action
                    val result = liveStatusReadExchange.sendAndAwait(
                        packet = action.packet(),
                        expectedCommand = action.command,
                        timeoutMillis = LIVE_STATUS_POLL_READ_TIMEOUT_MILLIS,
                    )
                    if (result is BleCommandExchangeResult.Acknowledged) {
                        val decoded = QtResponseDecoder.decode(result.response, current.unitModel)
                        // State-only merge: READ_STATE never sets armed / version. Those come
                        // only from READ_MODE (polled above, or passive) via the session state.
                        liveUnitStatus = liveUnitStatus.mergedWithStateFields(decoded)
                        if (!recordedThisConnection) {
                            deviceReadStore.recordReadIfApplicable(
                                controller = controller,
                                command = action.command,
                                mutating = action.mutating,
                                decoded = decoded,
                                fallbackUnitModel = current.unitModel,
                            )
                            recordedThisConnection = true
                        }
                    }
                }
            }
            delay(LIVE_STATUS_POLL_INTERVAL_MILLIS)
        }
    }

    // Record what each connection reveals — vulnerability (challenge width) and, once Ready, the
    // model — for the Device badges and the map profile, matching the Android behaviour.
    LaunchedEffect(controller) {
        controller.state.collect { current ->
            when (current) {
                is BleSessionState.AuthenticationRequired -> {
                    val vulnerability =
                        KarrVulnerabilityStatus.fromChallengeBytes(current.challengeBytes)
                    val key = current.address.uppercase()
                    if (vulnerability != KarrVulnerabilityStatus.UNKNOWN &&
                        vulnerabilityBadges[key] != vulnerability
                    ) {
                        vulnerabilityBadges[key] = vulnerability
                    }
                    if (lastVulnerability[key] != vulnerability) {
                        lastVulnerability[key] = vulnerability
                        withContext(Dispatchers.IO) {
                            deviceProfileStore.record(current.address, null, vulnerability)
                        }
                    }
                }
                is BleSessionState.Ready -> {
                    val key = current.address.uppercase()
                    vulnerabilityBadges[key] = KarrVulnerabilityStatus.VULNERABLE
                    val modelCode = current.unitModel?.code
                    if (lastModelWrite[key] != modelCode) {
                        lastModelWrite[key] = modelCode
                        withContext(Dispatchers.IO) {
                            deviceProfileStore.record(
                                current.address,
                                modelCode,
                                KarrVulnerabilityStatus.VULNERABLE,
                            )
                        }
                    }
                }
                is BleSessionState.PatchedUnitDetected -> {
                    // The unit refused the legacy handshake (no REQUEST_AUTH before it dropped the
                    // link): patched against this technique. Record it so the map and the Device-list
                    // badge label it, and it survives out of range as a stored profile.
                    val key = current.address.uppercase()
                    if (vulnerabilityBadges[key] != KarrVulnerabilityStatus.PATCHED) {
                        vulnerabilityBadges[key] = KarrVulnerabilityStatus.PATCHED
                    }
                    if (lastVulnerability[key] != KarrVulnerabilityStatus.PATCHED) {
                        lastVulnerability[key] = KarrVulnerabilityStatus.PATCHED
                        withContext(Dispatchers.IO) {
                            deviceProfileStore.record(
                                current.address,
                                null,
                                KarrVulnerabilityStatus.PATCHED,
                            )
                        }
                    }
                }
                else -> Unit
            }
        }
    }

    // Lives here rather than on the Device screen so it keeps sweeping regardless of which tab is
    // currently visible, instead of being cancelled the moment the user navigates away — matching
    // Android. The decision/drive logic itself lives in DesktopAutoConnectSweep so it is unit
    // testable; these two effects just collect the relevant flows and delegate to it.
    val autoConnectSweep = remember(controller, session, deviceReadStore, mapHistoryStore, snackbar, scope) {
        DesktopAutoConnectSweep(
            controller = controller,
            session = session,
            deviceReadStore = deviceReadStore,
            mapHistoryStore = mapHistoryStore,
            vulnerabilityBadges = vulnerabilityBadges,
            snackbar = snackbar,
            scope = scope,
            onDecodedResponse = { decoded -> liveUnitStatus = liveUnitStatus.mergedWith(decoded) },
        )
    }

    LaunchedEffect(autoConnectReadEnabled, controller) {
        if (!autoConnectReadEnabled) return@LaunchedEffect
        controller.scanObservations.collect { observation ->
            autoConnectSweep.onScanObservation(observation)
        }
    }

    LaunchedEffect(autoConnectReadEnabled, autoConnectSendOperationId, controller) {
        if (!autoConnectReadEnabled) return@LaunchedEffect
        // Resolve against the auto-connect list so only valid, non-experimental operations are ever
        // auto-sent; fall back to READ_STATE if the stored id is missing or no longer offered.
        val operation = RecoveredWorkflowCatalog.autoConnectOperations
            .firstOrNull { it.id == autoConnectSendOperationId }
            ?: RecoveredWorkflowCatalog.operationById("read-state")
        if (operation == null) {
            KarrTrace.warn(KarrTrace.SWEEP, "auto-connect operation unavailable; sweep cannot send")
            return@LaunchedEffect
        }
        // This effect restarts whenever the auto-connect operation/toggle changes, independently of
        // autoConnectSweep's own lifetime (that `remember` isn't keyed on them) — reset the
        // connection-tracking fields so a restart mid-onReady doesn't strand the sweep connected
        // with a stale handledCurrentReady/pendingAddress. The cooldown/GPS maps are untouched.
        autoConnectSweep.resetConnectionTracking()
        controller.state.collect { current ->
            autoConnectSweep.onSessionState(current, operation)
        }
    }

    // Opt-in "auto-connect to my vehicle": separate from the sweep above -- connects to the
    // starred favorite the moment it appears in a scan, then stays connected. Never sends a
    // command. Kept as its own LaunchedEffect (not folded into DesktopAutoConnectSweep) because
    // the two are mutually exclusive and the sweep's own decision/drive logic must not change.
    LaunchedEffect(favoriteAutoConnectEnabled, favoriteAddress, controller) {
        if (!favoriteAutoConnectEnabled) return@LaunchedEffect
        val favorite = favoriteAddress ?: return@LaunchedEffect
        controller.scanObservations.collect { observation ->
            val isScanning = controller.state.value is BleSessionState.Scanning
            if (!shouldConnectFavorite(observation, favorite, enabled = true, isScanning = isScanning)) {
                return@collect
            }
            KarrTrace.log(KarrTrace.SWEEP) {
                "favorite auto-connect: connecting to " +
                    "${observation.device.name ?: observation.device.address}"
            }
            controller.connect(observation.device.address).onFailure { failure ->
                KarrTrace.warn(
                    KarrTrace.SWEEP,
                    "favorite auto-connect ${observation.device.address} rejected: ${failure.message}",
                )
                scope.launch {
                    snackbar.showSnackbar(failure.message ?: "Auto-connect to your vehicle failed.")
                }
            }
        }
    }

    val requestPermissions: (((Boolean) -> Unit) -> Unit) = { onResult -> onResult(true) }

    Surface(modifier = Modifier.fillMaxSize()) {
        Row(modifier = Modifier.fillMaxSize()) {
            NavigationRail {
                TopLevelDestination.entries.forEach { destination ->
                    NavigationRailItem(
                        selected = navigation.selectedTopLevel == destination,
                        onClick = { navigation.selectTopLevel(destination) },
                        icon = {
                            Icon(
                                painter = painterResource(destination.icon),
                                contentDescription = null,
                            )
                        },
                        label = { Text(destination.label) },
                    )
                }
            }

            Column(modifier = Modifier.fillMaxSize()) {
                DesktopTopBar(
                    navigation = navigation,
                    operationTitle = (navigation.currentRoute as? AppRoute.OperationDetail)
                        ?.let { RecoveredWorkflowCatalog.operationById(it.operationId)?.label },
                    terminalVisible = terminalVisible,
                    onToggleTerminal = { terminalVisible = !terminalVisible },
                )
                HorizontalDivider()

                Scaffold(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    snackbarHost = { SnackbarHost(snackbar) },
                ) { innerPadding ->
                    Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                        when (val route = navigation.currentRoute) {
                            AppRoute.Home -> DesktopDashboard(
                                session = session,
                                bleState = bleState,
                                deviceAuthenticated = deviceAuthenticated,
                                unitMode = unitMode,
                                liveUnitStatus = liveUnitStatus,
                                vehicleEventLog = vehicleEventLog,
                                onClearVehicleEvents = { vehicleEventLog.clear() },
                                onOpenDevice = {
                                    navigation.openDevice()
                                    if (bleState.shouldStartHomeScan()) {
                                        controller.startScan().onFailure { failure ->
                                            scope.launch {
                                                snackbar.showSnackbar(
                                                    failure.message ?: "BLE scan could not be started.",
                                                )
                                            }
                                        }
                                    }
                                },
                                onOpenAccessKeys = { navigation.openSettings(SettingsSection.ACCESS_KEYS) },
                            )
                            AppRoute.Device -> DeviceCenterScreen(
                                controller = controller,
                                accessConfigured = session.roles.isNotEmpty(),
                                vulnerabilityByAddress = vulnerabilityBadges,
                                autoConnectReadEnabled = autoConnectReadEnabled,
                                onAutoConnectReadEnabledChanged = {
                                    autoConnectReadEnabled = it
                                    autoConnectPreferences.enabled = it
                                    if (it) {
                                        favoriteAutoConnectEnabled = false
                                        favoriteDevicePreferences.favoriteAutoConnectEnabled = false
                                    }
                                },
                                autoConnectSendOperationId = autoConnectSendOperationId,
                                onAutoConnectSendOperationSelected = {
                                    autoConnectSendOperationId = it
                                    autoConnectPreferences.operationId = it
                                },
                                favoriteAddress = favoriteAddress,
                                onToggleFavorite = { device ->
                                    val selection = nextFavorite(favoriteAddress, device)
                                    favoriteAddress = selection.address
                                    favoriteDevicePreferences.favoriteAddress = selection.address
                                    favoriteDevicePreferences.favoriteName = selection.name
                                    // Clearing the favorite also disarms its auto-connect, so
                                    // re-starring later never silently re-arms a hidden toggle.
                                    if (selection.address == null) {
                                        favoriteAutoConnectEnabled = false
                                        favoriteDevicePreferences.favoriteAutoConnectEnabled = false
                                    }
                                },
                                favoriteAutoConnectEnabled = favoriteAutoConnectEnabled,
                                onFavoriteAutoConnectEnabledChanged = {
                                    favoriteAutoConnectEnabled = it
                                    favoriteDevicePreferences.favoriteAutoConnectEnabled = it
                                    if (it) {
                                        autoConnectReadEnabled = false
                                        autoConnectPreferences.enabled = false
                                    }
                                },
                                requestPermissions = requestPermissions,
                                snackbar = snackbar,
                                operationStore = operationStore,
                                modifier = Modifier.fillMaxSize(),
                            )
                            AppRoute.Operations -> OperationsRouteContent(
                                selectedOperation = null,
                                session = session,
                                deviceAuthenticated = deviceAuthenticated,
                                bleState = bleState,
                                unitModel = unitModel,
                                unitMode = unitMode,
                                controller = controller,
                                operationStore = operationStore,
                                deviceReadStore = deviceReadStore,
                                snackbar = snackbar,
                                navigation = navigation,
                                query = operationsQuery,
                                filters = operationsFilters,
                                onQueryChanged = { operationsQuery = it },
                                onFiltersChanged = { operationsFilters = it },
                                listState = operationsListState,
                                vehicleEventLog = vehicleEventLog,
                                listeningState = listeningSession,
                                onDecodedResponse = { decoded ->
                                    liveUnitStatus = liveUnitStatus.mergedWith(decoded)
                                },
                            )
                            is AppRoute.OperationDetail -> {
                                val operation = RecoveredWorkflowCatalog.operationById(route.operationId)
                                if (operation == null) {
                                    MissingOperationState(onBack = { navigation.navigateUp() })
                                } else {
                                    OperationsRouteContent(
                                        selectedOperation = operation,
                                        session = session,
                                        deviceAuthenticated = deviceAuthenticated,
                                        bleState = bleState,
                                        unitModel = unitModel,
                                        unitMode = unitMode,
                                        controller = controller,
                                        operationStore = operationStore,
                                        deviceReadStore = deviceReadStore,
                                        snackbar = snackbar,
                                        navigation = navigation,
                                        query = operationsQuery,
                                        filters = operationsFilters,
                                        onQueryChanged = { operationsQuery = it },
                                        onFiltersChanged = { operationsFilters = it },
                                        listState = operationsListState,
                                        vehicleEventLog = vehicleEventLog,
                                        listeningState = listeningSession,
                                        onDecodedResponse = { decoded ->
                                            liveUnitStatus = liveUnitStatus.mergedWith(decoded)
                                        },
                                    )
                                }
                            }
                            AppRoute.CommandConsole -> CommandConsoleScreen(
                                controller = controller,
                                deviceAuthenticated = deviceAuthenticated,
                                session = session,
                                unitModel = unitModel,
                                unitMode = unitMode,
                                modifier = Modifier.fillMaxSize(),
                            )
                            is AppRoute.Settings -> SettingsScreen(
                                controller = controller,
                                deviceKeys = deviceKeys,
                                mapHistoryStore = mapHistoryStore,
                                deviceReadStore = deviceReadStore,
                                deviceProfileStore = deviceProfileStore,
                                operationStore = operationStore,
                                section = route.section,
                                onSectionSelected = navigation::updateSettingsSection,
                                onProvisioningChanged = { provisioningRevision++ },
                                requestMapHistoryExport = requestMapHistoryExport,
                                requestMapHistoryImport = requestMapHistoryImport,
                                requestKeyFileImport = requestKeyFileImport,
                                snackbar = snackbar,
                                modifier = Modifier.fillMaxSize(),
                            )
                            AppRoute.Map -> DesktopMapScreen(
                                controller = controller,
                                mapHistoryStore = mapHistoryStore,
                                deviceReadStore = deviceReadStore,
                                deviceProfileStore = deviceProfileStore,
                                snackbar = snackbar,
                                myLocation = mapLocation,
                                onMyLocationChange = { mapLocation = it },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }

                if (terminalVisible) {
                    HorizontalDivider()
                    TerminalPanel(
                        log = traceLog,
                        modifier = Modifier.fillMaxWidth().height(280.dp),
                        onClose = { terminalVisible = false },
                    )
                }
            }
        }
    }
}

@Composable
private fun DesktopTopBar(
    navigation: KarrNavigationState,
    operationTitle: String?,
    terminalVisible: Boolean,
    onToggleTerminal: () -> Unit,
) {
    val route = navigation.currentRoute
    val title = shellTopBarTitle(route, operationTitle)
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (route is AppRoute.OperationDetail || route is AppRoute.CommandConsole) {
            IconButton(onClick = { navigation.navigateUp() }) {
                Icon(painterResource(Res.drawable.ic_arrow_back), contentDescription = "Navigate up")
            }
        }
        Text("KARR Key", style = MaterialTheme.typography.titleMedium)
        title?.let {
            Text(
                "  ·  $it",
                modifier = Modifier.semantics { heading(); contentDescription = it },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box(modifier = Modifier.weight(1f))
        TextButton(onClick = onToggleTerminal) {
            Text(if (terminalVisible) "Hide terminal" else "Show terminal")
        }
    }
}

@Composable
internal fun DesktopDashboard(
    session: Session,
    bleState: BleSessionState,
    deviceAuthenticated: Boolean,
    onOpenDevice: () -> Unit,
    onOpenAccessKeys: () -> Unit,
    unitMode: KarrDeviceMode? = null,
    liveUnitStatus: LiveUnitStatus = LiveUnitStatus(),
    vehicleEventLog: List<TimedVehicleEvent> = emptyList(),
    onClearVehicleEvents: () -> Unit = {},
) {
    val uriHandler = LocalUriHandler.current
    ResponsiveContent(Modifier.fillMaxSize()) { contentModifier ->
        Column(
            modifier = contentModifier.fillMaxSize().padding(vertical = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Device",
                            modifier = Modifier.weight(1f).semantics { heading() },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Button(
                            onClick = if (session.roles.isEmpty()) onOpenAccessKeys else onOpenDevice,
                        ) {
                            Text(
                                when {
                                    session.roles.isEmpty() -> "Set up access"
                                    deviceAuthenticated -> "View device"
                                    else -> "Scan"
                                },
                            )
                        }
                    }
                    val status = bleState.homeStatus(accessConfigured = session.roles.isNotEmpty())
                    Text(
                        status,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (deviceAuthenticated) {
                UnitStatusCard(
                    unitMode = unitMode,
                    liveUnitStatus = liveUnitStatus,
                    mostRecentVehicleEvent = vehicleEventLog.firstOrNull(),
                )
            }
            if (vehicleEventLog.isNotEmpty()) {
                // Gentle ticker so the age labels stay fresh without a new event.
                var nowMillis by remember { mutableStateOf(System.currentTimeMillis()) }
                LaunchedEffect(Unit) {
                    while (true) {
                        delay(30_000)
                        nowMillis = System.currentTimeMillis()
                    }
                }
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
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
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "What is KARR/SWDS?",
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "KARR/SWDS security devices are dealer-installed vehicle alarm and control " +
                            "modules. They connect to door locks, the alarm, and other vehicle " +
                            "functions, and communicate with phone apps over Bluetooth. Many owners " +
                            "do not know one is installed in their vehicle.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "Why this matters",
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "These devices use universal authentication—the same access works across " +
                            "devices—instead of credentials unique to each vehicle. This app " +
                            "demonstrates why that can expose vehicle controls. Technical details " +
                            "and supporting research are available below.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            modifier = Modifier.weight(1f),
                            onClick = {
                                uriHandler.openUri(
                                    "https://today.ucsd.edu/story/2-million-cars-with-anti-theft-" +
                                        "systems-installed-by-dealers-are-at-higher-risk-of-theft",
                                )
                            },
                        ) { Text("Security research") }
                        OutlinedButton(
                            modifier = Modifier.weight(1f),
                            onClick = {
                                uriHandler.openUri(
                                    "https://www.karrsecurity.com/karr-security-firmware-update-instructions",
                                )
                            },
                        ) { Text("Firmware updates") }
                    }
                }
            }
            CreditsCard()
        }
    }
}

/** The phone's credits card, plus the version the phone also shows. */
@Composable
private fun CreditsCard() {
    val uriHandler = LocalUriHandler.current
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painter = painterResource(Res.drawable.watch_dogs_mark),
                    contentDescription = "NeedNotApply profile picture",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(72.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        "Developed by",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "NeedNotApply",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        "for The Pirates' Plunder",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                Image(
                    painter = painterResource(Res.drawable.pirates_plunder_mark),
                    contentDescription = "The Pirates' Plunder skull and crossed tusks",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(72.dp),
                )
            }
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = { uriHandler.openUri("https://www.discord.gg/thepirates") },
            ) {
                Text("Join us on Discord")
            }
            Text(
                "Version $DESKTOP_VERSION",
                modifier = Modifier.align(Alignment.CenterHorizontally),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun OperationsRouteContent(
    selectedOperation: RecoveredDeviceOperation?,
    session: Session,
    deviceAuthenticated: Boolean,
    bleState: BleSessionState,
    unitModel: KarrUnitModel?,
    unitMode: KarrDeviceMode?,
    controller: BleController,
    operationStore: DesktopOperationStore,
    deviceReadStore: DesktopDeviceReadStore,
    snackbar: SnackbarHostState,
    navigation: KarrNavigationState,
    query: String,
    filters: OperationFilters,
    onQueryChanged: (String) -> Unit,
    onFiltersChanged: (OperationFilters) -> Unit,
    listState: androidx.compose.foundation.lazy.LazyListState,
    vehicleEventLog: List<TimedVehicleEvent>,
    listeningState: MutableState<ListeningSession?>,
    onDecodedResponse: (com.karr.key.protocol.QtDecodedResponse?) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val executor = remember(controller, operationStore, deviceReadStore, snackbar) {
        DeviceOperationExecutor(
            controller = controller,
            operationStore = operationStore,
            deviceReadStore = deviceReadStore,
            snackbar = snackbar,
        )
    }
    var executingOperationId by remember { mutableStateOf<String?>(null) }
    fun onCommandAcknowledged(command: QtCommand, payload: List<Int>, address: String, sentAtMillis: Long) {
        listeningState.value = listeningSessionAfter(
            listeningState.value,
            command,
            payload,
            address,
            sentAtMillis,
        )
    }
    var latestExecutionResult by remember { mutableStateOf<OperationExecutionResult?>(null) }
    AdaptiveOperationsScreen(
        session = session,
        selectedOperation = selectedOperation,
        deviceAuthenticated = deviceAuthenticated,
        bleState = bleState,
        unitModel = unitModel,
        unitMode = unitMode,
        query = query,
        filters = filters,
        listState = listState,
        onQueryChanged = onQueryChanged,
        onFiltersChanged = onFiltersChanged,
        onOpenCommandConsole = navigation::openCommandConsole,
        onOpenOperation = navigation::openOperation,
        onExecuteOperation = { operation ->
            if (executingOperationId == null) {
                executingOperationId = operation.id
                val sentAtMillis = System.currentTimeMillis()
                val sentToAddress = (bleState as? BleSessionState.Ready)?.address
                scope.launch {
                    try {
                        executor.execute(
                            operation = operation,
                            session = session,
                            deviceAuthenticated = deviceAuthenticated,
                            unitModel = unitModel,
                            unitMode = unitMode,
                            callbacks = if (operation.mutating) {
                                OperationExecutionCallbacks(
                                    onDecodedResponse = onDecodedResponse,
                                    onSucceeded = {
                                        sentToAddress?.let {
                                            onCommandAcknowledged(
                                                operation.command,
                                                operation.payload,
                                                it,
                                                sentAtMillis,
                                            )
                                        }
                                    },
                                )
                            } else {
                                var status: String? = null
                                var decodedResponse: com.karr.key.protocol.QtDecodedResponse? = null
                                var rawResponse: String? = null
                                OperationExecutionCallbacks(
                                    onStatus = { value -> status = value },
                                    onDecodedResponse = { value ->
                                        decodedResponse = value
                                        onDecodedResponse(value)
                                    },
                                    onRawResponse = { value -> rawResponse = value },
                                    onSucceeded = {
                                        latestExecutionResult = OperationExecutionResult(
                                            operationId = operation.id,
                                            status = status,
                                            decodedResponse = decodedResponse,
                                            rawResponse = rawResponse,
                                        )
                                        navigation.openOperation(operation)
                                    },
                                )
                            },
                        )
                    } finally {
                        executingOperationId = null
                    }
                }
            }
        },
        executingOperationId = executingOperationId,
        connectedUnit = (bleState as? BleSessionState.Ready)?.address,
        detailContent = { operation ->
            DeviceOperationScreen(
                session = session,
                operation = operation,
                deviceAuthenticated = deviceAuthenticated,
                bleState = bleState,
                unitModel = unitModel,
                unitMode = unitMode,
                controller = controller,
                operationStore = operationStore,
                deviceReadStore = deviceReadStore,
                snackbar = snackbar,
                onOpenOperation = navigation::openOperation,
                initialExecutionResult = latestExecutionResult,
                onCommandAcknowledged = { action, address, sentAt ->
                    onCommandAcknowledged(action.command, action.payload, address, sentAt)
                },
            )
        },
        listeningPanel = {
            listeningState.value
                ?.takeIf { it.unitAddress == (bleState as? BleSessionState.Ready)?.address }
                ?.let { session ->
                    ListeningPushPanel(
                        session = session,
                        log = vehicleEventLog,
                        onDismiss = { listeningState.value = null },
                    )
                }
        },
    )
}

/**
 * Last-known status of the connected unit — armed state, mode, battery, unit version, and the most
 * recent unit event — as last decoded from the unit's own responses. This is a STATIC "last
 * known" snapshot, not a live feed: nothing here polls or re-reads the unit, and a field with no
 * value yet is shown as a placeholder rather than a guessed or zeroed value. Mirrors Android's
 * `UnitStatusCard` in `com.karr.key.ui`.
 */
@Composable
internal fun UnitStatusCard(
    unitMode: KarrDeviceMode?,
    liveUnitStatus: LiveUnitStatus,
    mostRecentVehicleEvent: TimedVehicleEvent?,
) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // announceOnChange marks the security/state rows worth a screen-reader
            // announcement, keyed per row by identity (not the spoken label) so a
            // label rename can't silently make the drifting battery voltage live.
            val statusRows = listOf(
                UnitStatusRowData("Armed", liveUnitStatus.armed?.displayName ?: "Not yet read", announceOnChange = true),
                UnitStatusRowData("Mode", unitMode?.displayName ?: "Not yet read", announceOnChange = false),
                UnitStatusRowData("Battery", liveUnitStatus.batteryVolts?.let(::formatBatteryVolts) ?: "Not yet read", announceOnChange = false),
                UnitStatusRowData("Ignition", liveUnitStatus.ignitionOn?.let { if (it) "On" else "Off" } ?: "Not yet read", announceOnChange = true),
                UnitStatusRowData("Doors", formatOpenDoors(liveUnitStatus.openDoors), announceOnChange = true),
                UnitStatusRowData("Hood", liveUnitStatus.hoodOpen?.let { if (it) "Open" else "Closed" } ?: "Not yet read", announceOnChange = true),
                UnitStatusRowData("Trunk", liveUnitStatus.trunkOpen?.let { if (it) "Open" else "Closed" } ?: "Not yet read", announceOnChange = true),
                UnitStatusRowData("Unit version", liveUnitStatus.unitVersion?.toString() ?: "Not yet read", announceOnChange = false),
                UnitStatusRowData("Last unit event", mostRecentVehicleEvent?.record?.description ?: "No unit events yet", announceOnChange = false),
            )
            val report = buildString {
                appendLine("Unit status (last known)")
                statusRows.forEach { appendLine("${it.label}: ${it.value}") }
            }.trim()
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Unit status (last known)",
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                CopyButton(
                    text = report,
                    label = "Copy",
                    contentDescription = "Copy unit status to clipboard",
                )
            }
            statusRows.forEach { UnitStatusRow(it.label, it.value, it.announceOnChange) }
        }
    }
}

private data class UnitStatusRowData(
    val label: String,
    val value: String,
    val announceOnChange: Boolean,
)

@Composable
private fun UnitStatusRow(label: String, value: String, announceOnChange: Boolean) {
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                // Read label + value as one stop; announce changes only for the
                // security/state rows (announceOnChange), never the drifting
                // battery voltage or static rows, to avoid screen-reader chatter.
                if (announceOnChange) liveRegion = LiveRegionMode.Polite
            },
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(text = value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

private fun formatOpenDoors(openDoors: List<String>?): String = when {
    openDoors == null -> "Not yet read"
    openDoors.isEmpty() -> "Closed"
    else -> "Open: ${openDoors.joinToString()}"
}

/** Mirrors [com.karr.key.protocol.QtResponseDecoder]'s millivolt formatting, from whole volts. */
private fun formatBatteryVolts(volts: Double): String {
    val millivolts = Math.round(volts * 1000).toInt()
    return "${millivolts / 1000}.${(millivolts % 1000).toString().padStart(3, '0')} V"
}

@Composable
private fun MissingOperationState(onBack: () -> Unit) {
    ResponsiveContent(Modifier.fillMaxSize()) { contentModifier ->
        Column(
            modifier = contentModifier.padding(top = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SectionHeader(
                title = "Operation unavailable",
                supportingText = "This operation is no longer in the local catalog.",
            )
            Button(onClick = onBack) { Text("Back to operations") }
        }
    }
}

internal fun BleSessionState.homeStatus(accessConfigured: Boolean = true): String {
    if (!accessConfigured && (this is BleSessionState.Idle || this is BleSessionState.Scanning)) {
        return "Enter an access key before connecting to a KARR unit."
    }
    return when (this) {
        BleSessionState.Idle -> "Ready to scan."
        BleSessionState.Scanning -> "Scanning for compatible KARR units."
        is BleSessionState.Reconnecting ->
            "Reconnecting to $serial (attempt $attempt of $maxAttempts): $step."
        is BleSessionState.ReconnectFailed -> "Automatic reconnect to $serial stopped: $message"
        is BleSessionState.Connecting -> "Connecting to $address."
        is BleSessionState.DiscoveringUart -> "Discovering the KARR UART service."
        is BleSessionState.UartSubscribed -> "Bluetooth connected; waiting for unit authentication."
        is BleSessionState.AuthenticationRequired -> "The unit requested application authentication."
        is BleSessionState.Authenticating -> "Authenticating the connected unit."
        is BleSessionState.Ready -> listOfNotNull(
            unitModel?.displayName ?: "Model not identified",
            unitMode?.let { mode -> "${mode.displayName} mode" },
        ).joinToString(" • ")
        is BleSessionState.PatchedUnitDetected ->
            "Patched unit — it refused the legacy handshake and is not vulnerable to this technique."
        is BleSessionState.Error -> "Device error: $message"
    }
}

internal fun BleSessionState.shouldStartHomeScan(): Boolean =
    this is BleSessionState.Idle ||
        this is BleSessionState.Error ||
        this is BleSessionState.ReconnectFailed

internal fun shellTopBarTitle(route: AppRoute, operationTitle: String? = null): String? = when (route) {
    AppRoute.Home, AppRoute.Operations, AppRoute.Map, is AppRoute.Settings, AppRoute.Device -> null
    is AppRoute.OperationDetail -> operationTitle ?: "Operation"
    AppRoute.CommandConsole -> "Command console"
}
