package com.karr.key.desktop

import com.karr.key.ble.BleSessionState
import com.karr.key.ble.parseVehicleEvent
import com.karr.key.ble.vehicleEvents
import com.karr.key.core.KarrTrace
import com.karr.key.desktop.terminal.TraceLog
import com.karr.key.desktop.transport.MockBleController
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtProtocolCodec
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Smoke test for the "background activity shows up in the Terminal" pipeline:
 * the mock transport must walk the session state machine to Ready and its
 * KarrTrace output must land in the TraceLog that backs the Terminal panel.
 */
class MockBleControllerTest {

    @After
    fun tearDown() {
        KarrTrace.enabled = false
        KarrTrace.sink = KarrTrace.Sink { _, _, _ -> }
    }

    @Test
    fun scanConnectReachesReadyAndCapturesTrace() {
        val log = TraceLog()
        KarrTrace.sink = log.asSink(mirrorToStdout = false)
        KarrTrace.enabled = true

        val controller = MockBleController()
        try {
            controller.startScan()
            runBlocking {
                withTimeout(3_000) {
                    while (controller.devices.value.isEmpty()) delay(20)
                }
                val address = controller.devices.value.first().address
                controller.connect(address)
                withTimeout(5_000) {
                    while (controller.state.value !is BleSessionState.Ready) delay(20)
                }
            }

            val ready = controller.state.value as BleSessionState.Ready
            assertTrue("model should be reported", ready.unitModel != null)

            val lines = log.snapshot()
            assertTrue("scan trace captured", lines.any { it.tag == KarrTrace.SWEEP })
            assertTrue("auth trace captured", lines.any { it.tag == KarrTrace.AUTH })
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun tracingDisabledCapturesNothing() {
        val log = TraceLog()
        KarrTrace.sink = log.asSink(mirrorToStdout = false)
        KarrTrace.enabled = false

        val controller = MockBleController()
        try {
            controller.startScan()
            runBlocking { delay(700) }
            assertTrue("no lines when tracing disabled", log.snapshot().isEmpty())
        } finally {
            controller.shutdown()
        }
    }

    @Test
    fun everyMockSampleEventDecodesToAReadableRecord() {
        val samples = MockBleController.SAMPLE_EVENT_PAYLOADS
        assertTrue("there are sample events", samples.isNotEmpty())
        val descriptions = samples.map { payload ->
            val frame = QtProtocolCodec.generateOriginal(QtCommand.VEHICLE_EVENT, payload)
            val record = parseVehicleEvent(frame)
            assertNotNull("sample ${payload.joinToString()} should decode", record)
            record!!.description
        }
        assertTrue("every sample has a readable description", descriptions.all { it.isNotBlank() })
        assertTrue(descriptions.contains("Ignition: On"))
        assertTrue(descriptions.contains("Front left door: Open"))
        assertTrue(descriptions.contains("Arm"))
        assertTrue(descriptions.contains("Disarm"))
    }

    @Test
    fun readyMockStreamsDecodableVehicleEvents() = runBlocking {
        val controller = MockBleController()
        try {
            // Subscribe before connecting so the first pushed event (2s after Ready) isn't missed.
            val firstEvent = async {
                withTimeout(15_000) { vehicleEvents(controller.notifications).first() }
            }
            controller.startScan()
            withTimeout(3_000) { while (controller.devices.value.isEmpty()) delay(20) }
            controller.connect(controller.devices.value.first().address)
            val record = firstEvent.await()
            assertTrue("mock pushes a decodable vehicle event", record.description.isNotBlank())
        } finally {
            controller.shutdown()
        }
    }
}
