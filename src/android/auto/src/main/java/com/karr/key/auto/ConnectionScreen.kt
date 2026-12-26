package com.karr.key.auto

import android.content.pm.PackageManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.constraints.ConstraintManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.karr.key.ble.BleController
import com.karr.key.ble.BlePermissions
import com.karr.key.ble.BleSessionState
import com.karr.key.ble.DiscoveredDevice
import com.karr.key.ble.orderedForConnection
import com.karr.key.ble.shouldConnectFavorite
import com.karr.key.core.KarrTrace
import com.karr.key.core.ResearchAccess
import com.karr.key.core.Session
import com.karr.key.data.KarrCarServices
import com.karr.key.data.LocalKeyRepository
import com.karr.key.data.LocalMapHistoryStore
import com.karr.key.protocol.DeviceKeyPurpose
import com.karr.key.protocol.LIVE_STATUS_POLL_INTERVAL_MILLIS
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

internal class ConnectionScreen(
    carContext: CarContext,
    private val services: KarrCarServices,
    private val executor: CarCommandExecutor,
    private val mapHistoryStore: LocalMapHistoryStore,
) : Screen(carContext) {

    /** Addresses in the order the scan list last showed them, so rows don't jump as signals vary. */
    private var shownScanOrder: List<String> = emptyList()

    /** Polled vehicle state of the connected unit; reset whenever the connection changes. */
    private var live by executor::live

    /** Set on this screen's first start, so the favorite auto-scan is considered only that once. */
    private var favoriteAutoScanConsidered = false

    init {
        services.bleController.state
            .onEach { state ->
                live = live.connectedTo((state as? BleSessionState.Ready)?.address)
                invalidate()
            }
            .launchIn(lifecycleScope)
        pollLiveStatusWhileStarted()
        // Discoveries change only `devices`: Scanning is a data object, so `state` never re-emits.
        services.bleController.devices
            .visibleAddressChanges(::scanListDevices)
            .onEach {
                if (services.bleController.state.value is BleSessionState.Scanning) invalidate()
            }
            .launchIn(lifecycleScope)
        connectFavoriteOnSight()
        scanForFavoriteOnFirstStart()
    }

    /**
     * Mirrors the phone's opt-in "auto-connect to my vehicle": connects to the starred favorite
     * when a running scan sees it, whoever started that scan. Connect only; nothing is sent.
     */
    private fun connectFavoriteOnSight() {
        services.bleController.scanObservations
            .onEach { observation ->
                val isScanning = services.bleController.state.value is BleSessionState.Scanning
                if (!shouldConnectFavorite(
                        observation,
                        services.favoriteAddress,
                        enabled = services.favoriteAutoConnectEnabled,
                        isScanning = isScanning,
                    )
                ) {
                    return@onEach
                }
                val address = observation.device.address
                KarrTrace.log(KarrTrace.SWEEP) {
                    "car favorite auto-connect: connecting to ${observation.device.name ?: address}"
                }
                services.bleController.connect(address).onFailure { failure ->
                    KarrTrace.warn(
                        KarrTrace.SWEEP,
                        "car favorite auto-connect $address rejected: ${failure.message}",
                    )
                }
            }
            .launchIn(lifecycleScope)
    }

    /**
     * The car has no always-on scan, so start one for the favorite. Only on the first start: a
     * later return to this screen (say, after Disconnect) must not scan and reconnect by itself.
     */
    private fun scanForFavoriteOnFirstStart() {
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    if (favoriteAutoScanConsidered) return
                    favoriteAutoScanConsidered = true
                    if (!shouldAutoScanForFavorite(
                            state = services.bleController.state.value,
                            enabled = services.favoriteAutoConnectEnabled,
                            favoriteAddress = services.favoriteAddress,
                            hasPermissions = hasBlePermissions(),
                        )
                    ) {
                        return
                    }
                    services.bleController.startScan().onFailure { failure ->
                        KarrTrace.warn(
                            KarrTrace.SWEEP,
                            "car favorite auto-scan rejected: ${failure.message}",
                        )
                    }
                }
            },
        )
    }

    /**
     * Mirrors the phone's live-status poll: read-only, and only while this screen is visible. It
     * stops as soon as another screen covers this one and reads again immediately on return.
     */
    private fun pollLiveStatusWhileStarted() {
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                services.bleController.state
                    .map { (it as? BleSessionState.Ready)?.address }
                    .distinctUntilChanged()
                    .collectLatest { address ->
                        if (address == null) return@collectLatest
                        while (true) {
                            // A sibling job, so covering the screen (e.g. opening Operations) ends the
                            // loop without abandoning a read halfway through its BLE write.
                            lifecycleScope.launch { pollLiveStatus(address) }.join()
                            delay(LIVE_STATUS_POLL_INTERVAL_MILLIS)
                        }
                    }
            }
        }
    }

    private suspend fun pollLiveStatus(address: String) {
        val ready = services.bleController.state.value as? BleSessionState.Ready ?: return
        if (ready.address != address) return
        live = live.connectedTo(address)
        // refreshLiveStatus re-reads READ_MODE first (armed / mode, folded into the session state by
        // the controller and redrawn through the state collector above), then returns the READ_STATE
        // fields to fold here. READ_MODE is sent whenever the gate is open, even if READ_STATE fails.
        val decoded = executor.refreshLiveStatus(
            session = currentSession(),
            unitModel = ready.unitModel,
            unitMode = ready.unitMode,
            recordState = !live.recorded,
        ) ?: return
        val before = live.status
        live = live.observed(address, decoded)
        if (vehicleStatusChanged(before, live.status)) invalidate()
    }

    private fun currentSession(): Session = ResearchAccess.restrictSession(
        base = LocalKeyRepository().localSession(),
        customerKeyProvisioned = services.deviceKeys.isProvisioned(DeviceKeyPurpose.CUSTOMER),
        dealerKeyProvisioned = services.deviceKeys.isProvisioned(DeviceKeyPurpose.DEALER),
    )

    // The host caps list length; carConnectDevices leaves room for the rows appended after these.
    private fun scanListDevices(devices: List<DiscoveredDevice>): List<DiscoveredDevice> =
        carConnectDevices(
            devices,
            services.favoriteAddress,
            carContext.contentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST),
            shownScanOrder,
        )

    override fun onGetTemplate(): Template {
        if (!hasBlePermissions()) {
            return ListTemplate.Builder()
                .setHeader(Header.Builder().setStartHeaderAction(Action.APP_ICON).setTitle("KARR Key").build())
                .setSingleList(
                    ItemList.Builder()
                        .addItem(
                            Row.Builder()
                                .setTitle("Bluetooth permission needed")
                                .addText("Open KARR Key on your phone to grant Bluetooth access.")
                                .build(),
                        )
                        .build(),
                )
                .build()
        }

        val session = currentSession()

        return when (val state = services.bleController.state.value) {
            is BleSessionState.Ready -> readyTemplate(state, session)
            else -> scanTemplate(state)
        }
    }

    // Every row's title is fixed and only its text (and tap target) changes, so an arm/disarm or a
    // status poll is a ListTemplate refresh, not a new template step. The list is exactly six rows
    // -- the host's guaranteed minimum -- so nothing may be added here without first capping to
    // ConstraintManager.getContentLimit, or it would silently drop the map or Disconnect row.
    private fun readyTemplate(state: BleSessionState.Ready, session: Session): Template {
        val (vehicleLine, batteryAndDoorsLine) = vehicleStatusLines(live.status)
        val itemList = ItemList.Builder()
            .addItem(
                Row.Builder()
                    .setTitle(state.name ?: state.address)
                    .addText(
                        "Connected" +
                            (state.unitModel?.let { model -> " · ${model.displayName}" } ?: ""),
                    )
                    .addText(securityLine(state.armed, state.unitMode))
                    .build(),
            )
        itemList.addItem(securityRow(state, session))
        itemList
            .addItem(
                Row.Builder()
                    .setTitle("Vehicle status")
                    .addText(vehicleLine)
                    .addText(batteryAndDoorsLine)
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle("Operations")
                    .addText("View available commands")
                    .setOnClickListener { openOperations(state, session) }
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle("Disconnect")
                    .setOnClickListener { executor.disconnectByUser() }
                    .build(),
            )
            .addItem(mapRow())
        return ListTemplate.Builder()
            .setHeader(Header.Builder().setStartHeaderAction(Action.APP_ICON).setTitle("KARR Key").build())
            .setSingleList(itemList.build())
            .build()
    }

    /**
     * The lock/unlock shortcut, so neither is buried in the operations list while driving. Fixed
     * title and always present: only the text and tap target follow the armed state, keeping the
     * Ready list a refresh (see readyTemplate) instead of spending a template step on each change.
     */
    private fun securityRow(state: BleSessionState.Ready, session: Session): Row {
        val entry = securityEntry(
            armed = state.armed,
            operations = CarOperationPolicy.carVisibleOperations(session),
        ) { operation ->
            // No liveStatus here: a state-blocked action still opens its confirmation, which says why.
            CarOperationPolicy.blockingReason(
                operation = operation,
                session = session,
                deviceAuthenticated = true,
                unitModel = state.unitModel,
                unitMode = state.unitMode,
            ) == null
        }
        return Row.Builder()
            .setTitle("Lock / unlock doors")
            .addText(entry.detail)
            .setOnClickListener { onSecurityRowTap(entry, state, session) }
            .build()
    }

    /** A Direct entry confirms its action; a Choose opens the full operations list. */
    private fun onSecurityRowTap(
        entry: CarSecurityEntry,
        state: BleSessionState.Ready,
        session: Session,
    ) {
        when (entry) {
            is CarSecurityEntry.Direct -> screenManager.push(
                ConfirmActionScreen(
                    carContext = carContext,
                    executor = executor,
                    operation = entry.operation,
                    session = session,
                    gate = connectionGate(state),
                ),
            )
            is CarSecurityEntry.Choose -> openOperations(state, session)
        }
    }

    private fun openOperations(state: BleSessionState.Ready, session: Session) {
        screenManager.push(
            OperationsScreen(
                carContext = carContext,
                executor = executor,
                session = session,
                gate = connectionGate(state),
            ),
        )
    }

    private fun connectionGate(state: BleSessionState.Ready) =
        CarConnectionGate(services.bleController.state, state.address)

    private fun scanTemplate(state: BleSessionState): Template {
        val itemList = ItemList.Builder()
        if (state !is BleSessionState.Scanning) shownScanOrder = emptyList()
        when (state) {
            is BleSessionState.Idle -> Unit
            is BleSessionState.Scanning -> {
                val devices = scanListDevices(services.bleController.devices.value)
                shownScanOrder = devices.map { it.address }
                if (devices.isEmpty()) {
                    itemList.addItem(
                        Row.Builder().setTitle("Scanning for nearby KARR units...").build(),
                    )
                } else {
                    devices.forEach { device ->
                        itemList.addItem(
                            Row.Builder()
                                .setTitle(device.name ?: device.address)
                                .addText(carScanRowText(device, services.favoriteAddress))
                                .setOnClickListener {
                                    services.bleController.stopScan()
                                    services.bleController.connect(device.address)
                                        .onFailure(carContext::showBleFailure)
                                }
                                .build(),
                        )
                    }
                }
            }
            is BleSessionState.Connecting -> itemList.addItem(
                Row.Builder().setTitle("Connecting to ${state.address}...").build(),
            )
            is BleSessionState.DiscoveringUart -> itemList.addItem(
                Row.Builder().setTitle("Discovering the unit's Bluetooth service...").build(),
            )
            is BleSessionState.UartSubscribed -> itemList.addItem(
                Row.Builder().setTitle("Waiting for the unit to start authentication...").build(),
            )
            is BleSessionState.AuthenticationRequired -> itemList.addItem(
                Row.Builder().setTitle("Authenticating with the unit...").build(),
            )
            is BleSessionState.Authenticating -> itemList.addItem(
                Row.Builder().setTitle("Authenticating with the unit...").build(),
            )
            is BleSessionState.Reconnecting -> itemList.addItem(
                Row.Builder()
                    .setTitle("Reconnecting (attempt ${state.attempt}/${state.maxAttempts})...")
                    .build(),
            )
            is BleSessionState.ReconnectFailed -> itemList.addItem(
                Row.Builder().setTitle(state.message).build(),
            )
            is BleSessionState.PatchedUnitDetected -> itemList.addItem(
                Row.Builder()
                    .setTitle(state.name ?: state.address)
                    .addText(
                        "Did not respond to the legacy authentication this app uses — " +
                            "likely running patched firmware.",
                    )
                    .build(),
            )
            is BleSessionState.Error -> itemList.addItem(
                Row.Builder().setTitle(state.message).build(),
            )
            is BleSessionState.Ready -> Unit
        }
        scanStateActions(state).forEach { itemList.addItem(actionRow(it)) }
        itemList.addItem(mapRow())
        return ListTemplate.Builder()
            .setHeader(Header.Builder().setStartHeaderAction(Action.APP_ICON).setTitle("KARR Key").build())
            .setSingleList(itemList.build())
            .build()
    }

    private fun actionRow(action: ScanStateAction): Row =
        Row.Builder()
            .setTitle(action.title)
            .setOnClickListener {
                action.perform(services.bleController).onFailure(carContext::showBleFailure)
            }
            .build()

    private fun mapRow(): Row =
        Row.Builder()
            .setTitle("Nearby units map")
            .addText("See where KARR units were spotted")
            .setBrowsable(true)
            .setOnClickListener {
                screenManager.push(CarNavMapScreen(carContext, services, mapHistoryStore))
            }
            .build()

    private fun hasBlePermissions(): Boolean =
        BlePermissions.scanAndConnect().all { permission ->
            ContextCompat.checkSelfPermission(carContext, permission) ==
                PackageManager.PERMISSION_GRANTED
        }
}

