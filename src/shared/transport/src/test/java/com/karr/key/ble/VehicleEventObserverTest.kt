package com.karr.key.ble

import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtProtocolCodec
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleEventObserverTest {
    @Test
    fun emitsOnlyDecodedVehicleEventsFromMixedStream() = runTest {
        val ignition =
            QtProtocolCodec.generateOriginal(QtCommand.VEHICLE_EVENT, byteArrayOf(0x00, 0x01))
        val doorOpen =
            QtProtocolCodec.generateOriginal(QtCommand.VEHICLE_EVENT, byteArrayOf(0x01, 0x01, 0x00))
        val readState =
            QtProtocolCodec.generateOriginal(QtCommand.READ_STATE, byteArrayOf(0x00))
        val garbage = byteArrayOf(0x01, 0x02, 0x03)

        val events = vehicleEvents(flowOf(ignition, readState, doorOpen, garbage)).toList()

        // Only the two VEHICLE_EVENT frames survive, in order; the command response and the
        // unparseable frame are dropped without disturbing the stream.
        assertEquals(2, events.size)
        assertEquals("Ignition: On", events[0].description)
        assertEquals("Front left door: Open", events[1].description)
        assertTrue(events[0].rawHex.startsWith("AA"))
    }

    @Test
    fun parseVehicleEventRejectsNonEventAndUnparseableFrames() {
        val readMode = QtProtocolCodec.generateOriginal(QtCommand.READ_MODE, byteArrayOf(0x01))
        assertNull(parseVehicleEvent(readMode))
        assertNull(parseVehicleEvent(byteArrayOf(0x00)))
    }

    @Test
    fun parseVehicleEventDecodesSourceOnlyArmPush() {
        val arm = QtProtocolCodec.generateOriginal(QtCommand.VEHICLE_EVENT, byteArrayOf(0x04))
        assertEquals("Arm", parseVehicleEvent(arm)?.description)
    }
}
