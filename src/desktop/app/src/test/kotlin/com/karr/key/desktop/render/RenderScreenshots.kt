package com.karr.key.desktop.render

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.karr.key.ble.BleController
import com.karr.key.ble.BleLinkDiagnostics
import com.karr.key.ble.BlePhy
import com.karr.key.ble.BleScanObservation
import com.karr.key.ble.BleSessionState
import com.karr.key.ble.DiscoveredDevice
import com.karr.key.ble.KarrCandidateTier
import com.karr.key.ble.KarrDeviceClassification
import com.karr.key.ble.TimedVehicleEvent
import com.karr.key.ble.VehicleEventRecord
import com.karr.key.core.Capability
import com.karr.key.core.Session
import com.karr.key.core.UserRole
import com.karr.key.data.LocalOperation
import com.karr.key.data.LocalOperationState
import com.karr.key.desktop.data.DesktopDeviceProfileStore
import com.karr.key.desktop.data.DesktopDeviceReadStore
import com.karr.key.desktop.data.DesktopMapHistoryStore
import com.karr.key.desktop.data.DesktopOperationStore
import com.karr.key.desktop.data.FileStringCipher
import com.karr.key.desktop.ui.ActivityHistory
import com.karr.key.desktop.ui.AdaptiveOperationsScreen
import com.karr.key.desktop.ui.DesktopDashboard
import com.karr.key.desktop.ui.DeviceCenterScreen
import com.karr.key.desktop.ui.DeviceOperationScreen
import com.karr.key.desktop.ui.DiscoveredDeviceCard
import com.karr.key.desktop.ui.FavoriteAutoConnectCard
import com.karr.key.desktop.ui.InhibitEditor
import com.karr.key.desktop.ui.KarrDesktopTheme
import com.karr.key.desktop.ui.OperationFilters
import com.karr.key.desktop.ui.ScanEmptyState
import com.karr.key.desktop.ui.SettingsScreen
import com.karr.key.desktop.ui.SettingsSection
import com.karr.key.desktop.ui.UnitSettingsEditor
import com.karr.key.desktop.ui.UnitStatusCard
import com.karr.key.protocol.DeviceKeyProvisioning
import com.karr.key.protocol.DeviceKeyPurpose
import com.karr.key.protocol.KarrDeviceMode
import com.karr.key.protocol.KarrUnitModel
import com.karr.key.protocol.KarrVulnerabilityStatus
import com.karr.key.protocol.LiveUnitStatus
import com.karr.key.protocol.QtSecurityState
import com.karr.key.protocol.QtUnitSettings
import com.karr.key.protocol.RecoveredWorkflowCatalog
import com.karr.key.protocol.ViolationInhibit
import com.karr.key.protocol.ViolationInhibitInput
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.time.Instant

private const val SCALE = 2f

/**
 * Renders key desktop screens to PNGs with synthetic state, without a display or a unit.
 * Run with `./gradlew :desktop:app:renderScreenshots`; the argument is the output directory.
 */
