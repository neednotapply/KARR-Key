package com.karr.key.ble

import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtProtocolCodec
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
        // The sibling remote commands are NOT unsolicited pushes we surface: REMOTE_LEARN (53) is
        // the learn request we send and REMOTE_LEARN_TIMEOUT (55) is a command response; only
        // REMOTE_LEARNT (54) is the "a remote was learned" push. Guards against a filter typo.
        val remoteLearn =
            QtProtocolCodec.generateOriginal(QtCommand.REMOTE_LEARN, byteArrayOf(0x00))
        val remoteLearnTimeout =
            QtProtocolCodec.generateOriginal(QtCommand.REMOTE_LEARN_TIMEOUT, byteArrayOf(0x00))
        assertNull(parseVehicleEvent(remoteLearn))
        assertNull(parseVehicleEvent(remoteLearnTimeout))
    }

    @Test
    fun parseVehicleEventSurfacesRemoteLearntPush() {
        val learnt =
            QtProtocolCodec.generateOriginal(QtCommand.REMOTE_LEARNT, byteArrayOf(0x0A, 0x0B))
        val record = parseVehicleEvent(learnt)
        assertNotNull(record)
        assertTrue(record!!.description.contains("remote was learned"))
        assertTrue(record.description.contains("undecoded"))
        assertTrue(record.description.contains("0A 0B"))
        assertTrue(record.rawHex.isNotEmpty())
    }

    @Test
    fun parseVehicleEventSurfacesRemoteTestReceivedPush() {
        val received = QtProtocolCodec.generateOriginal(QtCommand.REMOTE_TEST_RECEIVED)
        assertEquals("Test remote detected", parseVehicleEvent(received)?.description)
        // REMOTE_TEST_MODE is the start/stop request we send, not the unit's confirmation.
        val testMode =
            QtProtocolCodec.generateOriginal(QtCommand.REMOTE_TEST_MODE, byteArrayOf(0x01))
        assertNull(parseVehicleEvent(testMode))
    }

    @Test
    fun parseVehicleEventDecodesSourceOnlyArmPush() {
        val arm = QtProtocolCodec.generateOriginal(QtCommand.VEHICLE_EVENT, byteArrayOf(0x04))
        assertEquals("Arm", parseVehicleEvent(arm)?.description)
    }

    @Test
    fun remoteLearntEventsEmitsOnlyRemoteLearntFromMixedStream() = runTest {
        val learnt =
            QtProtocolCodec.generateOriginal(QtCommand.REMOTE_LEARNT, byteArrayOf(0x0A, 0x0B))
        val ignition =
            QtProtocolCodec.generateOriginal(QtCommand.VEHICLE_EVENT, byteArrayOf(0x00, 0x01))
        val received = QtProtocolCodec.generateOriginal(QtCommand.REMOTE_TEST_RECEIVED)
        val garbage = byteArrayOf(0x01, 0x02, 0x03)

        val events = remoteLearntEvents(flowOf(ignition, learnt, received, garbage)).toList()

        // Only the single REMOTE_LEARNT frame survives: the general VEHICLE_EVENT and the
        // REMOTE_TEST_RECEIVED push that vehicleEvents() would surface are dropped here, so the car
        // toast fires on a learned remote alone, not on the whole event feed.
        assertEquals(1, events.size)
        assertTrue(events[0].description.contains("remote was learned"))
    }

    @Test
    fun parseRemoteLearntRejectsOtherPushesAndRequests() {
        // VEHICLE_EVENT and REMOTE_TEST_RECEIVED are unsolicited pushes parseVehicleEvent accepts, but
        // the remote-learnt-only filter must reject them, along with the REMOTE_LEARN request and the
        // REMOTE_LEARN_TIMEOUT response (neither an unsolicited push).
        assertNull(
            parseRemoteLearnt(
                QtProtocolCodec.generateOriginal(QtCommand.VEHICLE_EVENT, byteArrayOf(0x00, 0x01)),
            ),
        )
        assertNull(parseRemoteLearnt(QtProtocolCodec.generateOriginal(QtCommand.REMOTE_TEST_RECEIVED)))
        assertNull(
            parseRemoteLearnt(QtProtocolCodec.generateOriginal(QtCommand.REMOTE_LEARN, byteArrayOf(0x00))),
        )
        assertNull(
            parseRemoteLearnt(
                QtProtocolCodec.generateOriginal(QtCommand.REMOTE_LEARN_TIMEOUT, byteArrayOf(0x00)),
            ),
        )
        assertNull(parseRemoteLearnt(byteArrayOf(0x00)))
        // The one push it DOES accept.
        assertNotNull(
            parseRemoteLearnt(
                QtProtocolCodec.generateOriginal(QtCommand.REMOTE_LEARNT, byteArrayOf(0x0A, 0x0B)),
            ),
        )
    }
}
