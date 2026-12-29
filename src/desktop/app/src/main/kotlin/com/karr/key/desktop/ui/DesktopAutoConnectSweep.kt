package com.karr.key.desktop.ui

import androidx.compose.material3.SnackbarHostState
import com.karr.key.ble.BleCommandExchange
import com.karr.key.ble.BleCommandExchangeResult
import com.karr.key.ble.BleController
import com.karr.key.ble.BleModeChangeExchange
import com.karr.key.ble.BleScanObservation
import com.karr.key.ble.BleSessionState
import com.karr.key.core.KarrTrace
import com.karr.key.core.Session
import com.karr.key.desktop.data.DesktopDeviceReadStore
import com.karr.key.desktop.data.DesktopMapHistoryStore
import com.karr.key.desktop.data.saveInBackground
import com.karr.key.protocol.KarrVulnerabilityStatus
import com.karr.key.protocol.QtDecodedResponse
import com.karr.key.protocol.QtResponseDecoder
import com.karr.key.protocol.RecoveredDeviceOperation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Per-device cooldown after an auto-sweep send, mirroring Android's AUTO_SWEEP_COOLDOWN_MILLIS. */
internal const val AUTO_SWEEP_COOLDOWN_MILLIS = 20 * 1_000L

/**
 * Hands-free "sweep" driving the desktop auto-connect/read toggle: for each scanned unit, connect
 * when it is eligible, vulnerable (or not-yet-proven), and not cooling down; once Ready, drive the
 * unit to the selected operation's required mode and send it directly, then disconnect and resume
 * scanning so the sweep rotates to the next unit in range. This is a straight port of the Android
 * sweep in `KarrKeyApp.kt` (the connect-loop and on-Ready-send `LaunchedEffect`s), pulled out into a
 * plain class — injected dependencies, no Compose state — so the decision and drive logic can be
 * unit-tested directly against [com.karr.key.desktop.transport.MockBleController] instead of only
 * through the composable. Its logic is unit-validated that way; true end-to-end behaviour against a
 * real radio and unit is, like the rest of desktop BLE, pending hardware validation.
 *
 * The two `LaunchedEffect`s in `DesktopShell.kt` should do no more than collect
 * [BleController.scanObservations] / [BleController.state] and delegate to [onScanObservation] and
 * [onSessionState] respectively — all decisions live here.
 */