fun main(args: Array<String>) {
    val out = File(args.single()).apply { mkdirs() }
    val model = KarrUnitModel.QT6_CAN

    render(out, "unit-status-populated", widthDp = 640, heightDp = 344) {
        UnitStatusCard(
            unitMode = null,
            liveUnitStatus = LiveUnitStatus(
                armed = QtSecurityState.ARMED,
                batteryVolts = 12.6,
                unitVersion = 200,
                ignitionOn = false,
                hoodOpen = false,
                trunkOpen = false,
                openDoors = listOf("Front driver / wired doors"),
            ),
            // Synthetic event text, not captured from a unit.
            mostRecentVehicleEvent = TimedVehicleEvent(
                record = VehicleEventRecord(description = "Sample unit event", rawHex = ""),
                receivedAtMillis = 0L,
            ),
        )
    }
    render(out, "unit-status-empty", widthDp = 640, heightDp = 344) {
        UnitStatusCard(
            unitMode = null,
            liveUnitStatus = LiveUnitStatus(),
            mostRecentVehicleEvent = null,
        )
    }
    render(out, "inhibit-editor", widthDp = 640, heightDp = 760) {
        InhibitEditor(
            currentMask = ViolationInhibit.maskOf(
                setOf(ViolationInhibitInput.SHOCK, ViolationInhibitInput.TRUNK),
                model,
            ),
            model = model,
            onWrite = {},
            onDismiss = {},
        )
    }

    // Same captured settings payload the protocol form tests use.
    val payload = intArrayOf(
        0x00, 0x00, 0x01, 0x01, 0x02, 0x01, 0x01, 0x00,
        0x00, 0x00, 0x01, 0x02, 0x00, 0x00, 0x01, 0x00,
        0x00, 0x0A, 0x03, 0x00, 0x00, 0x00,
    ).let { values -> ByteArray(values.size) { values[it].toByte() } }
    val settings = checkNotNull(QtUnitSettings.parse(payload, model))
    render(out, "unit-settings-editor", widthDp = 640, heightDp = 2200) {
        UnitSettingsEditor(
            current = settings,
            baseline = payload,
            model = model,
            onWrite = {},
            onDismiss = {},
        )
    }

    // The scan list after one unit is starred: the favorite shows a filled star and a
    // "Favorite" label and is pinned to the top even though its signal is weaker.
    render(out, "favorite-vehicle-cards", widthDp = 600, heightDp = 460) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            DiscoveredDeviceCard(
                device = DiscoveredDevice(
                    address = "C8:2B:96:0A:1F:34",
                    name = "KARR QT6",
                    rssi = -58,
                    connectable = true,
                    classification = KarrDeviceClassification(
                        tier = KarrCandidateTier.CONFIRMED_FORMAT,
                        evidence = "QT service UUID",
                    ),
                ),
                vulnerability = KarrVulnerabilityStatus.UNKNOWN,
                onConnect = {},
                isFavorite = true,
                onToggleFavorite = {},
            )
            DiscoveredDeviceCard(
                device = DiscoveredDevice(
                    address = "D4:9A:20:7C:55:10",
                    name = "KARR QT6",
                    rssi = -41,
                    connectable = true,
                    classification = KarrDeviceClassification(
                        tier = KarrCandidateTier.CONFIRMED_FORMAT,
                        evidence = "QT service UUID",
                    ),
                ),
                vulnerability = KarrVulnerabilityStatus.UNKNOWN,
                onConnect = {},
                isFavorite = false,
                onToggleFavorite = {},
            )
        }
    }

    // The new opt-in "Auto-connect to my vehicle" card: top row armed with a starred favorite
    // set; bottom row the disabled state shown before any vehicle is starred.
    render(out, "favorite-auto-connect-card", widthDp = 600, heightDp = 320) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FavoriteAutoConnectCard(
                favoriteAddress = "C8:2B:96:0A:1F:34",
                enabled = true,
                accessConfigured = true,
                onEnabledChange = {},
            )
            FavoriteAutoConnectCard(
                favoriteAddress = null,
                enabled = false,
                accessConfigured = true,
                onEnabledChange = {},
            )
        }
    }

    // The scan list when a scan finishes with nothing found: the new cause hint sits under the
    // headline so a first-run user knows what to check.
    render(out, "scan-empty-state", widthDp = 560, heightDp = 120) {
        ScanEmptyState(scanning = false)
    }

    val historyNow = Instant.parse("2026-12-24T18:00:00Z")
    fun historyOp(
        type: String,
        state: LocalOperationState,
        minutesAgo: Long,
        error: String? = null,
    ) = LocalOperation(
        id = type + minutesAgo,
        role = UserRole.entries.first(),
        type = type,
        scope = "KARR QT6",
        payload = "payload_bytes=0",
        idempotencyKey = type + minutesAgo,
        state = state,
        attempts = if (error != null) 2 else 1,
        createdUtc = historyNow.minusSeconds(minutesAgo * 60),
        updatedUtc = historyNow.minusSeconds(minutesAgo * 60),
        lastError = error,
    )
    render(out, "operation-history-populated", widthDp = 600, heightDp = 900) {
        ActivityHistory(
            operations = listOf(
                historyOp("BLE_LOCK_DOORS", LocalOperationState.SUCCEEDED, 0),
                historyOp("BLE_READ_STATE", LocalOperationState.SUCCEEDED, 5),
                historyOp(
                    "BLE_READ_VIN",
                    LocalOperationState.FAILED_PERMANENT,
                    120,
                    "Unit rejected the command (invalid mode).",
                ),
                historyOp("BLE_UNLOCK_DOORS", LocalOperationState.IN_FLIGHT, 1_440),
                historyOp("AUTO_LOCK_DOORS", LocalOperationState.SUCCEEDED, 4_320),
            ),
            now = historyNow,
        )
    }
    render(out, "operation-history-empty", widthDp = 600, heightDp = 200) {
        ActivityHistory(operations = emptyList(), now = historyNow)
    }

    // --- README page screenshots -------------------------------------------------------------
    // These six are SIMULATED captures built entirely from synthetic data for the public README:
    // no real GPS location, no real device serial/VIN/MAC. All device names/addresses below are
    // made up for this render, not read from any real unit or session.
    renderReadmeScreenshots(out, model)
}

