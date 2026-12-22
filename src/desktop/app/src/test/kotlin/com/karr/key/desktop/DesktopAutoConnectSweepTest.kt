package com.karr.key.desktop

import androidx.compose.material3.SnackbarHostState
import com.karr.key.ble.BleScanObservation
import com.karr.key.ble.BleSessionState
import com.karr.key.ble.CompatibleKarrDevice
import com.karr.key.ble.DiscoveredDevice
import com.karr.key.core.FeatureCatalog
import com.karr.key.core.KarrTrace
import com.karr.key.core.Session
import com.karr.key.core.UserRole
import com.karr.key.desktop.data.DesktopDeviceReadStore
import com.karr.key.desktop.data.DesktopMapHistoryStore
import com.karr.key.desktop.data.FileStringCipher
import com.karr.key.desktop.transport.MockBleController
import com.karr.key.desktop.ui.DesktopAutoConnectSweep
import com.karr.key.protocol.KarrVulnerabilityStatus
import com.karr.key.protocol.RecoveredWorkflowCatalog
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Validates [DesktopAutoConnectSweep]'s connect decisions and its on-Ready drive/send/cooldown
 * sequence against [MockBleController], without a real radio or unit — the same "pending hardware
 * validation" boundary as the rest of desktop BLE.
 */
class DesktopAutoConnectSweepTest {
    private val tmp = Files.createTempDirectory("karr-sweep-test")
    private val cipher = FileStringCipher(tmp.resolve("secret.key"))
    private val operation = RecoveredWorkflowCatalog.operationById("read-state")!!
    private val allRolesSession = Session(
        displayName = "All roles",
        roles = UserRole.entries.toSet(),
        capabilities = FeatureCatalog.capabilitiesFor(UserRole.entries.toSet()),
    )

    // Holds no role at all, so any operation's RolePolicy check denies it (blockingReason != null)
    // without needing to know a specific feature's required role/capabilities.
    private val noRoleSession = Session(
        displayName = "No roles",
        roles = emptySet(),
        capabilities = emptySet(),
    )

    @After
    fun tearDown() {
        KarrTrace.enabled = false
        KarrTrace.sink = KarrTrace.Sink { _, _, _ -> }
        tmp.toFile().deleteRecursively()
    }

    private fun sweep(
        controller: MockBleController,
        vulnerabilityBadges: Map<String, KarrVulnerabilityStatus> = emptyMap(),
        now: () -> Long = System::currentTimeMillis,
        session: Session = allRolesSession,
    ) = DesktopAutoConnectSweep(
        controller = controller,
        session = session,
        deviceReadStore = DesktopDeviceReadStore(cipher, tmp.resolve("reads-${System.nanoTime()}.json")),
        mapHistoryStore = DesktopMapHistoryStore(cipher, tmp.resolve("map-${System.nanoTime()}.json")),
        vulnerabilityBadges = vulnerabilityBadges,
        snackbar = SnackbarHostState(),
        scope = CoroutineScope(Dispatchers.Unconfined),
        now = now,
    )

    private fun eligibleDevice(address: String = "AA:BB:CC:DD:EE:01") = DiscoveredDevice(
        address = address,
        name = "DR 1A2B3C4",
        rssi = -58,
        connectable = true,
        classification = CompatibleKarrDevice.classify("DR 1A2B3C4"),
    ).also { assertTrue("fixture device must be auto-connect eligible", it.confirmedConnectionEligible) }

    private fun observation(device: DiscoveredDevice) = BleScanObservation(
        device = device,
        observedUtcMillis = 0L,
        observedElapsedRealtimeMillis = 0L,
    )