/** Tells the driver why a scan or connect was refused; these failures leave the state unchanged. */
internal fun CarContext.showBleFailure(failure: Throwable) {
    CarToast.makeText(this, failure.message ?: "Bluetooth request failed.", CarToast.LENGTH_LONG).show()
}

/** A way out of a connection state that the car screen offers as its own row. */
internal enum class ScanStateAction(val title: String, val perform: (BleController) -> Result<Unit>) {
    SCAN("Scan for units", { it.startScan() }),
    STOP("Stop scanning", { Result.success(it.stopScan()) }),
    CANCEL("Cancel", { Result.success(it.disconnect()) }),
    RETRY("Retry", { it.retryReconnect() }),
}

/** The action rows for [state], so no connection state is a dead end without the phone. */
internal fun scanStateActions(state: BleSessionState): List<ScanStateAction> = when (state) {
    is BleSessionState.Idle,
    is BleSessionState.Error,
    is BleSessionState.PatchedUnitDetected,
    -> listOf(ScanStateAction.SCAN)
    is BleSessionState.ReconnectFailed -> listOf(ScanStateAction.RETRY, ScanStateAction.SCAN)
    is BleSessionState.Connecting,
    is BleSessionState.DiscoveringUart,
    is BleSessionState.UartSubscribed,
    is BleSessionState.AuthenticationRequired,
    is BleSessionState.Authenticating,
    is BleSessionState.Reconnecting,
    -> listOf(ScanStateAction.CANCEL)
    is BleSessionState.Scanning -> listOf(ScanStateAction.STOP)
    is BleSessionState.Ready -> emptyList()
}