/** A synthetic "KARR unit" used only for these simulated screenshots -- not a real device. */
private val SYNTHETIC_UNIT = DiscoveredDevice(
    address = "AA:BB:CC:11:22:33",
    name = "DR 1A2B3C4D",
    rssi = -54,
    connectable = true,
    classification = KarrDeviceClassification(
        tier = KarrCandidateTier.CONFIRMED_FORMAT,
        evidence = "DR service UUID",
    ),
)
private val SYNTHETIC_UNIT_2 = DiscoveredDevice(
    address = "DD:EE:FF:44:55:66",
    name = "KARR QT6",
    rssi = -71,
    connectable = true,
    classification = KarrDeviceClassification(
        tier = KarrCandidateTier.CONFIRMED_FORMAT,
        evidence = "QT service UUID",
    ),
)

/** A fixed, non-ticking [BleController] test double: the state it reports is set once and never
 * changes, so these renders need no real radio, unit, or passage of time. Used only by the render
 * harness, never shipped. */
private class StaticBleController(initialState: BleSessionState) : BleController {
    private val stateFlow = MutableStateFlow(initialState)
    override val state: StateFlow<BleSessionState> = stateFlow.asStateFlow()
    private val devicesFlow = MutableStateFlow(listOf(SYNTHETIC_UNIT, SYNTHETIC_UNIT_2))
    override val devices: StateFlow<List<DiscoveredDevice>> = devicesFlow.asStateFlow()
    override val scanObservations: SharedFlow<BleScanObservation> =
        MutableSharedFlow<BleScanObservation>().asSharedFlow()
    override val notifications: SharedFlow<ByteArray> = MutableSharedFlow<ByteArray>().asSharedFlow()
    override val commandMutex: Mutex = Mutex()
    override fun startScan(): Result<Unit> = Result.success(Unit)
    override fun stopScan() = Unit
    override fun connect(address: String): Result<Unit> = Result.success(Unit)
    override fun disconnect() = Unit
    override fun setReconnectAllowed(allowed: Boolean) = Unit
    override fun retryReconnect(): Result<Unit> = Result.success(Unit)
    override suspend fun send(packet: ByteArray): Result<Unit> = Result.success(Unit)
    override fun shutdown() = Unit
}

/** A fixed [DeviceKeyProvisioning] test double reporting synthetic, locally-"provisioned" keys --
 * no real key material is ever read, written, or displayed. Used only by the render harness. */
private class StaticDeviceKeyProvisioning(private val provisioned: Set<DeviceKeyPurpose>) :
    DeviceKeyProvisioning {
    override fun isProvisioned(purpose: DeviceKeyPurpose): Boolean = purpose in provisioned
    override fun provision(purpose: DeviceKeyPurpose, key: ByteArray): Result<Unit> = Result.success(Unit)
    override fun remove(purpose: DeviceKeyPurpose) = Unit
    override suspend fun keyForUnit(serial: String, purpose: DeviceKeyPurpose): Result<ByteArray> =
        Result.failure(UnsupportedOperationException("render harness only"))
}

