package com.karr.key.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QtResponseDecoderTest {
    @Test
    fun decodesStoredVinAsStructuredIdentityInput() {
        val vin = "1HGCM82633A004352"

        val decoded = decode(QtCommand.READ_VIN, vin.toByteArray(Charsets.US_ASCII))

        assertEquals("Stored VIN", decoded.heading)
        assertEquals(vin, decoded.vehicleVin)
        assertEquals(listOf("VIN: $vin"), decoded.lines)
    }

    @Test
    fun redactsIdentifiersFromTraceLines() {
        // The PROTO debug trace dumps traceLines, so VIN, GPS coordinates and remote serials must
        // be masked there while the UI lines keep them (the MAP channel was cleaned separately).
        val vin = decode(QtCommand.READ_VIN, "1HGCM82633A004352".toByteArray(Charsets.US_ASCII))
        assertEquals(listOf("VIN: 1HGCM82633A004352"), vin.lines)
        assertEquals(listOf("VIN: [redacted]"), vin.traceLines)

        val state = decode(
            command = QtCommand.READ_STATE,
            payload = bytes(
                0x01, 0x00, 0xA6, 0x30, 0x44, 0x52, 0x20, 0x44,
                0x30, 0x32, 0x39, 0x41, 0x35, 0x34, 0x44, 0xA0,
                0x13, 0x8D, 0x07, 0x4C, 0xFE, 0x77, 0x03,
            ),
        )
        assertTrue(state.lines.contains("Position: 36.686112, -121.804468"))
        assertTrue(state.traceLines.contains("Position: [redacted]"))
        assertTrue(state.traceLines.none { it.contains("36.686112") || it.contains("121.804468") })
        // Non-identifier lines are carried through to the trace unchanged.
        assertTrue(state.traceLines.contains("Ignition: Off"))
        assertTrue(state.traceLines.contains("Battery: 12.454 V"))

        val remotes = decode(
            command = QtCommand.READ_REMOTES,
            payload = bytes(
                0x01, 0x01, 0x00, 0x00, 0x01,
                0x02, 0x00, 0x00, 0x00, 0x03,
            ),
        )
        assertTrue(remotes.lines.any { it.contains("serial 257") })
        assertTrue(remotes.traceLines.none { it.contains("serial") })
        // The useful non-identifier attributes survive in the trace form.
        assertTrue(remotes.traceLines.contains("Learned remotes: 2"))
        assertTrue(remotes.traceLines.contains("Remote 1: battery OK"))
        assertTrue(remotes.traceLines.contains("Remote 2: battery low"))
    }

    @Test
    fun rejectsMalformedStoredVin() {
        val decoded = decode(QtCommand.READ_VIN, "1HGCM826I3A004352".toByteArray())

        assertNull(decoded.vehicleVin)
        assertTrue(decoded.lines.single().contains("excluding I, O, and Q"))
    }

    @Test
    fun decodesCapturedBatteryVoltageAsLittleEndianMillivolts() {
        val decoded = decode(
            command = QtCommand.READ_VEHICLE_BATTERY_VOLTAGE,
            payload = byteArrayOf(0xAD.toByte(), 0x30),
        )

        assertEquals("Vehicle battery", decoded.heading)
        assertTrue(decoded.lines.contains("Voltage: 12.461 V"))
        assertTrue(decoded.lines.contains("Raw measurement: 12461 mV"))
        assertEquals(12.461, decoded.batteryVolts!!, 1e-9)
    }

    @Test
    fun decodesCapturedExtendedVehicleState() {
        val decoded = decode(
            command = QtCommand.READ_STATE,
            payload = bytes(
                0x01, 0x00, 0xA6, 0x30, 0x44, 0x52, 0x20, 0x44,
                0x30, 0x32, 0x39, 0x41, 0x35, 0x34, 0x44, 0xA0,
                0x13, 0x8D, 0x07, 0x4C, 0xFE, 0x77, 0x03,
            ),
        )

        assertEquals("Vehicle state", decoded.heading)
        assertEquals(QtSecurityState.DISARMED, decoded.securityState)
        assertTrue(decoded.lines.contains("Ignition: Off"))
        assertTrue(decoded.lines.contains("Security: Disarmed"))
        assertTrue(decoded.lines.contains("Front driver / wired doors: Open"))
        assertTrue(decoded.lines.contains("Front passenger door: Closed"))
        assertTrue(decoded.lines.contains("Battery: 12.454 V"))
        assertTrue(decoded.lines.contains("Position: 36.686112, -121.804468"))
        val position = decoded.vehiclePosition
        assertNotNull(position)
        assertEquals(36.686112, position!!.latitude, 1e-6)
        assertEquals(-121.804468, position.longitude, 1e-6)
    }

    @Test
    fun exposesVehicleStateAsStructuredFieldsWithoutChangingLines() {
        // 0x55: front driver, rear driver, hood and ignition bits set; the others clear.
        val decoded = decode(QtCommand.READ_STATE, bytes(0x55, 0x04, 0xA6, 0x30))

        assertEquals(true, decoded.ignitionOn)
        assertEquals(true, decoded.hoodOpen)
        assertEquals(false, decoded.trunkOpen)
        assertEquals(listOf("Front driver / wired doors", "Rear driver"), decoded.openDoors)
        assertEquals(12.454, decoded.batteryVolts!!, 1e-9)
        assertEquals(
            listOf(
                "Ignition: On",
                "Security: Armed",
                "Front driver / wired doors: Open",
                "Front passenger door: Closed",
                "Rear driver door: Open",
                "Rear passenger door: Closed",
                "Hood: Open",
                "Trunk: Closed",
                "Trunk shunt input: Closed",
                "Arm inhibit: No",
                "Disarm inhibit: No",
                "Battery: 12.454 V",
            ),
            decoded.lines,
        )
    }

    @Test
    fun stateWithoutBatteryBytesReportsAllClosedAndNoVoltage() {
        val decoded = decode(QtCommand.READ_STATE, bytes(0x00))

        assertEquals(false, decoded.ignitionOn)
        assertEquals(false, decoded.hoodOpen)
        assertEquals(false, decoded.trunkOpen)
        assertEquals(emptyList<String>(), decoded.openDoors)
        assertNull(decoded.batteryVolts)
    }

    @Test
    fun shortVehicleStateHasNoReportedPosition() {
        // The short (non-extended) state format carries no GPS, so no position is exposed.
        val decoded = decode(
            command = QtCommand.READ_STATE,
            payload = bytes(0x01, 0x00, 0xA6, 0x30),
        )

        assertEquals("Vehicle state", decoded.heading)
        assertNull(decoded.vehiclePosition)
        assertTrue(decoded.lines.none { line -> line.startsWith("Position:") })
    }

    @Test
    fun decodesCapturedViolationHistorySlots() {
        val payload = bytes(
            0x17, 0x82, 0x44, 0x06,
            0xA9, 0x69, 0x76, 0x01, 0x00,
            0x51, 0xE4, 0x1F, 0x02, 0x00,
        ) + ByteArray(10 * 5).also { emptySlots ->
            repeat(10) { slot ->
                emptySlots[slot * 5 + 4] = 0xFF.toByte()
            }
        }

        val decoded = decode(
            command = QtCommand.READ_VIOLATIONS,
            payload = payload,
        )

        assertEquals("Violation history", decoded.heading)
        assertTrue(decoded.lines.contains("Stored triggers: 2"))
        assertTrue(decoded.lines.any { line -> line.startsWith("Slot 1: Shock — ") })
        assertTrue(decoded.lines.any { line -> line.startsWith("Slot 2: Shock — ") })
        assertTrue(decoded.lines.none { line -> line.contains("Partial history") })
    }

    @Test
    fun reportsPartialViolationPayloadWithoutInventingSlots() {
        val decoded = decode(
            command = QtCommand.READ_VIOLATIONS,
            payload = bytes(
                0x10, 0x00, 0x00, 0x00,
                0x08, 0x00, 0x00, 0x00, 0x08,
            ),
        )

        assertTrue(decoded.lines.contains("Stored triggers: 1"))
        assertTrue(decoded.lines.contains("Slot 1: Tilt — 8s ago"))
        assertTrue(decoded.lines.any { line -> line.startsWith("Partial history: 1 of 12") })
    }

    @Test
    fun decodesFirmwareVersionFromRecoveredVersionByte() {
        val decoded = decode(
            command = QtCommand.READ_FIRMWARE_VERSION,
            payload = bytes(0x03, 0x2A),
        )

        assertTrue(decoded.lines.contains("Firmware version: 42"))
        assertTrue(decoded.lines.contains("Firmware selector: 0x03"))
    }

    @Test
    fun decodesModeIdentity() {
        val decoded = decode(
            command = QtCommand.READ_MODE,
            payload = bytes(
                KarrDeviceMode.USER.code or 0x08,
                0x04,
                0x2A,
            ),
        )

        assertEquals(QtSecurityState.ARMED, decoded.securityState)
        assertEquals(KarrUnitModel.DR1_CAN, decoded.unitModel)
        assertTrue(decoded.lines.contains("Mode: User"))
        assertTrue(decoded.lines.contains("Security: Armed"))
        assertTrue(decoded.lines.contains("Unit type: DR1 CAN"))
        assertTrue(decoded.lines.contains("Unit version: 42"))
        assertEquals(42, decoded.unitVersion)
    }

    @Test
    fun decodesModeArmedFromEitherStatusBit() {
        // QTAP reads the mode status byte as armed on bit 3 OR bit 7; a unit that reports only the
        // high bit must still decode as armed, or it would trip a false arm-confirmation mismatch.
        val armedHighBit = decode(
            command = QtCommand.READ_MODE,
            payload = bytes(KarrDeviceMode.USER.code or 0x80, 0x04, 0x2A),
        )
        assertEquals(QtSecurityState.ARMED, armedHighBit.securityState)
        assertTrue(armedHighBit.lines.contains("Security: Armed"))

        val disarmed = decode(
            command = QtCommand.READ_MODE,
            payload = bytes(KarrDeviceMode.USER.code, 0x04, 0x2A),
        )
        assertEquals(QtSecurityState.DISARMED, disarmed.securityState)
        assertTrue(disarmed.lines.contains("Security: Disarmed"))
    }

    @Test
    fun decodesCapturedDr1SettingsIntoNamedValues() {
        val decoded = decode(
            command = QtCommand.READ_ALL_SETTINGS,
            payload = bytes(
                0x00, 0x00, 0x01, 0x01, 0x02, 0x01, 0x01, 0x00,
                0x00, 0x00, 0x01, 0x02, 0x00, 0x00, 0x01, 0x00,
                0x00, 0x0A, 0x03, 0x00, 0x00, 0x00,
            ),
            unitModel = KarrUnitModel.DR1_CAN,
        )

        assertEquals("Unit settings", decoded.heading)
        assertTrue(decoded.lines.contains("Auto-lock with ignition: Off"))
        assertTrue(decoded.lines.contains("Passive arm locks doors: Yes"))
        assertTrue(decoded.lines.contains("Lock / unlock pulse: Double unlock"))
        assertTrue(decoded.lines.contains("Short pulse duration: 400 ms"))
        assertTrue(decoded.lines.contains("Shock sensor sensitivity: Level 10"))
        assertTrue(
            decoded.lines.contains("Borrowed Car Agreement (BCA) mode duration: 3 days"),
        )
        assertTrue(decoded.lines.contains("User arming: Active"))
        assertTrue(decoded.lines.contains("Arm / disarm tones: On"))
        assertTrue(decoded.lines.contains("Factory-alarm output duration: 3 seconds"))
        assertTrue(decoded.lines.contains("Alarm output: Horn"))
        assertTrue(decoded.lines.contains("Alarm color: Green"))
    }

    @Test
    fun decodesCapturedDr1SpecificSetting() {
        val decoded = decode(
            command = QtCommand.READ_SPECIFIC_SETTING,
            payload = bytes(0x04, 0x02),
            unitModel = KarrUnitModel.DR1_CAN,
        )

        assertEquals("Specific unit setting", decoded.heading)
        assertTrue(decoded.lines.contains("Setting: Lock / unlock pulse"))
        assertTrue(decoded.lines.contains("Value: Double unlock"))
        assertTrue(decoded.lines.contains("Selector: 0x04"))
    }

    @Test
    fun decodesCapturedViolationInhibitAndPreservesUnmappedFlags() {
        val decoded = decode(
            command = QtCommand.READ_VIOLATION_INHIBIT,
            payload = bytes(0x00, 0x11),
            unitModel = KarrUnitModel.DR1_CAN,
        )

        assertEquals("Violation inhibits", decoded.heading)
        assertTrue(decoded.lines.contains("Inhibited triggers: Tilt sensor"))
        assertTrue(decoded.lines.contains("Unmapped inhibit flags: 0x1000"))
        assertEquals(0x1100, decoded.violationInhibitMask)
    }

    @Test
    fun explainsMalformedKnownResponse() {
        val decoded = decode(
            command = QtCommand.READ_VEHICLE_BATTERY_VOLTAGE,
            payload = byteArrayOf(0x01),
        )

        assertTrue(decoded.lines.single().contains("expected two voltage bytes"))
        assertTrue(decoded.lines.single().contains("received 1"))
        assertNull(decoded.securityState)
        assertNull(decoded.unitModel)
    }

    @Test
    fun leavesUnknownResponseForRawProtocolDisplay() {
        val decoded = QtResponseDecoder.decode(
            packet(
                command = QtCommand.PIC2_READY,
                payload = byteArrayOf(0),
            ),
        )

        assertNull(decoded)
    }

    @Test
    fun decodesHealthyCanBusErrorCheck() {
        val decoded = decode(
            command = QtCommand.CHECK_CAN_ERRORS,
            payload = bytes(0x00, 0x00, 0x00, 0x00),
        )

        assertEquals("CAN bus health", decoded.heading)
        assertTrue(decoded.lines.any { line -> line.contains("healthy") })
    }

    @Test
    fun decodesCanBusFaultFlagsInRecoveredByteOrder() {
        // Data[0] bus-off, Data[1] RX-passive, Data[2] TX-passive, Data[3] transmit-error.
        val decoded = decode(
            command = QtCommand.CHECK_CAN_ERRORS,
            payload = bytes(0x01, 0x00, 0x01, 0x01),
        )

        val faults = decoded.lines.single { line -> line.startsWith("Bus faults:") }
        assertTrue(faults.contains("Bus off"))
        assertTrue(faults.contains("TX passive"))
        assertTrue(faults.contains("Transmit error"))
        assertTrue(!faults.contains("RX passive"))
    }

    @Test
    fun rejectsShortCanBusErrorCheck() {
        val decoded = decode(
            command = QtCommand.CHECK_CAN_ERRORS,
            payload = bytes(0x00, 0x00),
        )

        assertTrue(decoded.lines.single().contains("four CAN-controller status bytes"))
    }

    @Test
    fun decodesCanReadFlagSetAndClear() {
        val clear = decode(command = QtCommand.CAN_READ_FLAG, payload = bytes(0x00))
        assertEquals("CAN read flag", clear.heading)
        assertTrue(clear.lines.any { line -> line.contains("Clear (zero)") })

        val set = decode(command = QtCommand.CAN_READ_FLAG, payload = bytes(0x01))
        assertTrue(set.lines.any { line -> line.contains("Set (non-zero)") })
    }

    @Test
    fun rejectsEmptyCanReadFlag() {
        val decoded = decode(command = QtCommand.CAN_READ_FLAG, payload = ByteArray(0))
        assertTrue(decoded.lines.single().contains("a single flag byte"))
    }

    @Test
    fun decodesLearnedRemotesWithSerialAndBattery() {
        // Two 5-byte records: little-endian u32 serial + flags (bit0 active, bit1 battery-low).
        // Slot 1 serial 0x00000101=257, flags 0x01 (active, battery OK).
        // Slot 2 serial 0x00000002=2, flags 0x03 (active, battery low).
        val decoded = decode(
            command = QtCommand.READ_REMOTES,
            payload = bytes(
                0x01, 0x01, 0x00, 0x00, 0x01,
                0x02, 0x00, 0x00, 0x00, 0x03,
            ),
        )

        assertEquals("Learned remotes", decoded.heading)
        assertTrue(decoded.lines.contains("Learned remotes: 2"))
        assertTrue(decoded.lines.any { line -> line.contains("serial 257") && line.contains("battery OK") })
        assertTrue(decoded.lines.any { line -> line.contains("serial 2") && line.contains("battery low") })
    }

    @Test
    fun skipsInactiveRemoteSlots() {
        // Slot 1 inactive (flags 0x00), slot 2 active (flags 0x01, serial 5).
        val decoded = decode(
            command = QtCommand.READ_REMOTES,
            payload = bytes(
                0xAA, 0xBB, 0xCC, 0xDD, 0x00,
                0x05, 0x00, 0x00, 0x00, 0x01,
            ),
        )

        assertTrue(decoded.lines.contains("Learned remotes: 1"))
        assertTrue(decoded.lines.any { line -> line.contains("serial 5") })
        assertTrue(decoded.lines.none { line -> line.startsWith("Remote 1:") })
    }

    @Test
    fun decodesIgnitionVehicleEvent() {
        // Data[0]=0x00 (Ignition source), Data[1]=0x01 (EnumQTIgnitionState.On).
        val decoded = decode(command = QtCommand.VEHICLE_EVENT, payload = bytes(0x00, 0x01))

        assertEquals("Vehicle event", decoded.heading)
        assertEquals("Ignition: On", decoded.lines.single())
    }

    @Test
    fun decodesDoorVehicleEventFromRecoveredByteOrder() {
        // Doors source=0x01, with door id at Data[2] and state at Data[1] (the installer's
        // HandleVehicleEvents order): Data[1]=0x01 (Open), Data[2]=0x00 (Front_Left_Door).
        val decoded = decode(command = QtCommand.VEHICLE_EVENT, payload = bytes(0x01, 0x01, 0x00))

        assertEquals("Front left door: Open", decoded.lines.single())
    }

    @Test
    fun decodesBumpVehicleEvent() {
        // Bump source=0x07, Data[1]=0x02 (EnumQTBump.Full_Trigger).
        val decoded = decode(command = QtCommand.VEHICLE_EVENT, payload = bytes(0x07, 0x02))

        assertEquals("Bump: Full trigger", decoded.lines.single())
    }

    @Test
    fun decodesValetVehicleEventWithLittleEndianCount() {
        // Valet source=0x08, Data[1]=0x01 (Pressed), Data[2..3]=0x03,0x00 -> count 3 (LE).
        val decoded = decode(command = QtCommand.VEHICLE_EVENT, payload = bytes(0x08, 0x01, 0x03, 0x00))

        assertEquals("Valet button: Pressed (count 3)", decoded.lines.single())
    }

    @Test
    fun decodesSourceOnlyVehicleEvents() {
        assertEquals("Arm", decode(command = QtCommand.VEHICLE_EVENT, payload = bytes(0x04)).lines.single())
        assertEquals("Disarm", decode(command = QtCommand.VEHICLE_EVENT, payload = bytes(0x02)).lines.single())
        assertEquals("Bus active", decode(command = QtCommand.VEHICLE_EVENT, payload = bytes(0x0D)).lines.single())
        assertEquals("Bus sleep", decode(command = QtCommand.VEHICLE_EVENT, payload = bytes(0x0C)).lines.single())
    }

    @Test
    fun namesUnbranchedVehicleEventSources() {
        assertEquals("Remote start", decode(command = QtCommand.VEHICLE_EVENT, payload = bytes(0x0B)).lines.single())
        assertEquals(
            "GPS position update",
            decode(command = QtCommand.VEHICLE_EVENT, payload = bytes(0x11)).lines.single(),
        )
    }

    @Test
    fun rejectsEmptyVehicleEvent() {
        val decoded = decode(command = QtCommand.VEHICLE_EVENT, payload = ByteArray(0))
        assertTrue(decoded.lines.single().contains("at least one event-source byte"))
    }

    @Test
    fun surfacesRemoteLearntPayloadRawAndUndecoded() {
        val decoded = decode(command = QtCommand.REMOTE_LEARNT, payload = bytes(0x0A, 0xFF, 0x00))

        assertEquals("Remote learned", decoded.heading)
        val line = decoded.lines.single()
        assertTrue(line.contains("0A FF 00"))
        assertTrue(line.contains("undecoded"))
    }

    @Test
    fun surfacesEmptyRemoteLearntPayload() {
        val decoded = decode(command = QtCommand.REMOTE_LEARNT, payload = ByteArray(0))

        assertEquals("Remote learned", decoded.heading)
        assertTrue(decoded.lines.single().contains("(no payload)"))
    }

    @Test
    fun confirmsRemoteTestReceivedPush() {
        val decoded = decode(command = QtCommand.REMOTE_TEST_RECEIVED, payload = ByteArray(0))

        assertEquals("Remote test", decoded.heading)
        assertEquals("Test remote detected", decoded.lines.single())
    }

    private fun decode(
        command: QtCommand,
        payload: ByteArray,
        unitModel: KarrUnitModel? = null,
    ): QtDecodedResponse {
        val decoded = QtResponseDecoder.decode(
            packet = packet(command, payload),
            unitModel = unitModel,
        )
        assertNotNull(decoded)
        return decoded!!
    }

    private fun packet(
        command: QtCommand,
        payload: ByteArray,
    ) = QtPacket(
        mode = ProtocolMode.ORIGINAL,
        commandCode = command.code,
        payload = payload,
    )

    private fun bytes(vararg values: Int): ByteArray =
        ByteArray(values.size) { index -> values[index].toByte() }
}
