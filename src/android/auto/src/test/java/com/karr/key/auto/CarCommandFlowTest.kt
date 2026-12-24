package com.karr.key.auto

import com.karr.key.ble.BleCommandExchange
import com.karr.key.ble.BleController
import com.karr.key.ble.BleScanObservation
import com.karr.key.ble.BleSessionState
import com.karr.key.ble.DiscoveredDevice
import com.karr.key.core.FeatureCatalog
import com.karr.key.core.Session
import com.karr.key.core.UserRole
import com.karr.key.protocol.QtCommand
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reads and commands can't be doubled, and a command's outcome doesn't wait for its follow-up. */
@OptIn(ExperimentalCoroutinesApi::class)
class CarCommandFlowTest {

    private val roles = setOf(UserRole.CUSTOMER)
    private val operations = CarOperationPolicy.carVisibleOperations(
        Session("Test session", roles, FeatureCatalog.capabilitiesFor(roles)),
    )

    @Test
    fun aSecondReadIsRefusedUntilTheFirstFinishes() {
        val guard = ReadGuard()
        val (first, second) = operations

        assertTrue(guard.tryStart(first))
        assertFalse(guard.tryStart(first))
        assertFalse(guard.tryStart(second))
        assertEquals(first, guard.reading)

        guard.finish()
        assertNull(guard.reading)
        assertTrue(guard.tryStart(second))
    }

    @Test
    fun theOutcomeDoesNotWaitForAnUnansweredFollowUp() = runTest {
        val controller = SilentBleController()
        val session = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + Job())

        val outcome = session.returningBeforeFollowUp(followUp = { readMode(controller) }) { "done" }

        assertEquals("done", outcome)
        assertEquals(0L, currentTime)
        // The follow-up was sent, and still holds the command lock while it waits for the unit.
        assertEquals(1, controller.sent)
        assertTrue(controller.commandMutex.isLocked)

        // Ending the session cancels it and frees the lock.
        session.coroutineContext[Job]!!.cancel()
        assertFalse(controller.commandMutex.isLocked)
    }

    @Test
    fun withoutAFollowUpNothingElseRuns() = runTest {
        assertEquals("done", returningBeforeFollowUp(followUp = null) { "done" })
    }

    @Test
    fun aSecondCommandIsRefusedUntilTheFirstEnds() = runTest {
        val inFlight = MutableStateFlow(false)
        val answer = CompletableDeferred<String>()
        val first = async(UnconfinedTestDispatcher(testScheduler)) {
            inFlight.exclusively(busy = "busy") { answer.await() }
        }

        assertEquals("busy", inFlight.exclusively(busy = "busy") { "ran" })
        assertTrue(inFlight.value)

        answer.complete("done")
        assertEquals("done", first.await())
        assertEquals("ran", inFlight.exclusively(busy = "busy") { "ran" })
    }

    @Test
    fun aCancelledOrFailedCommandReleasesTheFlag() = runTest {
        val inFlight = MutableStateFlow(false)
        val first = launch(UnconfinedTestDispatcher(testScheduler)) {
            inFlight.exclusively(busy = Unit) { awaitCancellation() }
        }
        first.cancel()
        assertFalse(inFlight.value)

        runCatching { inFlight.exclusively(busy = Unit) { error("boom") } }
        assertFalse(inFlight.value)
    }

    private suspend fun readMode(controller: BleController) {
        BleCommandExchange(controller).sendAndAwait(
            packet = byteArrayOf(0),
            expectedCommand = QtCommand.READ_MODE,
        )
    }

    /** Accepts every write and never replies. */
    private class SilentBleController : BleController {
        var sent = 0
        override val state = MutableStateFlow<BleSessionState>(BleSessionState.Idle)
        override val devices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
        override val scanObservations = MutableSharedFlow<BleScanObservation>()
        override val notifications = MutableSharedFlow<ByteArray>()
        override val commandMutex = Mutex()
        override fun startScan() = Result.success(Unit)
        override fun stopScan() = Unit
        override fun connect(address: String) = Result.success(Unit)
        override fun disconnect() = Unit
        override fun setReconnectAllowed(allowed: Boolean) = Unit
        override fun retryReconnect() = Result.success(Unit)
        override suspend fun send(packet: ByteArray): Result<Unit> {
            sent++
            return Result.success(Unit)
        }
        override fun shutdown() = Unit
    }
}
