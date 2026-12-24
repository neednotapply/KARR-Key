package com.karr.key.desktop

import com.karr.key.ble.BleSessionState
import com.karr.key.ble.DisconnectSignal
import com.karr.key.ble.disconnectByUser
import com.karr.key.ble.ReconnectPolicy
import com.karr.key.data.EncryptedDeviceKeyStore
import com.karr.key.desktop.data.FileSecureValueStore
import com.karr.key.desktop.data.FileStringCipher
import com.karr.key.desktop.transport.RawBleEvent
import com.karr.key.desktop.transport.RawBleTransport
import com.karr.key.desktop.transport.WindowsBleController
import com.karr.key.protocol.DeviceKeyPurpose
import com.karr.key.protocol.LegacyDeviceAuthenticator
import com.karr.key.protocol.PacketParseResult
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtProtocolCodec
import java.nio.file.Files
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies the WindowsBleController's KARR session orchestration — classification
 * and the legacy REQUEST_AUTH -> READ_MODE -> PROVIDE_AUTH -> AUTH_SUCCESS
 * handshake — against a scripted fake transport, so the logic is validated without
 * a radio or the native helper. (Real-hardware validation of the WinRT helper
 * itself remains separate.)
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WindowsBleControllerTest {
    private class FakeRawTransport : RawBleTransport {
        private val _events = MutableSharedFlow<RawBleEvent>(replay = 64, extraBufferCapacity = 64)
        override val events: SharedFlow<RawBleEvent> = _events
        val written = mutableListOf<ByteArray>()
        val connects = mutableListOf<String>()
        var startScans = 0
        var stopScans = 0
        var disconnects = 0
        // False models a link that never came up, for which the helper reports nothing.
        var echoTeardown = true
        fun push(event: RawBleEvent) { _events.tryEmit(event) }
        override fun startScan(): Result<Unit> {
            startScans++
            return Result.success(Unit)
        }
        override fun stopScan() { stopScans++ }
        override fun connect(address: String): Result<Unit> {
            connects.add(address)
            return Result.success(Unit)
        }
        override fun disconnect() {
            disconnects++
            echo()
        }
        override suspend fun write(bytes: ByteArray): Result<Unit> {
            synchronized(written) { written.add(bytes.copyOf()) }
            return Result.success(Unit)
        }
        override fun shutdown() { echo() }
        private fun echo() {
            if (echoTeardown) push(RawBleEvent.Disconnected(status = 0))
        }
        fun lastCommand(command: QtCommand): Boolean = synchronized(written) {
            written.any { (QtProtocolCodec.parse(it) as? PacketParseResult.Success)?.packet?.command == command }
        }
    }

    @Test
    fun handshakeReachesReady() {
        val tmp = Files.createTempDirectory("winble-test")
        val cipher = FileStringCipher(tmp.resolve("secret.key"))
        val secure = FileSecureValueStore(cipher, tmp.resolve("sv.json"))
        val keys = EncryptedDeviceKeyStore(secure)
        keys.provision(DeviceKeyPurpose.CUSTOMER, ByteArray(16) { it.toByte() })
        val authenticator = LegacyDeviceAuthenticator(keys)

        val transport = FakeRawTransport()
        val controller = WindowsBleController(authenticator, transport)
        try {
            controller.startScan()
            transport.push(
                RawBleEvent.ScanResult(
                    address = "AA:BB:CC:DD:EE:01",
                    name = "DR 1A2B3C4",
                    rssi = -55,
                    connectable = true,
                ),
            )
            runBlocking {
                withTimeout(2_000) { while (controller.devices.value.isEmpty()) delay(10) }
                assertTrue(controller.devices.value.first().classification.isCandidate)

                controller.connect("AA:BB:CC:DD:EE:01")
                transport.push(RawBleEvent.Connected("AA:BB:CC:DD:EE:01"))
                transport.push(RawBleEvent.UartReady)
                withTimeout(2_000) {
                    while (controller.state.value !is BleSessionState.UartSubscribed) delay(10)
                }

                // Unit issues the 8-byte legacy challenge.
                transport.push(
                    RawBleEvent.Notification(
                        QtProtocolCodec.generateOriginal(QtCommand.REQUEST_AUTH, ByteArray(8)),
                    ),
                )
                withTimeout(2_000) { while (!transport.lastCommand(QtCommand.READ_MODE)) delay(10) }

                // Unit answers READ_MODE with mode=USER(2), type=DR1_CAN(4).
                transport.push(
                    RawBleEvent.Notification(
                        QtProtocolCodec.generateOriginal(QtCommand.READ_MODE, byteArrayOf(2, 4)),
                    ),
                )
                withTimeout(2_000) { while (!transport.lastCommand(QtCommand.PROVIDE_AUTH)) delay(10) }

                // Unit accepts the challenge response.
                transport.push(
                    RawBleEvent.Notification(QtProtocolCodec.generateOriginal(QtCommand.AUTH_SUCCESS)),
                )
                withTimeout(2_000) { while (controller.state.value !is BleSessionState.Ready) delay(10) }
            }

            val ready = controller.state.value as BleSessionState.Ready
            assertEquals("DR1 CAN", ready.unitModel?.displayName)
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun patchedUnitDetectedWhenNoLegacyChallenge() {
        val tmp = Files.createTempDirectory("winble-test2")
        val cipher = FileStringCipher(tmp.resolve("secret.key"))
        val keys = EncryptedDeviceKeyStore(FileSecureValueStore(cipher, tmp.resolve("sv.json")))
        val transport = FakeRawTransport()
        val controller = WindowsBleController(LegacyDeviceAuthenticator(keys), transport)
        try {
            controller.connect("AA:BB:CC:DD:EE:02")
            transport.push(RawBleEvent.Connected("AA:BB:CC:DD:EE:02"))
            transport.push(RawBleEvent.UartReady)
            runBlocking {
                withTimeout(2_000) {
                    while (controller.state.value !is BleSessionState.UartSubscribed) delay(10)
                }
                // Link drops before any legacy challenge -> patched signature.
                transport.push(RawBleEvent.Disconnected(status = 19))
                withTimeout(2_000) {
                    while (controller.state.value !is BleSessionState.PatchedUnitDetected) delay(10)
                }
            }
            assertTrue(controller.state.value is BleSessionState.PatchedUnitDetected)
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun authenticatedDropStartsReconnectCycle() = reconnectTest {
        authenticate()
        drop()

        val state = controller.state.value as BleSessionState.Reconnecting
        assertEquals(SERIAL, state.serial)
        assertEquals(1, state.attempt)
        assertEquals(ReconnectPolicy.maxAttempts, state.maxAttempts)
        // Nothing touches the radio until the first backoff delay has elapsed.
        advance(ReconnectPolicy.retryDelaysMillis.first() - 1)
        assertEquals(0, transport.startScans)
        advance(1)
        assertEquals(1, transport.startScans)
    }

    @Test
    fun matchingScanResultAndHandshakeReturnToReady() = reconnectTest {
        authenticate()
        drop()
        advance(1_000)

        push(scanResult("AA:BB:CC:DD:EE:99", "DR 9999999"))
        assertEquals(1, transport.connects.size)
        push(scanResult(NEW_ADDRESS, SERIAL))
        assertEquals(listOf(ADDRESS, NEW_ADDRESS), transport.connects)
        assertEquals(1, transport.stopScans)

        // The attempt keeps showing Reconnecting through the whole handshake.
        handshake(NEW_ADDRESS) { assertTrue(controller.state.value is BleSessionState.Reconnecting) }
        assertEquals(NEW_ADDRESS, (controller.state.value as BleSessionState.Ready).address)

        advanceToIdle()
        assertTrue(controller.state.value is BleSessionState.Ready)
        assertEquals(1, transport.startScans)
        assertTrue(controller.retryReconnect().isFailure)

        // A second drop of the reconnected link reconnects again.
        drop()
        assertTrue(controller.state.value is BleSessionState.Reconnecting)
    }

    @Test
    fun exhaustedAttemptsEndInReconnectFailedAndCanBeRetried() = reconnectTest {
        authenticate()
        drop()
        advanceToIdle()

        val failed = controller.state.value as BleSessionState.ReconnectFailed
        assertEquals(SERIAL, failed.serial)
        assertEquals(ReconnectPolicy.maxAttempts, failed.attempts)
        assertEquals(ReconnectPolicy.maxAttempts, transport.startScans)
        assertEquals(1, transport.connects.size)

        // A late disconnect or error must neither clear the failure nor restart the cycle.
        push(RawBleEvent.Disconnected(status = 0))
        push(RawBleEvent.Failure("late"))
        advanceToIdle()
        assertEquals(failed, controller.state.value)

        assertTrue(controller.retryReconnect().isSuccess)
        assertEquals(1, (controller.state.value as BleSessionState.Reconnecting).attempt)
        assertTrue(controller.retryReconnect().isFailure)
    }

    @Test
    fun failedAndTimedOutConnectionsMoveToTheNextAttempt() = reconnectTest {
        authenticate()
        drop()
        advance(1_000)
        push(scanResult(ADDRESS, SERIAL))
        push(RawBleEvent.Failure("connect failed"))
        assertEquals(2, (controller.state.value as BleSessionState.Reconnecting).attempt)
        assertEquals(1, transport.disconnects)

        advance(2_000)
        push(scanResult(ADDRESS, SERIAL))
        advance(30_000)
        assertEquals(3, (controller.state.value as BleSessionState.Reconnecting).attempt)
        assertEquals(2, transport.disconnects)

        advance(5_000)
        push(scanResult(ADDRESS, SERIAL))
        push(RawBleEvent.Connected(ADDRESS))
        push(RawBleEvent.UartReady)
        push(RawBleEvent.Disconnected(status = 19))
        // A pre-challenge drop during reconnect is not a patched-unit verdict.
        assertEquals(4, (controller.state.value as BleSessionState.Reconnecting).attempt)
    }

    @Test
    fun userConnectCancelsReconnect() = reconnectTest {
        authenticate()
        drop()
        advance(1_000)
        push(scanResult(ADDRESS, SERIAL))

        push(scanResult(NEW_ADDRESS, "DR 9999999")) // the handshake needs its serial

        controller.connect(NEW_ADDRESS)
        assertEquals(1, transport.disconnects)
        advanceToIdle() // delivers the teardown echo
        assertEquals(BleSessionState.Connecting(NEW_ADDRESS), controller.state.value)
        assertEquals(listOf(ADDRESS, ADDRESS, NEW_ADDRESS), transport.connects)
        assertEquals(1, transport.startScans)
        assertTrue(controller.retryReconnect().isFailure)

        handshake(NEW_ADDRESS)
        assertEquals(NEW_ADDRESS, (controller.state.value as BleSessionState.Ready).address)
    }

    @Test
    fun teardownEchoMidHandshakeDoesNotIdleTheUsersConnect() = reconnectTest {
        authenticate()
        drop()
        advance(1_000)
        push(scanResult(ADDRESS, SERIAL))
        push(RawBleEvent.Connected(ADDRESS))
        push(RawBleEvent.UartReady)

        controller.connect(NEW_ADDRESS)
        runCurrent()
        assertEquals(BleSessionState.Connecting(NEW_ADDRESS), controller.state.value)
        push(RawBleEvent.Connected(NEW_ADDRESS))
        assertEquals(BleSessionState.DiscoveringUart(NEW_ADDRESS), controller.state.value)

        // Only the one echo is ignored: a real failure of the new link still surfaces.
        drop()
        assertEquals(BleSessionState.Idle, controller.state.value)
    }

    @Test
    fun teardownWithoutEchoDoesNotSwallowALaterAuthenticatedDrop() = reconnectTest {
        authenticate()
        drop()
        advance(1_000)
        push(scanResult(ADDRESS, SERIAL))

        transport.echoTeardown = false
        controller.connect(ADDRESS)
        handshake(ADDRESS)
        drop()
        assertTrue(controller.state.value is BleSessionState.Reconnecting)
    }

    @Test
    fun userStopScanCancelsReconnect() = reconnectTest {
        authenticate()
        drop()
        advance(1_000)
        push(scanResult(ADDRESS, SERIAL))

        controller.stopScan()
        advanceToIdle()
        assertEquals(BleSessionState.Idle, controller.state.value)
        assertEquals(1, transport.disconnects)
        assertEquals(1, transport.startScans)
        assertTrue(controller.retryReconnect().isFailure)
    }

    @Test
    fun userStartScanCancelsReconnect() = reconnectTest {
        authenticate()
        drop()
        advance(1_000)

        controller.startScan()
        assertEquals(1, transport.stopScans)
        push(scanResult(ADDRESS, SERIAL))
        assertEquals(BleSessionState.Scanning, controller.state.value)
        advanceToIdle()
        assertEquals(BleSessionState.Scanning, controller.state.value)
        assertEquals(1, transport.connects.size)
        assertTrue(controller.retryReconnect().isFailure)
    }

    @Test
    fun userStartScanWhileConnectingSurvivesTheTeardownEcho() = reconnectTest {
        authenticate()
        drop()
        advance(1_000)
        push(scanResult(ADDRESS, SERIAL))

        controller.startScan()
        advanceToIdle()
        assertEquals(1, transport.disconnects)
        assertEquals(BleSessionState.Scanning, controller.state.value)
        assertEquals(2, transport.connects.size)
    }

    @Test
    fun lateProgressFromTheTornDownLinkIsNotShown() = reconnectTest {
        authenticate()
        drop()
        advance(1_000)
        push(scanResult(ADDRESS, SERIAL))

        // The helper finishes an in-flight connect before it handles the disconnect.
        transport.echoTeardown = false
        controller.startScan()
        push(RawBleEvent.Connected(ADDRESS))
        push(RawBleEvent.UartReady)
        assertEquals(BleSessionState.Scanning, controller.state.value)
        push(RawBleEvent.Disconnected(status = 0))
        assertEquals(BleSessionState.Scanning, controller.state.value)
    }

    @Test
    fun userDisconnectCancelsReconnect() = reconnectTest {
        authenticate()
        drop()

        controller.disconnect()
        advanceToIdle()
        assertEquals(BleSessionState.Idle, controller.state.value)
        assertEquals(0, transport.startScans)
        assertTrue(controller.retryReconnect().isFailure)
    }

    @Test
    fun aDropAnsweringTheUsersDisconnectDoesNotReconnect() = reconnectTest {
        authenticate()
        val states = mutableListOf<BleSessionState>()
        val collecting = launch(UnconfinedTestDispatcher(test.testScheduler)) { controller.state.collect { states += it } }

        val signal = async { controller.disconnectByUser() }
        runCurrent()
        assertTrue(transport.lastCommand(QtCommand.DISCONNECT_BT))
        // The unit drops the link while the signal is still waiting, before disconnect() runs.
        assertEquals(0, transport.disconnects)
        drop()
        advanceToIdle()

        assertTrue(signal.isCompleted)
        assertEquals(DisconnectSignal.SENT, signal.getCompleted())
        assertEquals(BleSessionState.Idle, controller.state.value)
        assertTrue(states.none { it is BleSessionState.Reconnecting })
        assertEquals(0, transport.startScans)
        assertTrue(controller.retryReconnect().isFailure)
        collecting.cancel()
    }

    @Test
    fun onlyDropsInsideTheUserDisconnectWindowSkipReconnect() = reconnectTest {
        authenticate()
        controller.beginUserDisconnect()
        drop()
        assertEquals(BleSessionState.Idle, controller.state.value)
        controller.disconnect()
        controller.endUserDisconnect()
        advanceToIdle()
        assertEquals(0, transport.startScans)

        authenticate()
        drop()
        assertTrue(controller.state.value is BleSessionState.Reconnecting)
    }

    @Test
    fun disallowingPausesAndReallowingResumes() = reconnectTest {
        authenticate()
        drop()
        advance(1_000)

        controller.setReconnectAllowed(false)
        assertEquals(1, transport.stopScans)
        advanceToIdle()
        assertTrue(controller.state.value is BleSessionState.Reconnecting)
        assertEquals(1, transport.startScans)

        controller.setReconnectAllowed(true)
        advance(1_000)
        assertEquals(2, transport.startScans)
    }

    @Test
    fun noReconnectWhenNotAllowed() = reconnectTest(allowed = false) {
        authenticate()
        drop()
        advanceToIdle()
        assertEquals(BleSessionState.Idle, controller.state.value)
        assertEquals(0, transport.startScans)
    }

    @Test
    fun noReconnectWhenDropWasNeverAuthenticated() = reconnectTest {
        push(scanResult(ADDRESS, SERIAL))
        controller.connect(ADDRESS)
        push(RawBleEvent.Connected(ADDRESS))
        drop()
        assertEquals(BleSessionState.Idle, controller.state.value)

        controller.connect(ADDRESS)
        push(RawBleEvent.Connected(ADDRESS))
        push(RawBleEvent.UartReady)
        drop()
        assertTrue(controller.state.value is BleSessionState.PatchedUnitDetected)
        advanceToIdle()
        assertEquals(0, transport.startScans)
    }

    private class Harness(
        val test: TestScope,
        val transport: FakeRawTransport,
        val controller: WindowsBleController,
    ) {
        fun push(event: RawBleEvent) {
            transport.push(event)
            test.runCurrent()
        }

        fun advance(millis: Long) {
            test.advanceTimeBy(millis)
            test.runCurrent()
        }

        fun advanceToIdle() = test.advanceUntilIdle()

        fun runCurrent() = test.runCurrent()

        fun launch(context: CoroutineContext, block: suspend () -> Unit) =
            test.launch(context) { block() }

        fun <T> async(block: suspend () -> T) = test.async { block() }

        fun drop() = push(RawBleEvent.Disconnected(status = 8))

        fun scanResult(address: String, name: String) =
            RawBleEvent.ScanResult(address = address, name = name, rssi = -55, connectable = true)

        fun authenticate() {
            push(scanResult(ADDRESS, SERIAL))
            controller.connect(ADDRESS)
            handshake(ADDRESS)
            assertTrue(controller.state.value is BleSessionState.Ready)
        }

        fun handshake(address: String, beforeSuccess: () -> Unit = {}) {
            push(RawBleEvent.Connected(address))
            push(RawBleEvent.UartReady)
            fun notify(command: QtCommand, payload: ByteArray = ByteArray(0)) = push(
                RawBleEvent.Notification(QtProtocolCodec.generateOriginal(command, payload)),
            )
            notify(QtCommand.REQUEST_AUTH, ByteArray(8))
            notify(QtCommand.READ_MODE, byteArrayOf(2, 4))
            beforeSuccess()
            notify(QtCommand.AUTH_SUCCESS)
        }
    }

    private fun reconnectTest(allowed: Boolean = true, block: Harness.() -> Unit) = runTest {
        val tmp = Files.createTempDirectory("winble-reconnect")
        val keys = EncryptedDeviceKeyStore(
            FileSecureValueStore(FileStringCipher(tmp.resolve("secret.key")), tmp.resolve("sv.json")),
        )
        keys.provision(DeviceKeyPurpose.CUSTOMER, ByteArray(16) { it.toByte() })
        val transport = FakeRawTransport()
        val controller = WindowsBleController(
            LegacyDeviceAuthenticator(keys),
            transport,
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
        )
        try {
            controller.setReconnectAllowed(allowed)
            runCurrent()
            Harness(this, transport, controller).block()
        } finally {
            controller.shutdown()
        }
    }

    private companion object {
        const val ADDRESS = "AA:BB:CC:DD:EE:01"
        const val NEW_ADDRESS = "AA:BB:CC:DD:EE:02"
        const val SERIAL = "DR 1A2B3C4"
    }
}
