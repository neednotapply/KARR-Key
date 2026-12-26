package com.karr.key.ble

import com.karr.key.protocol.PacketParseResult
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtProtocolCodec
import com.karr.key.protocol.QtResponseDecoder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull

/**
 * A decoded unsolicited unit push, recovered from a VEHICLE_EVENT, REMOTE_LEARNT or
 * REMOTE_TEST_RECEIVED frame.
 *
 * [description] is the human-readable line from [QtResponseDecoder] (for example "Ignition: On",
 * "Front left door: Open", a remote-learned notice with its undecoded payload, or the remote-test
 * confirmation); [rawHex] keeps the original frame for transparency.
 */
data class VehicleEventRecord(
    val description: String,
    val rawHex: String,
)

/**
 * Filters a raw BLE notification stream down to decoded unsolicited unit pushes: VEHICLE_EVENT,
 * REMOTE_LEARNT and REMOTE_TEST_RECEIVED.
 *
 * The unit pushes VEHICLE_EVENT frames on ignition, door, bump, valet, arm/disarm and bus-state
 * changes, REMOTE_LEARNT when a remote is learned, and REMOTE_TEST_RECEIVED when a test remote is
 * pressed. [BleCommandExchange] never consumes them —
 * its accepted-code set is only the command it sent plus ACK_OK/ACK_ERROR — so observing them
 * through the same [BleController.notifications] SharedFlow is non-interfering: each collector sees
 * every frame independently. Command/response frames and unparseable frames are dropped.
 */
fun vehicleEvents(notifications: Flow<ByteArray>): Flow<VehicleEventRecord> =
    notifications.mapNotNull { bytes -> parseVehicleEvent(bytes) }

/**
 * Decodes a single raw frame into a [VehicleEventRecord] if and only if it is a parseable
 * VEHICLE_EVENT, REMOTE_LEARNT or REMOTE_TEST_RECEIVED push the decoder recognises; returns null
 * for anything else.
 */
fun parseVehicleEvent(frame: ByteArray): VehicleEventRecord? =
    parsePushFrame(frame) { command ->
        command == QtCommand.VEHICLE_EVENT ||
            command == QtCommand.REMOTE_LEARNT ||
            command == QtCommand.REMOTE_TEST_RECEIVED
    }

/**
 * Filters a raw BLE notification stream down to REMOTE_LEARNT pushes only — the unit's notice that a
 * remote was learned. A dedicated filter (rather than reusing [vehicleEvents]) so a surface can show
 * just this deliberate, rare pairing event without the rest of the VEHICLE_EVENT feed (ignition,
 * door, bump, arm/disarm, bus state), which would be a driving distraction on the car. Non-interfering
 * for the same reason [vehicleEvents] is: [BleCommandExchange] never consumes these frames, so an
 * extra collector on [BleController.notifications] sees every frame independently.
 */
fun remoteLearntEvents(notifications: Flow<ByteArray>): Flow<VehicleEventRecord> =
    notifications.mapNotNull { bytes -> parseRemoteLearnt(bytes) }

/**
 * Decodes a single raw frame into a [VehicleEventRecord] if and only if it is a parseable
 * REMOTE_LEARNT push; returns null for everything else — including the VEHICLE_EVENT and
 * REMOTE_TEST_RECEIVED pushes that [parseVehicleEvent] accepts, and the sibling REMOTE_LEARN request
 * / REMOTE_LEARN_TIMEOUT response, which are not unsolicited pushes at all.
 */
fun parseRemoteLearnt(frame: ByteArray): VehicleEventRecord? =
    parsePushFrame(frame) { command -> command == QtCommand.REMOTE_LEARNT }

/**
 * Shared body for the push parsers: parse [frame], require [accept] of its command, decode it, and
 * wrap the decoded first line (or the heading) plus the raw hex into a [VehicleEventRecord]. Returns
 * null if the frame is unparseable, its command is not accepted, or the decoder does not recognise
 * it. One place keeps [parseVehicleEvent] and [parseRemoteLearnt] from drifting.
 */
private fun parsePushFrame(
    frame: ByteArray,
    accept: (QtCommand?) -> Boolean,
): VehicleEventRecord? {
    val parsed = QtProtocolCodec.parse(frame) as? PacketParseResult.Success ?: return null
    if (!accept(parsed.packet.command)) return null
    val decoded = QtResponseDecoder.decode(parsed.packet) ?: return null
    return VehicleEventRecord(
        description = decoded.lines.firstOrNull() ?: decoded.heading,
        rawHex = frame.toEventHex(),
    )
}

private fun ByteArray.toEventHex(): String =
    joinToString(" ") { byte -> (byte.toInt() and 0xFF).toString(16).padStart(2, '0').uppercase() }