    @Test
    fun connectsToEligibleNonPatchedNonCooledDownUnit() = runBlocking {
        val controller = MockBleController()
        try {
            controller.startScan()
            withTimeout(3_000) { while (controller.state.value !is BleSessionState.Scanning) delay(10) }

            sweep(controller).onScanObservation(observation(eligibleDevice()))

            withTimeout(3_000) { while (controller.state.value !is BleSessionState.Connecting) delay(10) }
            assertTrue(controller.state.value is BleSessionState.Connecting)
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun doesNotConnectWhenAddressIsWithinCooldown() = runBlocking {
        val controller = MockBleController()
        try {
            controller.startScan()
            withTimeout(3_000) { while (controller.state.value !is BleSessionState.Scanning) delay(10) }
            val device = eligibleDevice()

            val fixedNow = { 1_000_000L }
            val s = sweep(controller, now = fixedNow)
            // Simulate a sweep pass that just sent to this unit: cooldown extends into the future.
            s.seedCooldownForTest(device.address, fixedNow() + 20_000L)

            s.onScanObservation(observation(device))
            delay(200)
            assertTrue("no connect attempt should have started", controller.state.value is BleSessionState.Scanning)
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun doesNotConnectWhenUnitIsPatched() = runBlocking {
        val controller = MockBleController()
        try {
            controller.startScan()
            withTimeout(3_000) { while (controller.state.value !is BleSessionState.Scanning) delay(10) }
            val device = eligibleDevice()

            sweep(controller, vulnerabilityBadges = mapOf(device.address.uppercase() to KarrVulnerabilityStatus.PATCHED))
                .onScanObservation(observation(device))

            delay(200)
            assertTrue(controller.state.value is BleSessionState.Scanning)
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun doesNotConnectWhenNotEligibleOrNotScanning() = runBlocking {
        val controller = MockBleController()
        try {
            // Not scanning yet (Idle): even an eligible device must not trigger a connect.
            sweep(controller).onScanObservation(observation(eligibleDevice()))
            delay(200)
            assertEquals(BleSessionState.Idle, controller.state.value)

            controller.startScan()
            withTimeout(3_000) { while (controller.state.value !is BleSessionState.Scanning) delay(10) }
            val ineligible = DiscoveredDevice(
                address = "11:22:33:44:55:66",
                name = "Unrelated device",
                rssi = -80,
                connectable = true,
                classification = CompatibleKarrDevice.classify("Unrelated device"),
            )
            assertFalse(ineligible.confirmedConnectionEligible)

            sweep(controller).onScanObservation(observation(ineligible))
            delay(200)
            assertTrue(controller.state.value is BleSessionState.Scanning)
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun readyDrivesASendThenSetsCooldownAndDisconnects() = runBlocking {
        val controller = MockBleController()
        try {
            controller.startScan()
            withTimeout(3_000) { while (controller.devices.value.isEmpty()) delay(10) }
            val address = controller.devices.value.first().address
            controller.connect(address)
            withTimeout(5_000) { while (controller.state.value !is BleSessionState.Ready) delay(10) }
            val ready = controller.state.value as BleSessionState.Ready

            // MockBleController always replies ACK_OK regardless of the command sent (it fakes the
            // transport, not a real unit's READ_STATE payload), so QtResponseDecoder.decode() returns
            // null for that reply and DesktopDeviceReadStore.recordReadIfApplicable() is a no-op —
            // the read store can't be used here to confirm a send happened. Instead, capture the
            // KarrTrace line MockBleController.send() logs on KarrTrace.CMD for the exact outgoing
            // command, which proves sendAndAwait() was actually invoked with READ_STATE (not silently
            // skipped as blocked).
            val sentCommands = mutableListOf<String>()
            KarrTrace.enabled = true
            KarrTrace.sink = KarrTrace.Sink { _, tag, message ->
                if (tag == KarrTrace.CMD && message.startsWith("send ")) sentCommands += message
            }

            val s = sweep(controller)
            assertFalse(s.isCoolingDown(address))
            s.onReady(ready, operation)

            // Confirms the send actually happened (not merely skipped as blocked): the operation's
            // READ_STATE command was transmitted to the mock controller.
            assertTrue(
                "READ_STATE should have been sent for the sweep's send to count: $sentCommands",
                sentCommands.any { it.contains("READ_STATE") },
            )
            assertTrue("cooldown should be set after the send", s.isCoolingDown(address))
            // disconnect() + startScan() leaves the mock controller actively scanning again.
            withTimeout(3_000) { while (controller.state.value !is BleSessionState.Scanning) delay(10) }
            assertTrue(controller.state.value is BleSessionState.Scanning)
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun repeatedReadyEmissionsSendOnlyOnceUntilConnectionTrackingResets() = runBlocking {
        val controller = MockBleController()
        try {
            controller.startScan()
            withTimeout(3_000) { while (controller.devices.value.isEmpty()) delay(10) }
            val address = controller.devices.value.first().address
            controller.connect(address)
            withTimeout(5_000) { while (controller.state.value !is BleSessionState.Ready) delay(10) }
            val ready = controller.state.value as BleSessionState.Ready

            val sentCommands = mutableListOf<String>()
            KarrTrace.enabled = true
            KarrTrace.sink = KarrTrace.Sink { _, tag, message ->
                // "tx=" only appears in MockBleController.send()'s own trace line, not in
                // BleCommandExchange's "send X, awaiting response" line for the same call — counting
                // both would double-count a single logical send.
                if (tag == KarrTrace.CMD && message.startsWith("send ") &&
                    message.contains("READ_STATE") && message.contains("tx=")
                ) {
                    sentCommands += message
                }
            }

            val s = sweep(controller)
            // Ready is re-emitted several times per connection in the real controllers (a
            // link-diagnostic or READ_MODE heartbeat update copies it) — feed the SAME state through
            // onSessionState repeatedly, as the real collector would, rather than calling onReady
            // directly. The dedup guard must collapse these into exactly one send.
            s.onSessionState(ready, operation)
            s.onSessionState(ready, operation)
            s.onSessionState(ready, operation)
            assertEquals(
                "repeated Ready emissions within one connection must send only once",
                1,
                sentCommands.size,
            )

            // Regression test for Finding 1: simulate the send-loop LaunchedEffect restarting (its
            // key changed) while the connection is still in Ready — a fresh collector resets
            // connection tracking, so the replayed Ready must be re-handled (and re-sent), not
            // silently dropped and left stranded connected.
            s.resetConnectionTracking()
            s.onSessionState(ready, operation)
            assertEquals(
                "resetConnectionTracking should let a restarted collector re-handle Ready and send again",
                2,
                sentCommands.size,
            )
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun errorWithPendingAddressSetsCooldownAndRescans() = runBlocking {
        val controller = MockBleController()
        try {
            val address = "AA:BB:CC:DD:EE:01"
            val s = sweep(controller)
            // Connecting records the address as pending, same as the real controllers.
            s.onSessionState(BleSessionState.Connecting(address), operation)
            assertFalse(s.isCoolingDown(address))

            controller.emitErrorForTest("boom")
            s.onSessionState(controller.state.value, operation)

            assertTrue(
                "cooldown should be set on the pending address after an Error",
                s.isCoolingDown(address),
            )
            assertTrue(
                "controller should resume scanning after an Error with a pending address",
                controller.state.value is BleSessionState.Scanning,
            )
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun patchedUnitDetectedSetsCooldownAndRescans() = runBlocking {
        val controller = MockBleController()
        try {
            val address = "AA:BB:CC:DD:EE:01"
            val s = sweep(controller)
            assertFalse(s.isCoolingDown(address))

            controller.emitPatchedUnitDetectedForTest(address)
            s.onSessionState(controller.state.value, operation)

            assertTrue(
                "cooldown should be set on the patched unit's address",
                s.isCoolingDown(address),
            )
            assertTrue(
                "controller should resume scanning after a patched-unit detection",
                controller.state.value is BleSessionState.Scanning,
            )
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun idleWhileMidConnectSetsCooldownAndRescans() = runBlocking {
        val controller = MockBleController()
        try {
            val address = "AA:BB:CC:DD:EE:01"
            val s = sweep(controller)
            s.onSessionState(BleSessionState.Connecting(address), operation)
            assertFalse(s.isCoolingDown(address))

            // A non-patched disconnect reported while mid-connect (after Connecting, before Ready) —
            // Finding 4: WindowsBleController.onDisconnected reports this as Idle, which must not
            // leave scanning stopped.
            controller.disconnect()
            s.onSessionState(controller.state.value, operation)

            assertTrue(
                "a disconnect while mid-connect should cool the pending address down",
                s.isCoolingDown(address),
            )
            assertTrue(
                "the sweep should resume scanning after a mid-connect drop",
                controller.state.value is BleSessionState.Scanning,
            )
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun idleAfterOnReadyDisconnectDoesNotDoubleRescan() = runBlocking {
        val controller = MockBleController()
        try {
            controller.startScan()
            withTimeout(3_000) { while (controller.devices.value.isEmpty()) delay(10) }
            val address = controller.devices.value.first().address
            controller.connect(address)
            withTimeout(5_000) { while (controller.state.value !is BleSessionState.Ready) delay(10) }
            val ready = controller.state.value as BleSessionState.Ready

            val s = sweep(controller)
            // onReady nulls pendingAddress itself before disconnecting, so the Idle emission that
            // follows its own disconnect() call must NOT be mistaken for a mid-connect drop.
            s.onSessionState(ready, operation)

            val scanCalls = mutableListOf<String>()
            KarrTrace.enabled = true
            KarrTrace.sink = KarrTrace.Sink { _, tag, message ->
                if (tag == KarrTrace.SWEEP && message == "manual scan started (mock)") scanCalls += message
            }

            s.onSessionState(BleSessionState.Idle, operation)
            delay(200)

            assertTrue(
                "an Idle after onReady's own disconnect should not re-trigger startScan",
                scanCalls.isEmpty(),
            )
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun blockedOperationReachingReadyStillCoolsDownAndRescansButDoesNotSend() = runBlocking {
        val controller = MockBleController()
        try {
            controller.startScan()
            withTimeout(3_000) { while (controller.devices.value.isEmpty()) delay(10) }
            val address = controller.devices.value.first().address
            controller.connect(address)
            withTimeout(5_000) { while (controller.state.value !is BleSessionState.Ready) delay(10) }
            val ready = controller.state.value as BleSessionState.Ready

            val sentCommands = mutableListOf<String>()
            KarrTrace.enabled = true
            KarrTrace.sink = KarrTrace.Sink { _, tag, message ->
                if (tag == KarrTrace.CMD && message.startsWith("send ")) sentCommands += message
            }

            // noRoleSession holds no role at all, so RolePolicy denies the operation — blockingReason
            // != null — before any command would be sent.
            val s = sweep(controller, session = noRoleSession)
            assertFalse(s.isCoolingDown(address))
            s.onSessionState(ready, operation)

            assertTrue("a blocked operation must not send a command", sentCommands.isEmpty())
            assertTrue(
                "cooldown should still be set even though the send was blocked",
                s.isCoolingDown(address),
            )
            withTimeout(3_000) { while (controller.state.value !is BleSessionState.Scanning) delay(10) }
            assertTrue(controller.state.value is BleSessionState.Scanning)
        } finally {
            controller.shutdown()
        }
    }
}