/**
 * Whether the car should start a scan to find the favorite: opted in, a favorite starred, Bluetooth
 * permitted, and the controller idle so no scan, connection or reconnect is disturbed.
 */
internal fun shouldAutoScanForFavorite(
    state: BleSessionState,
    enabled: Boolean,
    favoriteAddress: String?,
    hasPermissions: Boolean,
): Boolean =
    enabled && !favoriteAddress.isNullOrBlank() && hasPermissions && state is BleSessionState.Idle

/**
 * Emits only when the set of addresses [visible] in the scan list changes, so RSSI ticks don't
 * redraw the car template (the host limits how many template updates a task may make).
 */
internal fun Flow<List<DiscoveredDevice>>.visibleAddressChanges(
    visible: (List<DiscoveredDevice>) -> List<DiscoveredDevice>,
): Flow<Set<String>> =
    map { devices -> visible(devices).mapTo(mutableSetOf<String>()) { it.address } as Set<String> }
        .distinctUntilChanged()

/** The scan row's secondary line; the favorite is labeled here so the title and row count stay put. */
internal fun carScanRowText(device: DiscoveredDevice, favoriteAddress: String?): String {
    val signal = "Signal ${device.rssi} dBm"
    return if (device.address.equals(favoriteAddress, ignoreCase = true)) "Favorite · $signal" else signal
}

