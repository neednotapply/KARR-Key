package com.karr.key.ble

import com.karr.key.protocol.KarrDeviceMode
import com.karr.key.protocol.PacketParseResult
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtProtocolCodec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BleCommandExchangeTest {
    @Test
    fun subscribesBeforeWriteAndAcceptsMatchingResponse() = runTest {
        // Rendezvous (no buffer) on purpose: if sendAndAwait wrote before subscribing, this
        // synchronous emit would be dropped and the exchange would time out. The buffered default
        // used by the other tests would mask that ordering regression, so this one opts into
        // rendezvous to keep proving the subscribe-before-write contract.
        val controller = FakeBleController(notificationBufferCapacity = 0) { _, notifications ->
            notifications.emit(
                QtProtocolCodec.generateOriginal(
                    QtCommand.VEHICLE_CONTROL,
                    byteArrayOf(2),
                ),
            )
            Result.success(Unit)
        }
        val exchange = BleCommandExchange(controller)

        val result = exchange.sendAndAwait(
            packet = QtProtocolCodec.generateOriginal(
                QtCommand.VEHICLE_CONTROL,
                byteArrayOf(2),
            ),
            expectedCommand = QtCommand.VEHICLE_CONTROL,
            timeoutMillis = 100,
        )

        assertTrue(result is BleCommandExchangeResult.Acknowledged)
        assertEquals(1, controller.sentPackets.size)
        assertEquals(
            QtCommand.VEHICLE_CONTROL,
            (result as BleCommandExchangeResult.Acknowledged).response.command,
        )
    }

    @Test
    fun readStateIgnoresUnrelatedNotificationsAndRetainsMatchingRawFrame() = runTest {
        val matchingFrame = QtProtocolCodec.generateOriginal(
            QtCommand.READ_STATE,
            byteArrayOf(0x00),
        )
        val controller = FakeBleController { _, notifications ->
            notifications.emit(QtProtocolCodec.generateOriginal(QtCommand.ACK_OK))
            notifications.emit(
                QtProtocolCodec.generateOriginal(
                    QtCommand.PIC2_READY,
                    byteArrayOf(0x01),
                ),
            )
            notifications.emit(matchingFrame)
            Result.success(Unit)
        }
        val exchange = BleCommandExchange(controller)

        val result = exchange.sendAndAwait(
            packet = QtProtocolCodec.generateOriginal(QtCommand.READ_STATE),
            expectedCommand = QtCommand.READ_STATE,
            acceptGenericAck = false,
            timeoutMillis = 100,
        )

        assertTrue(result is BleCommandExchangeResult.Acknowledged)
        assertEquals(
            QtCommand.READ_STATE,
            (result as BleCommandExchangeResult.Acknowledged).response.command,
        )
        assertArrayEquals(matchingFrame, result.rawFrame)
        assertEquals(1, controller.sentPackets.size)
    }

    @Test
    fun refreshUnitModeSendsExactlyOneReadModeFrameWithASingleZeroByte() = runTest {
        val controller = FakeBleController { _, notifications ->
            notifications.emit(
                QtProtocolCodec.generateOriginal(
                    QtCommand.READ_MODE,
                    byteArrayOf(KarrDeviceMode.USER.code.toByte()),
                ),
            )
            Result.success(Unit)
        }

        val result = BleCommandExchange(controller).refreshUnitMode(timeoutMillis = 100)

        assertTrue(result is BleCommandExchangeResult.Acknowledged)
        assertEquals(1, controller.sentPackets.size)
        val sent = (
            QtProtocolCodec.parse(controller.sentPackets.single()) as PacketParseResult.Success
            ).packet
        assertEquals(QtCommand.READ_MODE, sent.command)
        assertArrayEquals(byteArrayOf(0), sent.payload)
    }

    @Test
    fun timeoutDoesNotResendCommand() = runTest {
        val controller = FakeBleController { _, _ -> Result.success(Unit) }
        val exchange = BleCommandExchange(controller)

        val result = exchange.sendAndAwait(
            packet = QtProtocolCodec.generateOriginal(
                QtCommand.VEHICLE_CONTROL,
                byteArrayOf(2),
            ),
            expectedCommand = QtCommand.VEHICLE_CONTROL,
            timeoutMillis = 1,
        )

        assertEquals(BleCommandExchangeResult.TimedOut, result)
        assertEquals(1, controller.sentPackets.size)
    }

    @Test
    fun transportFailureDoesNotResendCommand() = runTest {
        val controller = FakeBleController { _, _ ->
            Result.failure(IllegalStateException("write failed"))
        }
        val exchange = BleCommandExchange(controller)

        val result = exchange.sendAndAwait(
            packet = QtProtocolCodec.generateOriginal(
                QtCommand.VEHICLE_CONTROL,
                byteArrayOf(2),
            ),
            expectedCommand = QtCommand.VEHICLE_CONTROL,
            timeoutMillis = 100,
        )

        assertTrue(result is BleCommandExchangeResult.TransportFailure)
        assertEquals(1, controller.sentPackets.size)
    }

    @Test
    fun modeChangeIsConfirmedByASeparateReadModeResponse() = runTest {
        val controller = FakeBleController { packet, notifications ->
            when (packet.command()) {
                QtCommand.CHANGE_MODE ->
                    notifications.emit(QtProtocolCodec.generateOriginal(QtCommand.ACK_OK))
                QtCommand.READ_MODE -> notifications.emit(
                    QtProtocolCodec.generateOriginal(
                        QtCommand.READ_MODE,
                        byteArrayOf(KarrDeviceMode.DEALER.code.toByte()),
                    ),
                )
                else -> error("Unexpected packet")
            }
            Result.success(Unit)
        }

        val result = BleModeChangeExchange(controller).changeAndConfirm(
            changePacket = QtProtocolCodec.generateOriginal(
                QtCommand.CHANGE_MODE,
                byteArrayOf(KarrDeviceMode.DEALER.code.toByte()),
            ),
            targetMode = KarrDeviceMode.DEALER,
            timeoutMillis = 100,
        )

        assertTrue(result is BleModeChangeResult.Confirmed)
        assertEquals(
            listOf(QtCommand.CHANGE_MODE, QtCommand.READ_MODE),
            controller.sentPackets.map(ByteArray::command),
        )
    }

    @Test
    fun modeChangeReportsTheModeActuallyReturnedByTheUnit() = runTest {
        val controller = FakeBleController { packet, notifications ->
            if (packet.command() == QtCommand.CHANGE_MODE) {
                notifications.emit(QtProtocolCodec.generateOriginal(QtCommand.ACK_OK))
            } else {
                notifications.emit(
                    QtProtocolCodec.generateOriginal(
                        QtCommand.READ_MODE,
                        byteArrayOf(KarrDeviceMode.USER.code.toByte()),
                    ),
                )
            }
            Result.success(Unit)
        }

        val result = BleModeChangeExchange(controller).changeAndConfirm(
            changePacket = QtProtocolCodec.generateOriginal(
                QtCommand.CHANGE_MODE,
                byteArrayOf(KarrDeviceMode.DEALER.code.toByte()),
            ),
            targetMode = KarrDeviceMode.DEALER,
            timeoutMillis = 100,
        )

        assertTrue(result is BleModeChangeResult.ObservedDifferent)
        assertEquals(
            KarrDeviceMode.USER,
            (result as BleModeChangeResult.ObservedDifferent).observedMode,
        )
    }

    @Test
    fun rejectedModeChangeDoesNotIssueReadOrRetry() = runTest {
        val controller = FakeBleController { _, notifications ->
            notifications.emit(
                QtProtocolCodec.generateOriginal(QtCommand.ACK_ERROR, byteArrayOf(1)),
            )
            Result.success(Unit)
        }

        val result = BleModeChangeExchange(controller).changeAndConfirm(
            changePacket = QtProtocolCodec.generateOriginal(
                QtCommand.CHANGE_MODE,
                byteArrayOf(KarrDeviceMode.DEALER.code.toByte()),
            ),
            targetMode = KarrDeviceMode.DEALER,
            timeoutMillis = 100,
        )

        assertTrue(result is BleModeChangeResult.Rejected)
        assertEquals(
            ModeChangeStage.CHANGE_MODE,
            (result as BleModeChangeResult.Rejected).stage,
        )
        assertEquals(1, controller.sentPackets.size)
    }

    @Test
    fun readModeTimeoutNeverResendsMutatingModeChange() = runTest {
        val controller = FakeBleController { packet, notifications ->
            if (packet.command() == QtCommand.CHANGE_MODE) {
                notifications.emit(QtProtocolCodec.generateOriginal(QtCommand.ACK_OK))
            }
            Result.success(Unit)
        }

        val result = BleModeChangeExchange(controller).changeAndConfirm(
            changePacket = QtProtocolCodec.generateOriginal(
                QtCommand.CHANGE_MODE,
                byteArrayOf(KarrDeviceMode.DEALER.code.toByte()),
            ),
            targetMode = KarrDeviceMode.DEALER,
            timeoutMillis = 1,
        )

        assertEquals(
            BleModeChangeResult.TimedOut(ModeChangeStage.READ_MODE),
            result,
        )
        assertEquals(
            listOf(QtCommand.CHANGE_MODE, QtCommand.READ_MODE),
            controller.sentPackets.map(ByteArray::command),
        )
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun theControllerLockSerializesConcurrentExchanges() = runTest {
        // Two exchanges share one controller, so they share its commandMutex. The first cycle holds
        // the lock across its whole send-and-await, so the second cannot even write until the first
        // finishes. That one-at-a-time ordering is what stops a broadcast ACK_OK from satisfying the
        // wrong caller — the race this lock closes. Without the lock both would write in the same
        // turn and sendCount would reach 2 before the first response is ever delivered.
        var sendCount = 0
        val releaseFirst = CompletableDeferred<Unit>()
        val controller = FakeBleController { _, notifications ->
            val order = ++sendCount
            // The first cycle parks here while still holding commandMutex, pinning the lock so the
            // second cycle's write cannot slip in ahead of the first's response.
            if (order == 1) releaseFirst.await()
            notifications.emit(QtProtocolCodec.generateOriginal(QtCommand.ACK_OK))
            Result.success(Unit)
        }

        val first = async {
            BleCommandExchange(controller).sendAndAwait(
                packet = QtProtocolCodec.generateOriginal(QtCommand.VEHICLE_CONTROL, byteArrayOf(2)),
                expectedCommand = QtCommand.VEHICLE_CONTROL,
                timeoutMillis = 1_000,
            )
        }
        val second = async {
            BleCommandExchange(controller).sendAndAwait(
                packet = QtProtocolCodec.generateOriginal(QtCommand.READ_MODE),
                expectedCommand = QtCommand.READ_MODE,
                timeoutMillis = 1_000,
            )
        }

        runCurrent()
        // Only the first cycle has written; the second is still parked on the lock.
        assertEquals(1, sendCount)
        assertEquals(1, controller.sentPackets.size)

        releaseFirst.complete(Unit)
        advanceUntilIdle()

        // The lock freed, the second cycle ran — strictly after the first, never interleaved.
        assertEquals(2, sendCount)
        assertEquals(
            listOf(QtCommand.VEHICLE_CONTROL, QtCommand.READ_MODE),
            controller.sentPackets.map(ByteArray::command),
        )
        assertTrue(first.await() is BleCommandExchangeResult.Acknowledged)
        assertTrue(second.await() is BleCommandExchangeResult.Acknowledged)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun aLinkDropWhileAwaitingAbortsPromptlyWithoutWaitingOutTheTimeout() = runTest {
        // send() succeeds (the GATT write goes out) but the unit never answers; instead the session
        // leaves Ready, standing in for the link dropping mid-command. The exchange must abort at once
        // rather than block the command lock until the (here deliberately huge) timeout elapses.
        val controller = FakeBleController { _, _ -> Result.success(Unit) }
        val exchange = BleCommandExchange(controller)

        val call = async {
            exchange.sendAndAwait(
                packet = QtProtocolCodec.generateOriginal(QtCommand.READ_STATE),
                expectedCommand = QtCommand.READ_STATE,
                timeoutMillis = 60_000,
            )
        }
        runCurrent()
        // The command was written once and the exchange is now parked awaiting a response.
        assertEquals(1, controller.sentPackets.size)
        assertTrue("exchange should still be awaiting before the drop", !call.isCompleted)

        // The link drops: the session leaves Ready for a reconnect attempt.
        controller.state.value = BleSessionState.Reconnecting(
            serial = "QT000001",
            attempt = 1,
            maxAttempts = 3,
            step = "connecting",
        )
        runCurrent()

        // Completed within the current turn — i.e. via the drop, not by advancing the 60s timeout.
        assertTrue("link drop should abort the awaiting exchange at once", call.isCompleted)
        assertTrue(call.await() is BleCommandExchangeResult.TransportFailure)
        assertEquals(1, controller.sentPackets.size)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun aReadyToReadyHeartbeatUpdateDoesNotAbortTheExchange() = runTest {
        // A Ready->Ready update for the same unit (e.g. a READ_MODE heartbeat refreshing armed) must
        // NOT be mistaken for a link drop: the address is unchanged, so the awaiting command stands.
        val matching = QtProtocolCodec.generateOriginal(QtCommand.READ_STATE, byteArrayOf(0x00))
        val controller = FakeBleController { _, _ -> Result.success(Unit) }
        val exchange = BleCommandExchange(controller)

        val call = async {
            exchange.sendAndAwait(
                packet = QtProtocolCodec.generateOriginal(QtCommand.READ_STATE),
                expectedCommand = QtCommand.READ_STATE,
                acceptGenericAck = false,
                timeoutMillis = 60_000,
            )
        }
        runCurrent()

        // Same address, new armed value — a benign heartbeat refresh, not a drop.
        val ready = controller.state.value as BleSessionState.Ready
        controller.state.value = ready.copy(armed = com.karr.key.protocol.QtSecurityState.ARMED)
        runCurrent()
        assertTrue("a same-unit heartbeat must not abort the exchange", !call.isCompleted)

        // The real response still resolves it normally.
        controller.notifications.emit(matching)
        runCurrent()
        assertTrue(call.await() is BleCommandExchangeResult.Acknowledged)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun aScanStartedWhileStillConnectedDoesNotAbortTheExchange() = runTest {
        // startScan() can publish Scanning while a manual GATT is still live, so an in-flight command
        // must NOT be aborted on that transition — its response may still arrive. (A genuine drop
        // never surfaces as Scanning; it becomes Reconnecting/Idle/Error, which the guard does catch.)
        val matching = QtProtocolCodec.generateOriginal(QtCommand.READ_STATE, byteArrayOf(0x00))
        val controller = FakeBleController { _, _ -> Result.success(Unit) }
        val exchange = BleCommandExchange(controller)

        val call = async {
            exchange.sendAndAwait(
                packet = QtProtocolCodec.generateOriginal(QtCommand.READ_STATE),
                expectedCommand = QtCommand.READ_STATE,
                acceptGenericAck = false,
                timeoutMillis = 60_000,
            )
        }
        runCurrent()

        controller.state.value = BleSessionState.Scanning
        runCurrent()
        assertTrue("a scan while still connected must not abort the exchange", !call.isCompleted)

        // The response still resolves it normally.
        controller.notifications.emit(matching)
        runCurrent()
        assertTrue(call.await() is BleCommandExchangeResult.Acknowledged)
    }
}

private fun ByteArray.command(): QtCommand? =
    (QtProtocolCodec.parse(this) as PacketParseResult.Success).packet.command

private class FakeBleController(
    // Default mirrors AndroidBleController's real notifications flow (extraBufferCapacity = 32,
    // non-blocking tryEmit), so a synchronous emit from send() is retained for the collector rather
    // than depending on a rendezvous handoff. A test that must prove send-vs-subscribe ordering
    // overrides this to 0 (rendezvous), where a value emitted before the collector subscribes is
    // dropped instead of buffered.
    private val notificationBufferCapacity: Int = 32,
    private val sendBehavior: suspend (
        packet: ByteArray,
        notifications: MutableSharedFlow<ByteArray>,
    ) -> Result<Unit>,
) : BleController {
    override val state = MutableStateFlow<BleSessionState>(
        BleSessionState.Ready(address = "00:11:22:33:44:55", name = "QT000001"),
    )
    override val devices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    override val scanObservations = MutableSharedFlow<BleScanObservation>()
    override val notifications = MutableSharedFlow<ByteArray>(
        replay = 0,
        extraBufferCapacity = notificationBufferCapacity,
    )
    override val commandMutex = Mutex()
    val sentPackets = mutableListOf<ByteArray>()

    override fun startScan(): Result<Unit> = Result.success(Unit)

    override fun stopScan() = Unit

    override fun connect(address: String): Result<Unit> = Result.success(Unit)

    override fun disconnect() = Unit

    override fun setReconnectAllowed(allowed: Boolean) = Unit

    override fun retryReconnect(): Result<Unit> = Result.success(Unit)

    override suspend fun send(packet: ByteArray): Result<Unit> {
        sentPackets += packet.copyOf()
        return sendBehavior(packet, notifications)
    }

    override fun shutdown() = Unit
}
