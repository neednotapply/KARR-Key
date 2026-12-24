package com.karr.key.desktop.transport

import com.karr.key.ble.BleController
import com.karr.key.ble.BleSessionState
import com.karr.key.ble.BleScanObservation
import com.karr.key.ble.CompatibleKarrDevice
import com.karr.key.ble.DiscoveredDevice
import com.karr.key.ble.ReconnectPolicy
import com.karr.key.ble.ReconnectTarget
import com.karr.key.ble.isPatchedUnitDisconnect
import com.karr.key.ble.withReadModeObservation
import com.karr.key.core.KarrTrace
import com.karr.key.protocol.AuthenticationAction
import com.karr.key.protocol.DeviceAuthenticator
import com.karr.key.protocol.KarrAuthenticationSession
import com.karr.key.protocol.PacketParseResult
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtProtocolCodec
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A [BleController] for the desktop host, orchestrating the KARR session
 * (classification, the legacy REQUEST_AUTH -> READ_MODE -> PROVIDE_AUTH ->
 * AUTH_SUCCESS handshake via [KarrAuthenticationSession], and patched-unit
 * detection) over a raw [RawBleTransport]. The transport is the Windows-native
 * WinRT helper in production; a fake transport drives the same logic in tests, so
 * the orchestration is verified without a radio. This mirrors the Android
 * AndroidBleController's notification handling.
 *
 * Automatic reconnect mirrors the Android subsystem and shares its
 * [ReconnectPolicy]: when an authenticated link drops while reconnect is allowed,
 * each backoff attempt re-scans for the same DR/QT serial, connects to the
 * matched address and waits for a fresh authentication. The state stays
 * [BleSessionState.Reconnecting] until it reaches Ready or gives up with
 * [BleSessionState.ReconnectFailed]. Any user scan, stop-scan, connect or
 * disconnect cancels the cycle.
 *
 * Cancelling a connection attempt makes the transport report a disconnect for it,
 * which is ignored so it cannot overwrite the user's new state. Known residual
 * edge: a genuine drop of the old reconnect link (not our own teardown) racing a
 * user [connect] can still flash Idle, which the following Connected ->
 * DiscoveringUart corrects. Closing it needs the Disconnected event to carry the
 * connection address or epoch (a helper-protocol change).
 *
 * Not included: PHY diagnostics. Real-hardware validation (including reconnect)
 * is pending — treat as source-backed until observed, matching the project's
 * convention for un-exercised paths.
 */
