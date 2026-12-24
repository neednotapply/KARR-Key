package com.karr.key.ble

import com.karr.key.protocol.PacketParseResult
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtProtocolCodec
import com.karr.key.protocol.QtResponseDecoder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull

/**
 * A decoded unsolicited unit push, recovered from a VEHICLE_EVENT or REMOTE_LEARNT frame.
 *
 * [description] is the human-readable line from [QtResponseDecoder] (for example "Ignition: On",
 * "Front left door: Open", or a remote-learned notice with its undecoded payload); [rawHex] keeps
 * the original frame for transparency.
 */
data class VehicleEventRecord(
    val description: String,
    val rawHex: String,
)

/**
 * Filters a raw BLE notification stream down to decoded unsolicited unit pushes: VEHICLE_EVENT and
 * REMOTE_LEARNT.
 *
 * The unit pushes VEHICLE_EVENT frames on ignition, door, bump, valet, arm/disarm and bus-state
 * changes, and REMOTE_LEARNT when a remote is learned. [BleCommandExchange] never consumes them —
 * its accepted-code set is only the command it sent plus ACK_OK/ACK_ERROR — so observing them
 * through the same [BleController.notifications] SharedFlow is non-interfering: each collector sees
 * every frame independently. Command/response frames and unparseable frames are dropped.
 */
fun vehicleEvents(notifications: Flow<ByteArray>): Flow<VehicleEventRecord> =
    notifications.mapNotNull { bytes -> parseVehicleEvent(bytes) }

/**
 * Decodes a single raw frame into a [VehicleEventRecord] if and only if it is a parseable
 * VEHICLE_EVENT or REMOTE_LEARNT push the decoder recognises; returns null for anything else.
 */
fun parseVehicleEvent(frame: ByteArray): VehicleEventRecord? {
    val parsed = QtProtocolCodec.parse(frame) as? PacketParseResult.Success ?: return null
    if (parsed.packet.command != QtCommand.VEHICLE_EVENT &&
        parsed.packet.command != QtCommand.REMOTE_LEARNT
    ) {
        return null
    }
    val decoded = QtResponseDecoder.decode(parsed.packet) ?: return null
    return VehicleEventRecord(
        description = decoded.lines.firstOrNull() ?: decoded.heading,
        rawHex = frame.toEventHex(),
    )
}

private fun ByteArray.toEventHex(): String =
    joinToString(" ") { byte -> (byte.toInt() and 0xFF).toString(16).padStart(2, '0').uppercase() }
