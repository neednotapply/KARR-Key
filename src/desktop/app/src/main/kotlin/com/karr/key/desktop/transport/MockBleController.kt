package com.karr.key.desktop.transport

import com.karr.key.ble.BleController
import com.karr.key.ble.BleLinkDiagnostics
import com.karr.key.ble.BlePhy
import com.karr.key.ble.BleScanObservation
import com.karr.key.ble.BleSessionState
import com.karr.key.ble.CompatibleKarrDevice
import com.karr.key.ble.DiscoveredDevice
import com.karr.key.ble.withReadModeObservation
import com.karr.key.core.KarrTrace
import com.karr.key.protocol.KarrDeviceMode
import com.karr.key.protocol.KarrUnitModel
import com.karr.key.protocol.PacketParseResult
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtProtocolCodec
import com.karr.key.protocol.QtSecurityState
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

/**
 * A simulated [BleController] for desktop development without a radio or a real
 * KARR unit. It walks the same session state machine the Android controller and
 * the Windows-native controller drive — scan, connect, UART, the legacy auth
 * exchange, then Ready — and emits the same [KarrTrace] channels, so the
 * Terminal shows an authentic-looking live session and every UI screen can be
 * exercised end to end. No real key material or crypto is involved; the mock is
 * both the transport and the fake unit.
 */