private fun renderReadmeScreenshots(out: File, model: KarrUnitModel) {
    val readyState = BleSessionState.Ready(
        address = SYNTHETIC_UNIT.address,
        name = SYNTHETIC_UNIT.name,
        unitModel = model,
        unitMode = KarrDeviceMode.USER,
        linkDiagnostics = BleLinkDiagnostics(transmitPhy = BlePhy.LE_1M, receivePhy = BlePhy.LE_1M),
        armed = QtSecurityState.DISARMED,
        unitVersion = 3,
    )
    val session = Session(
        displayName = "Research",
        roles = UserRole.entries.toSet(),
        capabilities = Capability.entries.toSet(),
    )

    // Isolated, throwaway encrypted stores under the render output directory -- never the real
    // per-user app-data files, and nothing written here is real unit or location data.
    val dataDir = File(out, "render-data").apply { mkdirs() }.toPath()
    val cipher = FileStringCipher(keyFile = dataDir.resolve("secret.key"))
    val operationStore = DesktopOperationStore(cipher, dataDir.resolve("operations.json"))
    val deviceReadStore = DesktopDeviceReadStore(cipher = cipher, file = dataDir.resolve("device_reads.json"))
    val deviceProfileStore = DesktopDeviceProfileStore(cipher, dataDir.resolve("device_profiles.json"))
    val mapHistoryStore = DesktopMapHistoryStore(cipher, dataDir.resolve("map_history.json"))
    val deviceKeys = StaticDeviceKeyProvisioning(setOf(DeviceKeyPurpose.CUSTOMER))

    val homeEventLog = listOf(
        TimedVehicleEvent(
            record = VehicleEventRecord(description = "Disarmed", rawHex = ""),
            // A few minutes ago, relative to render time -- synthetic, not a captured event.
            receivedAtMillis = System.currentTimeMillis() - 5 * 60_000L,
        ),
    )
    render(out, "home", widthDp = 412, heightDp = 892) {
        DesktopDashboard(
            session = session,
            bleState = readyState,
            deviceAuthenticated = true,
            onOpenDevice = {},
            onOpenAccessKeys = {},
            unitMode = KarrDeviceMode.USER,
            liveUnitStatus = LiveUnitStatus(
                armed = QtSecurityState.DISARMED,
                batteryVolts = 12.6,
                unitVersion = 3,
                ignitionOn = false,
                hoodOpen = false,
                trunkOpen = false,
                openDoors = emptyList(),
            ),
            vehicleEventLog = homeEventLog,
        )
    }

    // The real device screen, driven by a fixed test-double controller (no radio, no real unit).
    val deviceController = StaticBleController(readyState)
    render(out, "device", widthDp = 412, heightDp = 892) {
        DeviceCenterScreen(
            controller = deviceController,
            accessConfigured = true,
            vehicleEventLog = homeEventLog,
            onClearVehicleEvents = {},
            vulnerabilityByAddress = mapOf(
                SYNTHETIC_UNIT.address.uppercase() to KarrVulnerabilityStatus.VULNERABLE,
            ),
            autoConnectReadEnabled = false,
            onAutoConnectReadEnabledChanged = {},
            autoConnectSendOperationId = "read-state",
            onAutoConnectSendOperationSelected = {},
            favoriteAddress = null,
            onToggleFavorite = {},
            favoriteAutoConnectEnabled = false,
            onFavoriteAutoConnectEnabledChanged = {},
            requestPermissions = { onResult -> onResult(true) },
            snackbar = SnackbarHostState(),
            operationStore = operationStore,
        )
    }

    // Map page: this cannot render headless as the real screen (it embeds a Swing/AWT OSM tile
    // viewer that needs a display and would fetch real map tiles over the network). Stand-in below
    // shows the same marker concept -- synthetic unit pins on a neutral placeholder background, no
    // network fetch, no real or near-real coordinates.
    render(out, "map", widthDp = 412, heightDp = 892) {
        SyntheticMapStandIn()
    }

    render(out, "operations", widthDp = 412, heightDp = 892) {
        AdaptiveOperationsScreen(
            session = session,
            selectedOperation = null,
            deviceAuthenticated = true,
            bleState = readyState,
            unitModel = model,
            unitMode = KarrDeviceMode.USER,
            query = "",
            filters = OperationFilters(),
            listState = LazyListState(),
            onQueryChanged = {},
            onFiltersChanged = {},
            onOpenOperation = {},
            onExecuteOperation = {},
            detailContent = {},
        )
    }

    val operationDetailController = StaticBleController(readyState)
    val detailOperation = checkNotNull(RecoveredWorkflowCatalog.operationById("read-state")) {
        "read-state operation missing from the catalog"
    }
    render(out, "operation-detail", widthDp = 412, heightDp = 892) {
        DeviceOperationScreen(
            session = session,
            operation = detailOperation,
            deviceAuthenticated = true,
            bleState = readyState,
            unitModel = model,
            unitMode = KarrDeviceMode.USER,
            controller = operationDetailController,
            operationStore = operationStore,
            deviceReadStore = deviceReadStore,
            snackbar = SnackbarHostState(),
            onOpenOperation = {},
        )
    }

    val settingsController = StaticBleController(readyState)
    render(out, "settings", widthDp = 412, heightDp = 892) {
        SettingsScreen(
            controller = settingsController,
            deviceKeys = deviceKeys,
            mapHistoryStore = mapHistoryStore,
            deviceReadStore = deviceReadStore,
            deviceProfileStore = deviceProfileStore,
            operationStore = operationStore,
            section = SettingsSection.ACCESS_KEYS,
            onSectionSelected = {},
            onProvisioningChanged = {},
            requestMapHistoryExport = { _ -> },
            requestMapHistoryImport = { _ -> },
            requestKeyFileImport = { _ -> },
            snackbar = SnackbarHostState(),
        )
    }
}

