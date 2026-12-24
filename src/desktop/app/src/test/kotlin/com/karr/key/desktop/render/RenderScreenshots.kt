package com.karr.key.desktop.render

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.karr.key.ble.DiscoveredDevice
import com.karr.key.ble.KarrCandidateTier
import com.karr.key.ble.KarrDeviceClassification
import com.karr.key.ble.TimedVehicleEvent
import com.karr.key.ble.VehicleEventRecord
import com.karr.key.core.UserRole
import com.karr.key.data.LocalOperation
import com.karr.key.data.LocalOperationState
import com.karr.key.desktop.ui.ActivityHistory
import com.karr.key.desktop.ui.DiscoveredDeviceCard
import com.karr.key.desktop.ui.FavoriteAutoConnectCard
import com.karr.key.desktop.ui.InhibitEditor
import com.karr.key.desktop.ui.KarrDesktopTheme
import com.karr.key.desktop.ui.ScanEmptyState
import com.karr.key.desktop.ui.UnitSettingsEditor
import com.karr.key.desktop.ui.UnitStatusCard
import com.karr.key.protocol.KarrUnitModel
import com.karr.key.protocol.KarrVulnerabilityStatus
import com.karr.key.protocol.LiveUnitStatus
import com.karr.key.protocol.QtSecurityState
import com.karr.key.protocol.QtUnitSettings
import com.karr.key.protocol.ViolationInhibit
import com.karr.key.protocol.ViolationInhibitInput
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
        UnitSettingsEditor(current = settings, model = model, onWrite = {}, onDismiss = {})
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
