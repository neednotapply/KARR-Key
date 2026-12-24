package com.karr.key.ble

import com.karr.key.protocol.KarrDeviceMode
import com.karr.key.protocol.KarrUnitModel
import com.karr.key.protocol.ProtocolMode
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtPacket
import com.karr.key.protocol.QtSecurityState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class BleSessionModeObservationTest {
    @Test
    fun readySessionUsesLatestReadModeAndModelObservation() {
        val diagnostics = BleLinkDiagnostics(
            transmitPhy = BlePhy.LE_1M,
            receivePhy = BlePhy.LE_1M,
        )
        val ready = BleSessionState.Ready(
            address = "00:11:22:33:44:55",
            name = "QT000001",
            unitModel = KarrUnitModel.DR1_CAN,
            unitMode = KarrDeviceMode.USER,
            linkDiagnostics = diagnostics,
        )

        val updated = ready.withReadModeObservation(
            packet(
                QtCommand.READ_MODE,
                byteArrayOf(
                    KarrDeviceMode.DEALER.code.toByte(),
                    KarrUnitModel.QT6_RED.code.toByte(),
                ),
            ),
        ) as BleSessionState.Ready

        assertEquals(KarrDeviceMode.DEALER, updated.unitMode)
        assertEquals(KarrUnitModel.QT6_RED, updated.unitModel)
        assertEquals(diagnostics, updated.linkDiagnostics)
    }

    @Test
    fun readModeObservationRefreshesArmedStateAndUnitVersion() {
        val ready = BleSessionState.Ready(
            address = "00:11:22:33:44:55",
            name = "QT000001",
        )
        val armedPayload = byteArrayOf(
            (KarrDeviceMode.USER.code or 0x80).toByte(),
            KarrUnitModel.DR1_CAN.code.toByte(),
            0x2A,
        )

        val armed = ready.withReadModeObservation(
            packet(QtCommand.READ_MODE, armedPayload),
        ) as BleSessionState.Ready

        assertEquals(QtSecurityState.ARMED, armed.armed)
        assertEquals(42, armed.unitVersion)

        val disarmed = armed.withReadModeObservation(
            packet(
                QtCommand.READ_MODE,
                byteArrayOf(
                    KarrDeviceMode.USER.code.toByte(),
                    KarrUnitModel.DR1_CAN.code.toByte(),
                    0x2B,
                ),
            ),
        ) as BleSessionState.Ready

        assertEquals(QtSecurityState.DISARMED, disarmed.armed)
        assertEquals(43, disarmed.unitVersion)

        // A short response carries neither value, so the last observation is kept.
        val short = armed.withReadModeObservation(
            packet(QtCommand.READ_MODE, byteArrayOf(KarrDeviceMode.VALET.code.toByte())),
        ) as BleSessionState.Ready

        assertEquals(QtSecurityState.ARMED, short.armed)
        assertEquals(42, short.unitVersion)
    }

    @Test
    fun linkDiagnosticsUpdateOnlyReadyState() {
        val ready = BleSessionState.Ready(
            address = "00:11:22:33:44:55",
            name = "QT000001",
        )
        val diagnostics = BleLinkDiagnostics(
            transmitPhy = BlePhy.LE_1M,
            receivePhy = BlePhy.LE_2M,
        )

        assertEquals(
            diagnostics,
            (ready.withLinkDiagnostics(diagnostics) as BleSessionState.Ready).linkDiagnostics,
        )
        assertSame(BleSessionState.Idle, BleSessionState.Idle.withLinkDiagnostics(diagnostics))
    }

    @Test
    fun readModeWithoutModelRetainsMostRecentlyObservedModel() {
        val ready = BleSessionState.Ready(
            address = "00:11:22:33:44:55",
            name = "QT000001",
            unitModel = KarrUnitModel.QT6_BLUE,
            unitMode = KarrDeviceMode.USER,
        )

        val updated = ready.withReadModeObservation(
            packet(QtCommand.READ_MODE, byteArrayOf(KarrDeviceMode.VALET.code.toByte())),
        ) as BleSessionState.Ready

        assertEquals(KarrDeviceMode.VALET, updated.unitMode)
        assertEquals(KarrUnitModel.QT6_BLUE, updated.unitModel)
    }

    @Test
    fun nonModeMalformedAndNonReadyPacketsDoNotChangeSession() {
        val ready = BleSessionState.Ready(
            address = "00:11:22:33:44:55",
            name = "QT000001",
            unitModel = KarrUnitModel.QT6_BLUE,
            unitMode = KarrDeviceMode.USER,
        )
        val idle = BleSessionState.Idle

        assertSame(
            ready,
            ready.withReadModeObservation(packet(QtCommand.READ_STATE, byteArrayOf(5))),
        )
        assertSame(
            ready,
            ready.withReadModeObservation(packet(QtCommand.READ_MODE, byteArrayOf())),
        )
        assertSame(
            idle,
            idle.withReadModeObservation(
                packet(QtCommand.READ_MODE, byteArrayOf(KarrDeviceMode.VALET.code.toByte())),
            ),
        )
    }

    private fun packet(command: QtCommand, payload: ByteArray) = QtPacket(
        mode = ProtocolMode.ORIGINAL,
        commandCode = command.code,
        payload = payload,
    )
}