internal class DesktopAutoConnectSweep(
    private val controller: BleController,
    private val session: Session,
    private val deviceReadStore: DesktopDeviceReadStore,
    private val mapHistoryStore: DesktopMapHistoryStore,
    private val vulnerabilityBadges: Map<String, KarrVulnerabilityStatus>,
    private val snackbar: SnackbarHostState,
    private val scope: CoroutineScope,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val onDecodedResponse: (QtDecodedResponse?) -> Unit = {},
) {
    private val readExchange = BleCommandExchange(controller)
    private val modeChangeExchange = BleModeChangeExchange(controller)

    private val cooldownUntil = mutableMapOf<String, Long>()
    private val lastReportedGps = mutableMapOf<String, Pair<Double, Double>>()

    // Address of the unit currently being connected/authenticated, so a pre-Ready failure can be
    // cooled down and skipped instead of stalling or tight-looping the sweep. Reset once handled.
    private var pendingAddress: String? = null

    // Ready can be re-emitted more than once per connection (a link-diagnostic or READ_MODE
    // heartbeat update copies it), so guard against duplicate sends within one connection. Reset
    // whenever the session leaves Ready, so a later sweep pass reads the unit again.
    private var handledCurrentReady = false

    /**
     * Connect decision for one scan observation. Mirrors Android's connect-loop `LaunchedEffect`:
     * skip an ineligible device, skip unless the controller is actively [BleSessionState.Scanning],
     * skip while the address is within [cooldownUntil], and skip a unit already proven
     * [KarrVulnerabilityStatus.PATCHED] (the sweep targets vulnerable units only — a manual connect
     * from the Device screen still reaches patched units). Otherwise connects, surfacing a failure
     * via [snackbar].
     */
    suspend fun onScanObservation(observation: BleScanObservation) {
        val device = observation.device
        if (!device.confirmedConnectionEligible) return
        if (controller.state.value !is BleSessionState.Scanning) return
        val key = device.address.uppercase()
        val cooldown = cooldownUntil[key]
        if (cooldown != null && now() < cooldown) {
            KarrTrace.log(KarrTrace.SWEEP) {
                val remaining = (cooldown - now()) / 1000
                "skip ${device.name ?: device.address} (cooldown ${remaining}s)"
            }
            return
        }
        if (vulnerabilityBadges[key] == KarrVulnerabilityStatus.PATCHED) {
            KarrTrace.log(KarrTrace.SWEEP) {
                "skip ${device.name ?: device.address} (patched; auto-connect targets " +
                    "vulnerable units only)"
            }
            return
        }
        KarrTrace.log(KarrTrace.SWEEP) {
            "connect ${device.name ?: device.address} rssi=${device.rssi}"
        }
        controller.connect(device.address).onFailure { failure ->
            KarrTrace.warn(KarrTrace.SWEEP, "connect ${device.address} rejected: ${failure.message}")
            // Fire-and-forget: showSnackbar suspends until dismissal (~4s), which would otherwise
            // block this collector on scanObservations.
            scope.launch { snackbar.showSnackbar(failure.message ?: "Auto-connect failed.") }
        }
    }

    /**
     * Tracks the connection's progress toward [BleSessionState.Ready] (or a pre-Ready failure) so
     * the sweep can cool down and resume scanning either way. Call this with every emission of
     * [BleController.state] while the sweep is enabled.
     */
    suspend fun onSessionState(current: BleSessionState, operation: RecoveredDeviceOperation) {
        when (current) {
            is BleSessionState.Connecting -> {
                pendingAddress = current.address
                handledCurrentReady = false
            }
            is BleSessionState.DiscoveringUart -> pendingAddress = current.address
            is BleSessionState.UartSubscribed -> pendingAddress = current.address
            is BleSessionState.AuthenticationRequired -> pendingAddress = current.address
            is BleSessionState.Authenticating -> pendingAddress = current.address
            is BleSessionState.Ready -> {
                if (handledCurrentReady) return
                handledCurrentReady = true
                pendingAddress = null
                onReady(current, operation)
            }
            is BleSessionState.Error -> {
                val failed = pendingAddress
                pendingAddress = null
                handledCurrentReady = false
                if (failed != null) {
                    cooldownUntil[failed.uppercase()] = now() + AUTO_SWEEP_COOLDOWN_MILLIS
                }
                KarrTrace.warn(
                    KarrTrace.SWEEP,
                    "error on ${failed ?: "unknown"}: ${current.message}; cooldown + resume scan",
                )
                controller.startScan().onFailure { failure ->
                    // Fire-and-forget: showSnackbar suspends until dismissal (~4s), which would
                    // otherwise block this collector on controller.state.
                    scope.launch { snackbar.showSnackbar(failure.message ?: "Could not resume scanning.") }
                }
            }
            is BleSessionState.Idle -> {
                // A non-patched disconnect reported while we were mid-connect (after Connecting but
                // before Ready) — e.g. a dropped UART link. pendingAddress is null here when this
                // Idle instead followed onReady's own disconnect() call (it nulls pendingAddress
                // before disconnecting), so that normal post-send path does NOT double-rescan.
                val failed = pendingAddress
                pendingAddress = null
                handledCurrentReady = false
                if (failed != null) {
                    cooldownUntil[failed.uppercase()] = now() + AUTO_SWEEP_COOLDOWN_MILLIS
                    KarrTrace.warn(
                        KarrTrace.SWEEP,
                        "disconnected mid-connect on $failed; cooldown + resume scan",
                    )
                    controller.startScan().onFailure { failure ->
                        scope.launch { snackbar.showSnackbar(failure.message ?: "Could not resume scanning.") }
                    }
                }
            }
            is BleSessionState.PatchedUnitDetected -> {
                // Terminal state the controller doesn't auto-return to Scanning from: cool the unit
                // down (so the sweep stops retrying it) and resume scanning ourselves, same as Error.
                // PatchedUnitDetected always carries its own address; pendingAddress is only a
                // fallback for parity with the Error branch's pattern.
                val detected = current.address.ifBlank { null } ?: pendingAddress
                pendingAddress = null
                handledCurrentReady = false
                if (detected != null) {
                    cooldownUntil[detected.uppercase()] = now() + AUTO_SWEEP_COOLDOWN_MILLIS
                }
                KarrTrace.log(KarrTrace.SWEEP) {
                    "patched unit detected on ${detected ?: "unknown"}; cooldown + resume scan"
                }
                controller.startScan().onFailure { failure ->
                    scope.launch { snackbar.showSnackbar(failure.message ?: "Could not resume scanning.") }
                }
            }
            else -> handledCurrentReady = false
        }
    }

    /**
     * Drives [ready] to [operation]'s required mode, sends it directly (bypassing
     * [DeviceOperationExecutor], which awaits snackbar dismissal and would stall the sweep), records
     * any decoded read and the unit's self-reported GPS (deduped), then always sets the cooldown,
     * disconnects, and resumes scanning — win or lose — so a device that fails or times out isn't
     * retried every pass.
     */
    suspend fun onReady(ready: BleSessionState.Ready, operation: RecoveredDeviceOperation) {
        KarrTrace.log(KarrTrace.SWEEP) {
            "ready ${ready.name ?: ready.address} " +
                "model=${ready.unitModel?.displayName ?: "?"} " +
                "mode=${ready.unitMode?.name ?: "?"}; reading"
        }
        val initialAccess = operation.executionAccess(
            session = session,
            deviceAuthenticated = true,
            unitModel = ready.unitModel,
            unitMode = ready.unitMode,
        )
        val drive = modeChangeExchange.driveToRequiredMode(
            session = session,
            action = initialAccess.action,
            unitModel = ready.unitModel,
            startMode = ready.unitMode,
            onHop = { from, to ->
                KarrTrace.log(KarrTrace.SWEEP) {
                    "mode ${from?.name ?: "?"} -> ${to.name} for ${operation.label}"
                }
            },
        )
        drive.failure?.let { failure ->
            KarrTrace.warn(KarrTrace.SWEEP, "mode switch failed: ${failure::class.simpleName}")
        }
        val access = if (drive.changed) {
            operation.executionAccess(
                session = session,
                deviceAuthenticated = true,
                unitModel = ready.unitModel,
                unitMode = drive.finalMode,
            )
        } else {
            initialAccess
        }
        if (access.blockingReason == null) {
            val action = access.action
            val result = readExchange.sendAndAwait(
                packet = action.packet(),
                expectedCommand = action.command,
            )
            if (result is BleCommandExchangeResult.Acknowledged) {
                val decoded = QtResponseDecoder.decode(result.response, ready.unitModel)
                onDecodedResponse(decoded)
                deviceReadStore.recordReadIfApplicable(
                    controller = controller,
                    command = action.command,
                    mutating = action.mutating,
                    decoded = decoded,
                    fallbackUnitModel = ready.unitModel,
                )
                // READ_STATE's self-reported GPS is a stale last-known fix (static, often off by a
                // while), so it is NOT the plotted position — the map locates from RSSI. But it's a
                // recently-visited location worth keeping as a secondary annotation. Deduped so a
                // static fix isn't re-written on every sweep pass.
                decoded?.vehiclePosition?.let { position ->
                    val key = ready.address.uppercase()
                    val coord = position.latitude to position.longitude
                    if (lastReportedGps[key] != coord) {
                        lastReportedGps[key] = coord
                        withContext(Dispatchers.IO) {
                            saveInBackground {
                                mapHistoryStore.addVehicleReportedPosition(
                                    deviceAddress = ready.address,
                                    deviceName = ready.name,
                                    latitude = position.latitude,
                                    longitude = position.longitude,
                                )
                            }
                        }
                        KarrTrace.log(KarrTrace.MAP) {
                            // Coordinates are PII: log only that a fix was recorded, never lat/lon.
                            "reported GPS fix recorded for ${ready.name ?: ready.address}"
                        }
                    }
                }
            }
        } else {
            KarrTrace.log(KarrTrace.SWEEP) {
                "send skipped for ${ready.address}: ${access.blockingReason}"
            }
        }
        cooldownUntil[ready.address.uppercase()] = now() + AUTO_SWEEP_COOLDOWN_MILLIS
        KarrTrace.log(KarrTrace.SWEEP) { "disconnect ${ready.address}; resume scan" }
        controller.disconnect()
        controller.startScan().onFailure { failure ->
            // Fire-and-forget: showSnackbar suspends until dismissal (~4s), which would otherwise
            // block this collector on controller.state.
            scope.launch { snackbar.showSnackbar(failure.message ?: "Could not resume scanning.") }
        }
    }

    /**
     * Resets the connection-tracking fields ([pendingAddress], [handledCurrentReady]) without
     * touching the cooldown/GPS maps, which must survive across sweep runs. Call this once at the
     * top of a freshly (re)started [onSessionState] collector — e.g. the send-loop `LaunchedEffect`
     * in `DesktopShell.kt`, which is keyed on the auto-connect operation/toggle and therefore
     * restarts independently of this [DesktopAutoConnectSweep] instance's own lifetime. Without this
     * reset, a restart mid-`onReady` (the collector cancelled before `onReady`'s unconditional
     * cooldown/disconnect/startScan tail) would leave `handledCurrentReady=true` and
     * `pendingAddress` stale, so the replayed `Ready` emission from the new collector is silently
     * dropped and the unit is stranded connected — mirroring Android's per-run-local vars.
     */
    internal fun resetConnectionTracking() {
        pendingAddress = null
        handledCurrentReady = false
    }

    /** Exposed for tests: whether [address] is currently within its post-send cooldown window. */
    internal fun isCoolingDown(address: String): Boolean {
        val until = cooldownUntil[address.uppercase()] ?: return false
        return now() < until
    }

    /** Exposed for tests only: seeds the cooldown map without going through a full [onReady] send. */
    internal fun seedCooldownForTest(address: String, untilMillis: Long) {
        cooldownUntil[address.uppercase()] = untilMillis
    }
}
