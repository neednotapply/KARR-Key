package com.karr.key.ble

import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtProtocolCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