/**
 * The KARR units to show in the car scan list: manual-probe-eligible units, the favorite first and
 * then strongest signal, capped to the host's list [contentLimit] less the rows the scan list
 * appends after them (its state actions and the map row), but never below one unit. Units in
 * [shownOrder] keep their place ahead of newly found ones (the favorite still leads). Pure and
 * [internal] so the ordering is unit-tested without the car host.
 */
internal fun carConnectDevices(
    devices: List<DiscoveredDevice>,
    favoriteAddress: String?,
    contentLimit: Int,
    shownOrder: List<String> = emptyList(),
): List<DiscoveredDevice> = devices
    .filter(DiscoveredDevice::manualProbeEligible)
    .orderedForConnection(favoriteAddress)
    .sortedWith(
        compareByDescending<DiscoveredDevice> { it.address.equals(favoriteAddress, ignoreCase = true) }
            .thenBy { shownOrder.indexOf(it.address).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE },
    )
    .take(
        // The scan list renders only in the Scanning state (ConnectionScreen.scanTemplate), which
        // appends that state's action rows (STOP) and the map row after these devices; reserve those
        // trailing rows so devices + trailing never exceed the host limit, but never go below one.
        (contentLimit - scanStateActions(BleSessionState.Scanning).size - 1).coerceAtLeast(1),
    )
