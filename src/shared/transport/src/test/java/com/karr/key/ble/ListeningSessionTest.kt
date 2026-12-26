package com.karr.key.ble

import com.karr.key.protocol.PacketParseResult
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtProtocolCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningSessionTest {
    private val unit = "00:00:00:00:00:01"

    private fun start(command: QtCommand, current: ListeningSession? = null) =
        listeningSessionAfter(current, command, listOf(1), unit, sentAtMillis = 1_000L)

    @Test
    fun injectedRemoteTestFrameSurfacesInTheSession() {
        val frame = QtProtocolCodec.generateOriginal(QtCommand.REMOTE_TEST_RECEIVED)
        val log = listOf(TimedVehicleEvent(parseVehicleEvent(frame)!!, receivedAtMillis = 1_500L))

        val pushes = start(QtCommand.REMOTE_TEST_MODE)!!.pushes(log)

        assertEquals(listOf("Test remote detected"), pushes.map { it.record.description })
    }

    @Test
    fun pushesFromBeforeTheStartWasSentAreExcluded() {
        val older = TimedVehicleEvent(VehicleEventRecord("older", "AA"), receivedAtMillis = 999L)
        val atSend = TimedVehicleEvent(VehicleEventRecord("at send", "AA"), receivedAtMillis = 1_000L)

        assertEquals(listOf(atSend), start(QtCommand.REMOTE_LEARN)!!.pushes(listOf(atSend, older)))
    }

    @Test
    fun onlyTheMatchingStopEndsTheSession() {
        val testing = start(QtCommand.REMOTE_TEST_MODE)

        assertEquals(
            testing,
            listeningSessionAfter(testing, QtCommand.REMOTE_LEARN, listOf(0), unit, 2_000L),
        )
        assertNull(
            listeningSessionAfter(testing, QtCommand.REMOTE_TEST_MODE, listOf(0), unit, 2_000L),
        )
    }

    @Test
    fun stopPacketCarriesTheSessionsCommandWithPayloadZero() {
        for (command in listOf(QtCommand.REMOTE_LEARN, QtCommand.REMOTE_TEST_MODE)) {
            val packet = ListeningSession(command, unit, startedAtMillis = 0L).stopPacket()

            assertArrayEquals(QtProtocolCodec.generateOriginal(command, byteArrayOf(0)), packet)
            val parsed = (QtProtocolCodec.parse(packet) as PacketParseResult.Success).packet
            assertEquals(command, parsed.command)
            assertArrayEquals(byteArrayOf(0), parsed.payload)
        }
    }

    @Test
    fun stopPacketIsTheStopThatEndsTheSession() {
        for (command in listOf(QtCommand.REMOTE_LEARN, QtCommand.REMOTE_TEST_MODE)) {
            val active = ListeningSession(command, unit, startedAtMillis = 0L)
            val parsed = (QtProtocolCodec.parse(active.stopPacket()) as PacketParseResult.Success).packet
            val payload = parsed.payload.map { it.toInt() and 0xFF }

            assertNull(listeningSessionAfter(active, command, payload, unit, 2_000L))
        }
    }

    @Test
    fun targetsOnlyTheReadyUnitTheSessionStartedOn() {
        val active = start(QtCommand.REMOTE_LEARN)!!

        assertTrue(active.targetsReadyUnit(BleSessionState.Ready(address = unit, name = null)))
        assertFalse(
            active.targetsReadyUnit(
                BleSessionState.Ready(address = "00:00:00:00:00:02", name = null),
            ),
        )
        assertFalse(active.targetsReadyUnit(BleSessionState.Idle))
    }

    @Test
    fun otherCommandsNeitherStartNorEndASession() {
        assertNull(start(QtCommand.CLEAR_REMOTES))
        val learning = start(QtCommand.REMOTE_LEARN)
        assertEquals(learning, start(QtCommand.CLEAR_REMOTES, learning))
    }

    @Test
    fun aNewStartReplacesTheSessionAndResetsItsWindow() {
        val testing =
            listeningSessionAfter(null, QtCommand.REMOTE_TEST_MODE, listOf(1), unit, sentAtMillis = 1_000L)!!
        val learning =
            listeningSessionAfter(testing, QtCommand.REMOTE_LEARN, listOf(1), unit, sentAtMillis = 2_000L)!!

        assertEquals(QtCommand.REMOTE_LEARN, learning.command)
        assertEquals(2_000L, learning.startedAtMillis)
        assertEquals(unit, learning.unitAddress)

        // A push from the prior (test) session's window is excluded once the learn session resets it.
        val priorPush =
            TimedVehicleEvent(VehicleEventRecord("from test session", "AA"), receivedAtMillis = 1_500L)
        assertEquals(emptyList<TimedVehicleEvent>(), learning.pushes(listOf(priorPush)))
    }
}
