package com.karr.key.ble

import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtProtocolCodec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GracefulDisconnectTest {
    @Test
    fun readySessionSendsTheNoBodyDisconnectFrameBeforeTearingDown() = runTest {
        val controller = DisconnectFakeController { notifications ->
            notifications.emit(QtProtocolCodec.generateOriginal(QtCommand.ACK_OK))
            Result.success(Unit)
        }

        assertEquals(DisconnectSignal.ACKNOWLEDGED, controller.disconnectByUser())

        assertEquals(listOf("begin", "send", "disconnect", "end"), controller.calls)
        // 0xAA, length 1, opcode 45, checksum.
        assertArrayEquals(
            byteArrayOf(0xAA.toByte(), 0x00, 0x01, 0x2D, 0xD2.toByte()),
            controller.sent.single(),
        )
    }

    @Test
    fun aDroppedLinkEndsTheWaitAtOnce() = runTest {
        lateinit var controller: DisconnectFakeController
        controller = DisconnectFakeController {
            controller.state.value = BleSessionState.Idle
            Result.success(Unit)
        }

        assertEquals(DisconnectSignal.SENT, controller.disconnectByUser())

        assertEquals(listOf("begin", "send", "disconnect", "end"), controller.calls)
        assertEquals(0L, currentTime)
    }

    @Test
    fun aSilentUnitDelaysTheTeardownOnlyUntilTheResponseTimeout() = runTest {
        val controller = DisconnectFakeController { Result.success(Unit) }

        assertEquals(DisconnectSignal.SENT, controller.disconnectByUser())

        assertEquals(listOf("begin", "send", "disconnect", "end"), controller.calls)
        assertEquals(1_200L, currentTime)
    }

    @Test
    fun aFailedOrThrowingSendStillTearsDownWithoutThrowing() = runTest {
        val failures: List<() -> Result<Unit>> = listOf(
            { Result.failure(IllegalStateException("write refused")) },
            { throw IllegalStateException("radio gone") },
        )
        failures.forEach { failure ->
            val controller = DisconnectFakeController { failure() }

            assertEquals(DisconnectSignal.NOT_SENT, controller.disconnectByUser())

            assertEquals(listOf("begin", "send", "disconnect", "end"), controller.calls)
        }
    }

    @Test
    fun aHungWriteIsAbandonedAtTheBudget() = runTest {
        val controller = DisconnectFakeController { awaitCancellation() }

        assertEquals(DisconnectSignal.NOT_SENT, controller.disconnectByUser())

        assertEquals(listOf("begin", "send", "disconnect", "end"), controller.calls)
        assertEquals(1_500L, currentTime)
    }

    @Test
    fun aBusyCommandLockCannotHoldTheTeardownPastTheBudget() = runTest {
        val controller = DisconnectFakeController { Result.success(Unit) }
        controller.commandMutex.lock()

        assertEquals(DisconnectSignal.NOT_SENT, controller.disconnectByUser())

        assertEquals(listOf("begin", "disconnect", "end"), controller.calls)
        assertEquals(1_500L, currentTime)
    }

    @Test
    fun aRepeatedTapSendsAndTearsDownOnce() = runTest {
        val controller = DisconnectFakeController { Result.success(Unit) }

        val first = async { controller.disconnectByUser() }
        runCurrent()
        assertEquals(DisconnectSignal.SKIPPED, controller.disconnectByUser())
        // The ignored tap must not close the first call's window while its signal is pending.
        assertEquals(listOf("begin", "send"), controller.calls)

        assertEquals(DisconnectSignal.SENT, first.await())
        assertEquals(listOf("begin", "send", "disconnect", "end"), controller.calls)
    }

    @Test
    fun aSessionThatIsNotReadyJustDisconnects() = runTest {
        val controller = DisconnectFakeController { Result.success(Unit) }
        controller.state.value = BleSessionState.Idle

        assertEquals(DisconnectSignal.SKIPPED, controller.disconnectByUser())

        assertEquals(listOf("begin", "disconnect", "end"), controller.calls)
    }
}

private class DisconnectFakeController(
    private val sendBehavior: suspend (MutableSharedFlow<ByteArray>) -> Result<Unit>,
) : BleController {
    override val state = MutableStateFlow<BleSessionState>(
        BleSessionState.Ready(address = "00:11:22:33:44:55", name = "QT000001"),
    )
    override val devices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    override val scanObservations = MutableSharedFlow<BleScanObservation>()
    override val notifications = MutableSharedFlow<ByteArray>(extraBufferCapacity = 8)
    override val commandMutex = Mutex()
    val calls = mutableListOf<String>()
    val sent = mutableListOf<ByteArray>()

    override fun startScan(): Result<Unit> = Result.success(Unit)

    override fun stopScan() = Unit

    override fun connect(address: String): Result<Unit> = Result.success(Unit)

    override fun disconnect() {
        calls += "disconnect"
    }

    override fun beginUserDisconnect() {
        calls += "begin"
    }

    override fun endUserDisconnect() {
        calls += "end"
    }

    override fun setReconnectAllowed(allowed: Boolean) = Unit

    override fun retryReconnect(): Result<Unit> = Result.success(Unit)

    override suspend fun send(packet: ByteArray): Result<Unit> {
        calls += "send"
        sent += packet.copyOf()
        return sendBehavior(notifications)
    }

    override fun shutdown() = Unit
}