class MockBleController(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val unitModel: KarrUnitModel = KarrUnitModel.DR1_CAN,
    private val unitMode: KarrDeviceMode = KarrDeviceMode.USER,
) : BleController {

    private val fakeUnit = DiscoveredDevice(
        address = MOCK_ADDRESS,
        name = MOCK_NAME,
        rssi = -58,
        connectable = true,
        classification = CompatibleKarrDevice.classify(MOCK_NAME),
    )

    private val _state = MutableStateFlow<BleSessionState>(BleSessionState.Idle)
    override val state: StateFlow<BleSessionState> = _state.asStateFlow()

    private val _devices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    override val devices: StateFlow<List<DiscoveredDevice>> = _devices.asStateFlow()

    private val _scanObservations = MutableSharedFlow<BleScanObservation>(extraBufferCapacity = 16)
    override val scanObservations: SharedFlow<BleScanObservation> = _scanObservations.asSharedFlow()

    private val _notifications = MutableSharedFlow<ByteArray>(extraBufferCapacity = 16)
    override val notifications: SharedFlow<ByteArray> = _notifications.asSharedFlow()
    override val commandMutex: Mutex = Mutex()

    private var scanJob: Job? = null
    private var connectJob: Job? = null
    private var eventJob: Job? = null

    // The mock unit's current security state, flipped by the simulated Arm / Disarm events and
    // reported by the READ_MODE reply, so the live-status poll shows armed go live in the demo.
    @Volatile
    private var mockArmed: QtSecurityState = QtSecurityState.DISARMED

    override fun startScan(): Result<Unit> {
        KarrTrace.log(KarrTrace.SWEEP) { "manual scan started (mock)" }
        _state.value = BleSessionState.Scanning
        scanJob?.cancel()
        scanJob = scope.launch {
            delay(500)
            _devices.value = listOf(fakeUnit)
            val now = System.currentTimeMillis()
            _scanObservations.emit(
                BleScanObservation(
                    device = fakeUnit,
                    observedUtcMillis = now,
                    observedElapsedRealtimeMillis = System.nanoTime() / 1_000_000,
                ),
            )
            KarrTrace.log(KarrTrace.SWEEP) {
                "candidate ${fakeUnit.name} rssi=${fakeUnit.rssi} " +
                    fakeUnit.classification.tier.name
            }
        }
        return Result.success(Unit)
    }

    override fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        if (_state.value is BleSessionState.Scanning) {
            _state.value = BleSessionState.Idle
        }
        KarrTrace.log(KarrTrace.SWEEP) { "scan stopped (mock)" }
    }

    override fun connect(address: String): Result<Unit> {
        val target = _devices.value.firstOrNull { it.address == address } ?: fakeUnit
        KarrTrace.log(KarrTrace.BLE) { "connect ${target.name} ($address)" }
        connectJob?.cancel()
        eventJob?.cancel()
        mockArmed = QtSecurityState.DISARMED
        connectJob = scope.launch {
            _state.value = BleSessionState.Connecting(address)
            delay(400)
            KarrTrace.log(KarrTrace.BLE) { "GATT connected; discovering UART service" }
            _state.value = BleSessionState.DiscoveringUart(address)
            delay(400)
            KarrTrace.log(KarrTrace.BLE) { "UART subscribed" }
            _state.value = BleSessionState.UartSubscribed(address, target.name)
            delay(300)
            KarrTrace.log(KarrTrace.AUTH) { "REQUEST_AUTH challenge received (8 bytes)" }
            _state.value = BleSessionState.AuthenticationRequired(address, target.name, 8)
            delay(300)
            KarrTrace.log(KarrTrace.AUTH) { "READ_MODE, selecting provisioned material, PROVIDE_AUTH" }
            _state.value = BleSessionState.Authenticating(address, target.name, "PROVIDE_AUTH")
            delay(500)
            KarrTrace.log(KarrTrace.AUTH) { "AUTH_SUCCESS" }
            KarrTrace.log(KarrTrace.BLE) {
                "ready model=${unitModel.displayName} mode=${unitMode.displayName}"
            }
            _state.value = BleSessionState.Ready(
                address = address,
                name = target.name,
                unitModel = unitModel,
                unitMode = unitMode,
                linkDiagnostics = BleLinkDiagnostics(
                    transmitPhy = BlePhy.LE_1M,
                    receivePhy = BlePhy.LE_1M,
                ),
                armed = QtSecurityState.DISARMED,
                unitVersion = MOCK_UNIT_VERSION,
            )
            startVehicleEventSimulation()
        }
        return Result.success(Unit)
    }

    override fun disconnect() {
        connectJob?.cancel()
        connectJob = null
        eventJob?.cancel()
        eventJob = null
        KarrTrace.log(KarrTrace.BLE) { "disconnect (mock)" }
        _state.value = BleSessionState.Idle
    }

    /**
     * Streams a rotating set of sample VEHICLE_EVENT pushes, plus one REMOTE_LEARNT push, once the
     * session is Ready, so the dashboard's "Recent unit events" feed is populated in a mock
     * session with no real unit to generate them. Dev-only: this controller runs only under
     * KARR_BLE=mock. Each emission is a genuine protocol frame the shared decoder understands, not
     * a bespoke UI shortcut.
     */
    private fun startVehicleEventSimulation() {
        eventJob?.cancel()
        eventJob = scope.launch {
            delay(FIRST_EVENT_DELAY_MILLIS)
            val pushes = SAMPLE_EVENT_PAYLOADS.map { QtCommand.VEHICLE_EVENT to it } +
                (QtCommand.REMOTE_LEARNT to SAMPLE_REMOTE_LEARNT_PAYLOAD)
            var index = 0
            while (true) {
                val (command, payload) = pushes[index % pushes.size]
                // Keep the mock's security state in step with the simulated Arm / Disarm events, so a
                // later READ_MODE reply (and the live-status poll) reflects it.
                if (command == QtCommand.VEHICLE_EVENT) {
                    when (payload.firstOrNull()?.toInt()) {
                        ARM_EVENT_SOURCE -> mockArmed = QtSecurityState.ARMED
                        DISARM_EVENT_SOURCE -> mockArmed = QtSecurityState.DISARMED
                    }
                }
                _notifications.emit(QtProtocolCodec.generateOriginal(command, payload))
                KarrTrace.log(KarrTrace.CMD) { "rx ${command.name} sample (mock)" }
                index++
                delay(EVENT_INTERVAL_MILLIS)
            }
        }
    }

    override fun setReconnectAllowed(allowed: Boolean) {
        KarrTrace.log(KarrTrace.POLICY) { "reconnect allowed=$allowed (mock)" }
    }

    override fun retryReconnect(): Result<Unit> = Result.success(Unit)

    override suspend fun send(packet: ByteArray): Result<Unit> {
        val parsed = QtProtocolCodec.parse(packet) as? PacketParseResult.Success
        val command = parsed?.packet?.command
        KarrTrace.log(KarrTrace.CMD) {
            "send ${command?.name ?: "raw"} tx=${KarrTrace.describeOutgoing(packet)}"
        }
        // Mimic a unit reply so command exchanges resolve. A real response schema per command is
        // layered in as command screens are ported. READ_MODE gets a proper mode reply so the
        // live-status poll's armed / mode refresh works in the demo; every other command still gets
        // a generic ACK_OK.
        scope.launch {
            delay(120)
            if (command == QtCommand.READ_MODE) {
                val reply = QtProtocolCodec.generateOriginal(QtCommand.READ_MODE, readModeReplyPayload())
                _notifications.emit(reply)
                // The real controllers fold every READ_MODE reply into the session state; mirror that
                // here (the mock is both transport and unit) so the poll's re-read updates the card.
                (QtProtocolCodec.parse(reply) as? PacketParseResult.Success)?.let {
                    _state.value = _state.value.withReadModeObservation(it.packet)
                }
                KarrTrace.log(KarrTrace.CMD) { "rx READ_MODE (mock)" }
            } else {
                _notifications.emit(QtProtocolCodec.generateOriginal(QtCommand.ACK_OK))
                KarrTrace.log(KarrTrace.CMD) { "rx ACK_OK (mock)" }
            }
        }
        return Result.success(Unit)
    }

    /**
     * The mock's READ_MODE response payload in the recovered layout the decoder reads: a status byte
     * (device mode, with the high bit set when armed), the unit-model type byte, then the version.
     */
    private fun readModeReplyPayload(): ByteArray {
        val armedBit = if (mockArmed == QtSecurityState.ARMED) 0x80 else 0x00
        return byteArrayOf(
            (unitMode.code or armedBit).toByte(),
            unitModel.code.toByte(),
            MOCK_UNIT_VERSION.toByte(),
        )
    }

    override fun shutdown() {
        scope.cancel()
    }

    /**
     * Test-only hook: forces an immediate [BleSessionState.Error], as if the in-flight connect
     * attempt failed before reaching Ready. There is no simulated failure path through [connect]
     * itself (the mock always succeeds), so tests that need to exercise the sweep's `Error` branch
     * drive it directly via this method instead.
     */
    internal fun emitErrorForTest(message: String) {
        connectJob?.cancel()
        connectJob = null
        _state.value = BleSessionState.Error(message)
    }

    /**
     * Test-only hook: forces an immediate [BleSessionState.PatchedUnitDetected], as if the unit
     * refused the legacy handshake. Mirrors [emitErrorForTest] — the mock has no real patched-unit
     * signature to trigger this organically.
     */
    internal fun emitPatchedUnitDetectedForTest(address: String, name: String? = MOCK_NAME) {
        connectJob?.cancel()
        connectJob = null
        _state.value = BleSessionState.PatchedUnitDetected(
            address = address,
            name = name,
            evidence = "forced for test",
        )
    }

    internal companion object {
        const val MOCK_ADDRESS = "AA:BB:CC:DD:EE:01"
        const val MOCK_NAME = "DR 1A2B3C4"
        const val MOCK_UNIT_VERSION = 1

        // EnumQTInputs source bytes of the Arm / Disarm samples in SAMPLE_EVENT_PAYLOADS, used to
        // keep the mock's reported security state in step with the simulated events.
        private const val ARM_EVENT_SOURCE = 0x04
        private const val DISARM_EVENT_SOURCE = 0x02

        private const val FIRST_EVENT_DELAY_MILLIS = 2_000L
        private const val EVENT_INTERVAL_MILLIS = 5_000L

        /**
         * Sample VEHICLE_EVENT payloads the mock cycles through: an EnumQTInputs source byte plus
         * per-source detail, matching the recovered HandleVehicleEvents layout. A plausible drive
         * sequence — ignition on, a door opens and closes, a bump, arm, ignition off, disarm.
         */
        internal val SAMPLE_EVENT_PAYLOADS: List<ByteArray> = listOf(
            byteArrayOf(0x00, 0x01),       // Ignition: On
            byteArrayOf(0x01, 0x01, 0x00), // Front left door: Open
            byteArrayOf(0x01, 0x00, 0x00), // Front left door: Closed
            byteArrayOf(0x07, 0x02),       // Bump: Full trigger
            byteArrayOf(0x04),             // Arm
            byteArrayOf(0x00, 0x00),       // Ignition: Off
            byteArrayOf(0x02),             // Disarm
        )

        /** Arbitrary placeholder bytes: the real REMOTE_LEARNT payload layout is not established. */
        private val SAMPLE_REMOTE_LEARNT_PAYLOAD = byteArrayOf(0x01, 0x02, 0x03, 0x04)
    }
}
