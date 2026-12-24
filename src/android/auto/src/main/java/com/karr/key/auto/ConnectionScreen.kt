package com.karr.key.auto

import android.content.pm.PackageManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.constraints.ConstraintManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.karr.key.ble.BleController
import com.karr.key.ble.BlePermissions
import com.karr.key.ble.BleSessionState
import com.karr.key.ble.DiscoveredDevice
import com.karr.key.ble.orderedForConnection
import com.karr.key.core.ResearchAccess
import com.karr.key.core.Session
import com.karr.key.data.KarrCarServices
import com.karr.key.data.LocalKeyRepository
import com.karr.key.data.LocalMapHistoryStore
import com.karr.key.protocol.DeviceKeyPurpose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

internal class ConnectionScreen(
    carContext: CarContext,
    private val services: KarrCarServices,
    private val executor: CarCommandExecutor,
    private val mapHistoryStore: LocalMapHistoryStore,
) : Screen(carContext) {

    /** Addresses in the order the scan list last showed them, so rows don't jump as signals vary. */
    private var shownScanOrder: List<String> = emptyList()

    init {
        services.bleController.state.onEach { invalidate() }.launchIn(lifecycleScope)
        // Discoveries change only `devices`: Scanning is a data object, so `state` never re-emits.
        services.bleController.devices
            .visibleAddressChanges(::scanListDevices)
            .onEach {
                if (services.bleController.state.value is BleSessionState.Scanning) invalidate()
            }
            .launchIn(lifecycleScope)
    }

    // The host caps list length; reserve one slot for the always-appended map row.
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

        val session = ResearchAccess.restrictSession(
            base = LocalKeyRepository().localSession(),
            customerKeyProvisioned = services.deviceKeys.isProvisioned(DeviceKeyPurpose.CUSTOMER),
            dealerKeyProvisioned = services.deviceKeys.isProvisioned(DeviceKeyPurpose.DEALER),
        )

        return when (val state = services.bleController.state.value) {
            is BleSessionState.Ready -> readyTemplate(state, session)
            else -> scanTemplate(state)
        }
    }

    private fun readyTemplate(state: BleSessionState.Ready, session: Session): Template {
        val itemList = ItemList.Builder()
            .addItem(
                Row.Builder()
                    .setTitle(state.name ?: state.address)
                    .addText(
                        "Connected" +
                            (state.unitModel?.let { model -> " · ${model.displayName}" } ?: ""),
                    )
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle("Operations")
                    .addText("View available commands")
                    .setOnClickListener {
                        screenManager.push(
                            OperationsScreen(
                                carContext = carContext,
                                executor = executor,
                                session = session,
                                deviceAuthenticated = true,
                                unitModel = state.unitModel,
                                unitMode = state.unitMode,
                            ),
                        )
                    }
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle("Disconnect")
                    .setOnClickListener { services.bleController.disconnect() }
                    .build(),
            )
            .addItem(mapRow())
            .build()
        return ListTemplate.Builder()
            .setHeader(Header.Builder().setStartHeaderAction(Action.APP_ICON).setTitle("KARR Key").build())
            .setSingleList(itemList)
            .build()
    }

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
                                .addText("Signal ${device.rssi} dBm")
                                .setOnClickListener {
                                    services.bleController.stopScan()
                                    services.bleController.connect(device.address)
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
            .setOnClickListener { action.perform(services.bleController) }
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

/** A way out of a connection state that the car screen offers as its own row. */
internal enum class ScanStateAction(val title: String, val perform: (BleController) -> Unit) {
    SCAN("Scan for units", { it.startScan() }),
    CANCEL("Cancel", { it.disconnect() }),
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
    is BleSessionState.Scanning,
    is BleSessionState.Ready,
    -> emptyList()
}

/**
 * Emits only when the set of addresses [visible] in the scan list changes, so RSSI ticks don't
 * redraw the car template (the host limits how many template updates a task may make).
 */
internal fun Flow<List<DiscoveredDevice>>.visibleAddressChanges(
    visible: (List<DiscoveredDevice>) -> List<DiscoveredDevice>,
): Flow<Set<String>> =
    map { devices -> visible(devices).mapTo(mutableSetOf<String>()) { it.address } as Set<String> }
        .distinctUntilChanged()

/**
 * The KARR units to show in the car scan list: manual-probe-eligible units, the favorite first and
 * then strongest signal, capped to the host's list [contentLimit] with one slot reserved for the
 * always-appended map row. Units in [shownOrder] keep their place ahead of newly found ones (the
 * favorite still leads). Pure and [internal] so the ordering is unit-tested without the car host.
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
    .take((contentLimit - 1).coerceAtLeast(1))