class WindowsBleController(
    authenticator: DeviceAuthenticator,
    private val transport: RawBleTransport,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : BleController {
    private val authentication = KarrAuthenticationSession(authenticator)

    private val _state = MutableStateFlow<BleSessionState>(BleSessionState.Idle)
    override val state: StateFlow<BleSessionState> = _state.asStateFlow()
    override val commandMutex: Mutex = Mutex()

    private val _devices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    override val devices: StateFlow<List<DiscoveredDevice>> = _devices.asStateFlow()

    private val _scanObservations = MutableSharedFlow<BleScanObservation>(extraBufferCapacity = 32)
    override val scanObservations: SharedFlow<BleScanObservation> = _scanObservations.asSharedFlow()

    private val _notifications = MutableSharedFlow<ByteArray>(extraBufferCapacity = 32)
    override val notifications: SharedFlow<ByteArray> = _notifications.asSharedFlow()

    // Touched on both the UI thread (connect/disconnect/resetSession, under [lock]) and the single
    // transport-event collector (handleEvent and its callees, off-lock), so they must publish safely
    // across threads: a ConcurrentHashMap for the device map and @Volatile for the session scalars,
    // as the Android controller does. No single field is part of a compound check-then-act that would
    // need the lock -- reads capture into a local first, and the map's get/put/values are each
    // independent. @Volatile gives per-field visibility, not group atomicity: the connectedAddress/
    // connectedName pair is deliberately not a consistent snapshot (a reader can see a new address
    // with a stale name) -- that is the pre-existing epoch limitation in the class KDoc above, bounded
    // by the resetSession() that brackets each paired write, and closing it needs the address-carrying
    // Disconnected event, not a wider lock.
    private val discovered = ConcurrentHashMap<String, DiscoveredDevice>()
    @Volatile
    private var connectedAddress: String? = null
    @Volatile
    private var connectedName: String? = null
    @Volatile
    private var uartSubscribed = false
    @Volatile
    private var sawLegacyChallenge = false
    @Volatile
    private var sawNonLegacyFrame = false

    // Reconnect bookkeeping. User calls (UI thread), transport events and the
    // reconnect cycle run on different threads, so they all go through [lock].
    private val lock = Any()
    private var reconnectAllowed = false
    private var userDisconnecting = false
    private var shuttingDown = false
    private var authenticatedLink = false
    private var activeTarget: ReconnectTarget? = null
    private var lastAuthenticatedTarget: ReconnectTarget? = null
    private var reconnectTarget: ReconnectTarget? = null
    private var reconnectAttempt = 0
    private var reconnectJob: Job? = null
    // Bumped on every cancel/start so a superseded cycle can no longer act.
    private var cycleGeneration = 0
    // Disconnected events still owed for attempts that a user action tore down.
    private var expectedTeardownEchoes = 0
    private var pendingScan: CompletableDeferred<Result<DiscoveredDevice>>? = null
    private var pendingAttempt: CompletableDeferred<AttemptOutcome>? = null

    init {
        scope.launch {
            transport.events.collect { event -> handleEvent(event) }
        }
    }

    override fun startScan(): Result<Unit> = synchronized(lock) {
        KarrTrace.log(KarrTrace.SWEEP) { "manual scan started (windows)" }
        expectedTeardownEchoes = 0
        cancelReconnect(clearTarget = true)
        _state.value = BleSessionState.Scanning
        transport.startScan()
    }

    override fun stopScan(): Unit = synchronized(lock) {
        val reconnecting = reconnectJob?.isActive == true
        if (reconnecting) cancelReconnect(clearTarget = true)
        transport.stopScan()
        if (reconnecting || _state.value is BleSessionState.Scanning) {
            _state.value = BleSessionState.Idle
        }
    }

    override fun connect(address: String): Result<Unit> = synchronized(lock) {
        expectedTeardownEchoes = 0
        cancelReconnect(clearTarget = true)
        resetSession()
        connectedAddress = address
        connectedName = discovered[address]?.name
        activeTarget = ReconnectPolicy.targetFor(discovered[address])
        KarrTrace.log(KarrTrace.BLE) { "connect ${connectedName ?: address}" }
        _state.value = BleSessionState.Connecting(address)
        transport.connect(address)
    }

    override fun disconnect(): Unit = synchronized(lock) {
        KarrTrace.log(KarrTrace.BLE) { "disconnect (windows)" }
        cancelReconnect(clearTarget = true)
        lastAuthenticatedTarget = null
        transport.disconnect()
        resetSession()
        _state.value = BleSessionState.Idle
    }

    override fun beginUserDisconnect(): Unit = synchronized(lock) {
        userDisconnecting = true
    }

    override fun endUserDisconnect(): Unit = synchronized(lock) {
        userDisconnecting = false
    }

    override fun setReconnectAllowed(allowed: Boolean): Unit = synchronized(lock) {
        KarrTrace.log(KarrTrace.POLICY) { "reconnect allowed=$allowed (windows)" }
        reconnectAllowed = allowed
        val target = reconnectTarget ?: return@synchronized
        val running = reconnectJob?.isActive == true
        if (allowed) {
            if (!running && !shuttingDown && _state.value !is BleSessionState.Ready) {
                startReconnectCycle(target)
            }
        } else if (running) {
            cancelReconnect(clearTarget = false)
            publishReconnecting(target, "Automatic reconnect paused")
        }
    }

    override fun retryReconnect(): Result<Unit> = synchronized(lock) {
        runCatching {
            check(!shuttingDown && reconnectAllowed) { "Automatic reconnect is not currently allowed." }
            val target = checkNotNull(reconnectTarget) {
                "There is no previously authenticated KARR unit to reconnect."
            }
            check(reconnectJob?.isActive != true) { "Automatic reconnect is already running." }
            startReconnectCycle(target)
        }
    }

    override suspend fun send(packet: ByteArray): Result<Unit> = transport.write(packet)

    override fun shutdown() {
        synchronized(lock) {
            shuttingDown = true
            cancelReconnect(clearTarget = true)
        }
        transport.shutdown()
        scope.cancel()
    }

    private fun resetSession() {
        authentication.reset()
        authenticatedLink = false
        uartSubscribed = false
        sawLegacyChallenge = false
        sawNonLegacyFrame = false
    }

    /** Must hold [lock]. */
    private fun startReconnectCycle(target: ReconnectTarget) {
        reconnectJob?.cancel()
        val generation = ++cycleGeneration
        reconnectAttempt = 1
        publishReconnecting(target, "Preparing a same-unit reconnect")
        reconnectJob = scope.launch { runReconnectCycle(target, generation) }
    }

    /** Must hold [lock]. Stops the cycle along with any scan or connection it started. */
    private fun cancelReconnect(clearTarget: Boolean) {
        cycleGeneration++
        reconnectJob?.cancel()
        reconnectJob = null
        if (pendingScan != null) {
            pendingScan = null
            transport.stopScan()
        }
        if (pendingAttempt != null) {
            pendingAttempt = null
            expectedTeardownEchoes++
            transport.disconnect()
            resetSession()
        }
        if (clearTarget) {
            reconnectTarget = null
            reconnectAttempt = 0
        }
    }

    /** Runs [block] under [lock] only if the cycle [generation] has not been superseded. */
    private inline fun ifCurrentCycle(generation: Int, block: () -> Unit): Boolean =
        synchronized(lock) {
            val current = generation == cycleGeneration && reconnectAllowed && !shuttingDown
            if (current) block()
            current
        }

    private fun publishReconnecting(target: ReconnectTarget, step: String) {
        _state.value = BleSessionState.Reconnecting(
            serial = target.serial,
            attempt = reconnectAttempt,
            maxAttempts = ReconnectPolicy.maxAttempts,
            step = step,
        )
    }

    private suspend fun runReconnectCycle(target: ReconnectTarget, generation: Int) {
        var lastFailure = "The last authenticated KARR unit was not available for automatic reconnect."
        for ((index, delayMillis) in ReconnectPolicy.retryDelaysMillis.withIndex()) {
            val waiting = ifCurrentCycle(generation) {
                reconnectAttempt = index + 1
                publishReconnecting(target, "Retrying in ${delayMillis / 1_000} s")
            }
            if (!waiting) return
            delay(delayMillis)

            val scan = CompletableDeferred<Result<DiscoveredDevice>>()
            val scanning = ifCurrentCycle(generation) {
                pendingScan = scan
                publishReconnecting(target, "Scanning only for this authenticated unit")
                transport.startScan().onFailure { scan.complete(Result.failure(it)) }
            }
            if (!scanning) return
            val seen = withTimeoutOrNull(RECONNECT_SCAN_TIMEOUT_MS) { scan.await() }
            val scanStopped = ifCurrentCycle(generation) {
                pendingScan = null
                transport.stopScan()
            }
            if (!scanStopped) return
            val candidate = seen?.getOrNull()
            if (candidate == null) {
                lastFailure = seen?.exceptionOrNull()?.message
                    ?: "${target.serial} was not seen during the automatic reconnect scan."
                continue
            }

            val attempt = CompletableDeferred<AttemptOutcome>()
            val connecting = ifCurrentCycle(generation) {
                resetSession()
                connectedAddress = candidate.address
                connectedName = candidate.name
                activeTarget = target
                pendingAttempt = attempt
                publishReconnecting(target, "Connecting to the matched unit")
                transport.connect(candidate.address).onFailure {
                    attempt.complete(
                        AttemptOutcome.Retryable(it.message ?: "The reconnect could not be started."),
                    )
                }
            }
            if (!connecting) return
            withTimeoutOrNull(RECONNECT_CONNECTION_TIMEOUT_MS) { attempt.await() }
            // No-op if an outcome arrived, including one that raced the timeout.
            attempt.complete(
                AttemptOutcome.Retryable(
                    "The Bluetooth connection and fresh authentication did not finish within " +
                        "${RECONNECT_CONNECTION_TIMEOUT_MS / 1_000} seconds.",
                ),
            )
            val outcome = attempt.await()
            if (outcome == AttemptOutcome.Authenticated) return
            val tornDown = ifCurrentCycle(generation) {
                pendingAttempt = null
                transport.disconnect()
                resetSession()
            }
            if (!tornDown) return
            if (outcome is AttemptOutcome.Terminal) {
                ifCurrentCycle(generation) { publishReconnectFailed(target, outcome.reason) }
                return
            }
            lastFailure = (outcome as AttemptOutcome.Retryable).reason
        }
        ifCurrentCycle(generation) { publishReconnectFailed(target, lastFailure) }
    }

    private fun publishReconnectFailed(target: ReconnectTarget, message: String) {
        KarrTrace.warn(KarrTrace.BLE, "reconnect to ${target.serial} failed: $message")
        _state.value = BleSessionState.ReconnectFailed(
            serial = target.serial,
            attempts = reconnectAttempt,
            message = message,
        )
    }

    private val reconnectOwnsState: Boolean
        get() = _state.value.let {
            it is BleSessionState.Reconnecting || it is BleSessionState.ReconnectFailed
        }

    /**
     * Publishes a connection-progress state, unless reconnect owns the public state: an attempt
     * keeps showing [BleSessionState.Reconnecting] until it is authenticated. Progress that
     * arrives before an owed teardown echo belongs to the torn-down link and is not shown.
     */
    private fun publishProgress(next: BleSessionState) = synchronized(lock) {
        if (!reconnectOwnsState && expectedTeardownEchoes == 0) _state.value = next
    }

    private suspend fun handleEvent(event: RawBleEvent) {
        when (event) {
            is RawBleEvent.ScanResult -> onScanResult(event)
            is RawBleEvent.Connected -> {
                connectedAddress = event.address
                publishProgress(BleSessionState.DiscoveringUart(event.address))
            }
            RawBleEvent.UartReady -> {
                uartSubscribed = true
                val address = connectedAddress ?: return
                publishProgress(BleSessionState.UartSubscribed(address, connectedName))
            }
            is RawBleEvent.Notification -> onNotification(event.data)
            is RawBleEvent.Disconnected -> onDisconnected(event.status)
            is RawBleEvent.Failure -> onFailure(event.message)
        }
    }

    private fun onFailure(message: String) = synchronized(lock) {
        val attempt = pendingAttempt
        val scan = pendingScan
        when {
            attempt != null -> attempt.complete(AttemptOutcome.Retryable(message))
            scan != null -> scan.complete(Result.failure(IllegalStateException(message)))
            reconnectOwnsState -> KarrTrace.warn(KarrTrace.BLE, "ignored while reconnecting: $message")
            else -> _state.value = BleSessionState.Error(message)
        }
    }

    private fun onScanResult(result: RawBleEvent.ScanResult) {
        val serviceUuids = result.serviceUuids.mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() }
        val classification = CompatibleKarrDevice.classify(
            name = result.name,
            advertisedServices = serviceUuids,
            manufacturerData = result.manufacturerData,
        )
        val device = DiscoveredDevice(
            address = result.address,
            name = result.name,
            rssi = result.rssi,
            connectable = result.connectable,
            classification = classification,
        )
        discovered[result.address] = device
        synchronized(lock) {
            val target = reconnectTarget
            if (target != null && ReconnectPolicy.matches(target, device)) {
                pendingScan?.complete(Result.success(device))
            }
        }
        _devices.value = discovered.values.sortedByDescending { it.rssi }
        val now = System.currentTimeMillis()
        _scanObservations.tryEmit(
            BleScanObservation(
                device = device,
                observedUtcMillis = now,
                observedElapsedRealtimeMillis = System.nanoTime() / 1_000_000,
            ),
        )
    }

    private suspend fun onNotification(value: ByteArray) {
        val copy = value.copyOf()
        val parsed = QtProtocolCodec.parse(copy)
        if (parsed is PacketParseResult.Success) {
            _state.value = _state.value.withReadModeObservation(parsed.packet)
        } else if (_state.value is BleSessionState.UartSubscribed) {
            sawNonLegacyFrame = true
        }
        _notifications.tryEmit(copy)
        if (parsed !is PacketParseResult.Success) return

        val address = connectedAddress ?: return
        val name = connectedName
        val action = authentication.onPacket(unitSerial = name.orEmpty(), packet = parsed.packet)

        if (parsed.packet.command == QtCommand.REQUEST_AUTH) {
            sawLegacyChallenge = true
            publishProgress(
                BleSessionState.AuthenticationRequired(address, name, parsed.packet.payload.size),
            )
        }
        when (action) {
            AuthenticationAction.None -> Unit
            is AuthenticationAction.Send -> {
                val step = when (action.command) {
                    QtCommand.READ_MODE -> "Reading unit mode"
                    QtCommand.PROVIDE_AUTH -> "Sending local challenge response"
                    else -> action.command.name
                }
                publishProgress(BleSessionState.Authenticating(address, name, step))
                val packet = QtProtocolCodec.generateOriginal(action.command, action.payload)
                transport.write(packet).onFailure {
                    authentication.reset()
                    onFailure(it.message ?: "KARR authentication write failed.")
                }
                if (action.command == QtCommand.PROVIDE_AUTH) {
                    action.payload.fill(0)
                    packet.fill(0)
                }
            }
            is AuthenticationAction.Authenticated -> {
                KarrTrace.log(KarrTrace.AUTH) {
                    "AUTH_SUCCESS ${name ?: address} model=${action.unitModel?.displayName ?: "unknown"} " +
                        "mode=${action.unitMode.name}"
                }
                onAuthenticated(
                    BleSessionState.Ready(
                        address = address,
                        name = name,
                        unitModel = action.unitModel,
                        unitMode = action.unitMode,
                        armed = action.armed,
                        unitVersion = action.unitVersion,
                    ),
                )
            }
            is AuthenticationAction.Failed -> {
                KarrTrace.warn(KarrTrace.AUTH, "AUTH failed: ${action.reason}")
                synchronized(lock) {
                    authenticatedLink = false
                    val attempt = pendingAttempt
                    if (attempt != null) {
                        // As on Android, a rejected handshake ends the cycle; it tears down the link.
                        attempt.complete(AttemptOutcome.Terminal(action.reason))
                    } else {
                        _state.value = BleSessionState.Error(action.reason)
                        transport.disconnect()
                    }
                }
            }
        }
    }

    private fun onAuthenticated(ready: BleSessionState.Ready) = synchronized(lock) {
        authenticatedLink = true
        // A link that never came up sends no echo; don't let that swallow this link's drop.
        expectedTeardownEchoes = 0
        lastAuthenticatedTarget = activeTarget
            ?: ReconnectPolicy.targetFor(discovered[ready.address])
        val attempt = pendingAttempt
        if (attempt != null) {
            pendingAttempt = null
            reconnectTarget = null
            reconnectAttempt = 0
        }
        _state.value = ready
        attempt?.complete(AttemptOutcome.Authenticated)
    }

    private fun onDisconnected(status: Int) = synchronized(lock) {
        if (expectedTeardownEchoes > 0) {
            // Our own teardown: the user action that caused it has already set the state.
            expectedTeardownEchoes--
            resetSession()
            return@synchronized
        }
        val attempt = pendingAttempt
        if (attempt != null) {
            attempt.complete(
                AttemptOutcome.Retryable("The link dropped before authentication finished."),
            )
            resetSession()
            return@synchronized
        }
        // Reconnect's own teardown (or a late event) must neither clobber nor restart its state.
        if (reconnectOwnsState) {
            resetSession()
            return@synchronized
        }
        val previous = _state.value
        // A failed write can surface as Error just ahead of the drop it was caused by.
        val wasAuthenticated = previous is BleSessionState.Ready ||
            (previous is BleSessionState.Error && authenticatedLink)
        val patched = isPatchedUnitDisconnect(
            uartSubscribed = uartSubscribed,
            sawLegacyAuthChallenge = sawLegacyChallenge,
            isReconnect = false,
            previousState = previous,
        )
        val target = lastAuthenticatedTarget
        if (patched) {
            val evidence = if (sawNonLegacyFrame) {
                "The unit answered with a non-legacy frame and never issued the 8-byte challenge."
            } else {
                "The unit accepted the link but never issued the legacy authentication challenge."
            }
            _state.value = BleSessionState.PatchedUnitDetected(
                address = connectedAddress.orEmpty(),
                name = connectedName,
                evidence = evidence,
            )
            resetSession()
        } else if (userDisconnecting) {
            // The unit dropped the link in answer to the user's disconnect, before disconnect()
            // ran: go idle without reconnecting.
            _state.value = BleSessionState.Idle
            resetSession()
        } else if (wasAuthenticated && reconnectAllowed && !shuttingDown && target != null) {
            KarrTrace.log(KarrTrace.BLE) { "link dropped (status $status); reconnecting ${target.serial}" }
            resetSession()
            reconnectTarget = target
            startReconnectCycle(target)
        } else {
            _state.value = BleSessionState.Idle
            resetSession()
        }
    }

    private sealed interface AttemptOutcome {
        data object Authenticated : AttemptOutcome
        data class Retryable(val reason: String) : AttemptOutcome
        data class Terminal(val reason: String) : AttemptOutcome
    }

    private companion object {
        const val RECONNECT_SCAN_TIMEOUT_MS = 8_000L
        const val RECONNECT_CONNECTION_TIMEOUT_MS = 30_000L
    }
}