/**
 * Synthetic stand-in for the Map page: a neutral placeholder background (no real map tiles, no
 * network fetch) with a couple of made-up unit markers at arbitrary pixel positions -- not real or
 * near-real GPS coordinates.
 */
@Composable
private fun SyntheticMapStandIn() {
    Column(Modifier.fillMaxSize()) {
        Text(
            "Map",
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Box(Modifier.fillMaxWidth().weight(1f).padding(top = 12.dp)) {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(color = Color(0xFF2A2A2A))
                // A faint placeholder grid stands in for map tiles -- no real tile imagery.
                val step = size.width / 8f
                var x = 0f
                while (x < size.width) {
                    drawLine(Color(0xFF3A3A3A), Offset(x, 0f), Offset(x, size.height))
                    x += step
                }
                var y = 0f
                while (y < size.height) {
                    drawLine(Color(0xFF3A3A3A), Offset(0f, y), Offset(size.width, y))
                    y += step
                }
                // Two synthetic unit markers at arbitrary positions -- not derived from any real
                // location.
                drawCircle(Color.White, radius = 10f, center = Offset(size.width * 0.35f, size.height * 0.4f))
                drawCircle(Color.White, radius = 10f, center = Offset(size.width * 0.62f, size.height * 0.58f))
            }
            Column(Modifier.padding(16.dp)) {
                Text("Placeholder tiles - no real map data", color = Color(0xFFBBBBBB))
            }
        }
        OutlinedCard(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text(SYNTHETIC_UNIT.name + " - last seen nearby", style = MaterialTheme.typography.bodyMedium)
                Text(SYNTHETIC_UNIT_2.name + " - last seen nearby", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

private fun render(
    out: File,
    name: String,
    widthDp: Int,
    heightDp: Int,
    content: @Composable () -> Unit,
) {
    val scene = ImageComposeScene(
        width = (widthDp * SCALE).toInt(),
        height = (heightDp * SCALE).toInt(),
        density = Density(SCALE),
    ) {
        KarrDesktopTheme(darkTheme = true) {
            Surface(Modifier.fillMaxSize()) {
                Box(Modifier.padding(16.dp)) { content() }
            }
        }
    }
    try {
        // Advance the clock so dialog entrance animations have finished before capturing.
        var image = scene.render(0L)
        for (frame in 1..60) {
            image = scene.render(frame * 16_000_000L)
        }
        val png = checkNotNull(image.encodeToData(EncodedImageFormat.PNG)) { "PNG encode failed" }.bytes
        val file = File(out, "$name.png").apply { writeBytes(png) }
        println("Wrote ${file.absolutePath} (${png.size} bytes)")
    } finally {
        scene.close()
    }
}
