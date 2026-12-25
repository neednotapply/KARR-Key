package com.karr.key.protocol

import java.util.Locale

data class QtDecodedResponse(
    val heading: String,
    val lines: List<String>,
    /**
     * A trace-safe form of [lines] for the shareable PROTO debug log: identifier-bearing values
     * (VIN, GPS coordinates, remote serials) are masked here so they never reach the trace, while
     * the UI still renders the full [lines]. Defaults to [lines] for responses that carry no such
     * identifier. See the PROTO trace in DeviceOperationExecutor on both platforms.
     */
    val traceLines: List<String> = lines,
    val securityState: QtSecurityState? = null,
    val unitModel: KarrUnitModel? = null,
    val vehiclePosition: VehiclePosition? = null,
    val vehicleVin: String? = null,
    val settingGroups: List<QtSettingGroup>? = null,
    /**
     * The parsed, editable settings when this is a READ_ALL_SETTINGS response for a unit model with
     * a recovered layout; null otherwise. Lets a UI seed a no-hex settings editor from a live read.
     */
    val editableSettings: QtUnitSettings? = null,
    /**
     * Vehicle battery voltage from a READ_VEHICLE_BATTERY_VOLTAGE response (command 44): the
     * little-endian u16 of bytes[0..1], scaled to volts. The existing [lines] "Voltage:"/"Raw
     * measurement:" text is unchanged. A READ_STATE response also sets this, from the value behind
     * its "Battery:" line; null when neither response supplies it.
     */
    val batteryVolts: Double? = null,
    /**
     * The READ_MODE unit-version byte (payload[2]), as shown in [lines] as "Unit version: <n>".
     * Null unless this is that response. Not the READ_FIRMWARE_VERSION value.
     */
    val unitVersion: Int? = null,
    /**
     * The raw 16-bit violation-inhibit mask from READ_VIOLATION_INHIBIT (null unless this is that
     * response).
     */
    val violationInhibitMask: Int? = null,
    /** READ_STATE ignition bit, as in the "Ignition:" line. Null unless state was read. */
    val ignitionOn: Boolean? = null,
    /** READ_STATE hood bit, as in the "Hood:" line. Null unless state was read. */
    val hoodOpen: Boolean? = null,
    /** READ_STATE trunk bit, as in the "Trunk:" line. Null unless state was read. */
    val trunkOpen: Boolean? = null,
    /**
     * Names of the doors whose READ_STATE bit is set. An empty list means all closed, which is
     * distinct from null (state not read).
     */
    val openDoors: List<String>? = null,
)

/** A labeled presentation section of decoded unit settings; [lines] repeat the flat response lines. */
data class QtSettingGroup(
    val label: String,
    val lines: List<String>,
)

/** A unit's self-reported GPS position, decoded from an extended READ_STATE response. */
data class VehiclePosition(
    val latitude: Double,
    val longitude: Double,
)

enum class QtSecurityState(val displayName: String) {
    ARMED("Armed"),
    DISARMED("Disarmed"),
}

object QtResponseDecoder {
    fun decode(
        packet: QtPacket,
        unitModel: KarrUnitModel? = null,
    ): QtDecodedResponse? = when (packet.command) {
        QtCommand.READ_ALL_SETTINGS -> decodeSettings(packet.payload, unitModel)
        QtCommand.READ_SPECIFIC_SETTING -> decodeSpecificSetting(packet.payload, unitModel)
        QtCommand.READ_VEHICLE_BATTERY_VOLTAGE -> decodeBattery(packet.payload)
        QtCommand.READ_STATE -> decodeState(packet.payload)
        QtCommand.READ_FIRMWARE_VERSION -> decodeFirmware(packet.payload)
        QtCommand.READ_VIN -> decodeVin(packet.payload)
        QtCommand.READ_VIOLATIONS -> decodeViolations(packet.payload)
        QtCommand.READ_MODE -> decodeMode(packet.payload)
        QtCommand.READ_VIOLATION_INHIBIT ->
            decodeViolationInhibit(packet.payload, unitModel)
        QtCommand.CHECK_CAN_ERRORS -> decodeCanErrors(packet.payload)
        QtCommand.CAN_READ_FLAG -> decodeCanReadFlag(packet.payload)
        QtCommand.READ_REMOTES -> decodeRemotes(packet.payload)
        QtCommand.VEHICLE_EVENT -> decodeVehicleEvent(packet.payload)
        QtCommand.REMOTE_LEARNT -> decodeRemoteLearnt(packet.payload)
        QtCommand.REMOTE_TEST_RECEIVED -> decodeRemoteTestReceived()
        else -> null
    }

    private fun decodeSpecificSetting(
        payload: ByteArray,
        unitModel: KarrUnitModel?,
    ): QtDecodedResponse {
        if (payload.size < 2) {
            return malformed(
                heading = "Specific unit setting",
                expectation = "a setting selector and value byte",
                actualBytes = payload.size,
            )
        }
        val selector = payload[0].unsigned()
        val value = payload[1].unsigned()
        val option = qtSpecificSettingOptions.firstOrNull { it.selector == selector }
        val decoded = if (unitModel == KarrUnitModel.DR1_CAN) {
            decodeDr1SpecificSetting(selector, value)
        } else {
            null
        }
        return QtDecodedResponse(
            heading = "Specific unit setting",
            lines = listOf(
                "Setting: ${option?.label ?: "Unknown selector"}",
                "Value: ${decoded ?: "Raw value $value"}",
                "Selector: 0x${selector.toString(16).uppercase().padStart(2, '0')}",
            ),
        )
    }

    private fun decodeDr1SpecificSetting(selector: Int, value: Int): String? = when (selector) {
        0x00, 0x01, 0x06, 0x07, 0x0D, 0x10, 0x15 -> onOff(value)
        0x02 -> choice(value, "No", "Yes")
        0x03 -> userArming(value)
        0x04 -> choice(value, "3.5 seconds", "Short pulse", "Double unlock")
        0x05 -> choice(value, "600 ms", "400 ms", "800 ms")
        0x0A -> choice(value, "35 ms", "14 ms", "55 ms")
        0x0B -> factoryOutputDuration(value)
        0x0C -> choice(value, "Active low", "Active high")
        0x0E -> alarmOutput(value)
        0x11 -> "Level $value"
        0x12 -> "$value days"
        0x13 -> choice(value, "Green", "Blue", "Red")
        0x14 -> choice(value, "Passive after doors", "Passive after timer")
        else -> null
    }

    private fun decodeVin(payload: ByteArray): QtDecodedResponse {
        val vin = payload.toString(Charsets.US_ASCII).trimEnd('\u0000', ' ').uppercase(Locale.US)
        if (vin.length != VIN_LENGTH || vin.any { it !in VIN_CHARACTERS }) {
            return malformed(
                heading = "Stored VIN",
                expectation = "$VIN_LENGTH VIN characters (excluding I, O, and Q)",
                actualBytes = payload.size,
            )
        }
        return QtDecodedResponse(
            heading = "Stored VIN",
            lines = listOf("VIN: $vin"),
            traceLines = listOf("VIN: [redacted]"),
            vehicleVin = vin,
        )
    }

    private fun decodeBattery(payload: ByteArray): QtDecodedResponse {
        val millivolts = payload.u16LittleEndian()
            ?: return malformed(
                heading = "Vehicle battery",
                expectation = "two voltage bytes",
                actualBytes = payload.size,
            )
        return QtDecodedResponse(
            heading = "Vehicle battery",
            lines = listOf(
                "Voltage: ${formatMillivolts(millivolts)}",
                "Raw measurement: $millivolts mV",
            ),
            batteryVolts = millivolts / 1000.0,
        )
    }

    /**
     * Field offsets and values mirror the recovered FullSettings Parse/GetBytes
     * implementations. Only layouts selected by a known unit model are decoded.
     */
    private fun decodeSettings(
        payload: ByteArray,
        unitModel: KarrUnitModel?,
    ): QtDecodedResponse {
        if (payload.size < SETTINGS_RESPONSE_BYTES) {
            return malformed(
                heading = "Unit settings",
                expectation = "at least $SETTINGS_RESPONSE_BYTES settings bytes",
                actualBytes = payload.size,
            )
        }

        val modelSpecific = when (unitModel) {
            KarrUnitModel.QT6_CAN -> canOrDrSettings(
                payload = payload,
                parkLightLabel = "Parking lights as OEM trigger",
            )
            KarrUnitModel.DR1_CAN -> canOrDrSettings(
                payload = payload,
                parkLightLabel = "Parking-light OEM trigger",
            )
            KarrUnitModel.QT6_BLUE -> blueSettings(payload)
            KarrUnitModel.QT6_GREEN -> greenSettings(payload)
            KarrUnitModel.QT6_RED -> redSettings(payload)
            else -> listOf(
                GroupedSetting(
                    SettingSection.OTHER,
                    "Some model-specific fields are hidden because this settings layout " +
                        "has not been confirmed for ${unitModel?.displayName ?: "this unit"}.",
                ),
            )
        }

        val settings = commonSettings(payload) + modelSpecific
        return QtDecodedResponse(
            heading = "Unit settings",
            lines = settings.map(GroupedSetting::line),
            settingGroups = groupSettings(settings),
            editableSettings = unitModel?.let { QtUnitSettings.parse(payload, it) },
        )
    }

    /** Sections follow [SettingSection] order; lines keep decode order and empty sections are omitted. */
    private fun groupSettings(settings: List<GroupedSetting>): List<QtSettingGroup> =
        SettingSection.values().mapNotNull { section ->
            val lines = settings.filter { it.section == section }.map(GroupedSetting::line)
            if (lines.isEmpty()) null else QtSettingGroup(section.label, lines)
        }

    private fun commonSettings(payload: ByteArray): List<GroupedSetting> = listOf(
        setting(SettingSection.LOCKING, payload, 0, "Auto-lock with ignition", ::onOff),
        setting(SettingSection.LOCKING, payload, 1, "Auto-unlock with ignition", ::onOff),
        setting(SettingSection.LOCKING, payload, 2, "Passive arm locks doors") {
            choice(it, "No", "Yes")
        },
        setting(SettingSection.LOCKING, payload, 4, "Lock / unlock pulse") {
            choice(it, "3.5 seconds", "Short pulse", "Double unlock")
        },
        setting(SettingSection.LOCKING, payload, 5, "Short pulse duration") {
            choice(it, "600 ms", "400 ms", "800 ms")
        },
        setting(SettingSection.ALARM, payload, 10, "Confirmation chirp duration") {
            choice(it, "35 ms", "14 ms", "55 ms")
        },
        setting(SettingSection.SENSORS, payload, 17, "Shock sensor sensitivity") { "Level $it" },
        setting(SettingSection.ARMING, payload, 18, "Borrowed Car Agreement (BCA) mode duration") {
            "$it days"
        },
        setting(SettingSection.ARMING, payload, 20, "Dealer arming") {
            choice(it, "Passive after doors", "Passive after timer")
        },
        setting(SettingSection.LOCKING, payload, 21, "Auto-lock on Bluetooth disconnect", ::onOff),
    )

    private fun canOrDrSettings(
        payload: ByteArray,
        parkLightLabel: String,
    ): List<GroupedSetting> = listOf(
        setting(SettingSection.ARMING, payload, 3, "User arming", ::userArming),
        setting(SettingSection.ALARM, payload, 6, "Arm / disarm tones", ::onOff),
        setting(SettingSection.ALARM, payload, 7, parkLightLabel, ::onOff),
        setting(
            SettingSection.ALARM,
            payload,
            11,
            "Factory-alarm output duration",
            ::factoryOutputDuration,
        ),
        setting(SettingSection.ARMING, payload, 12, "Arm / disarm trigger polarity") {
            choice(it, "Active low", "Active high")
        },
        setting(SettingSection.ALARM, payload, 13, "User factory-alarm inhibit", ::onOff),
        setting(SettingSection.ALARM, payload, 14, "Alarm output", ::alarmOutput),
        setting(SettingSection.LOCKING, payload, 16, "Unlock in user mode", ::onOff),
        setting(SettingSection.ALARM, payload, 19, "Alarm color") {
            choice(it, "Green", "Blue", "Red")
        },
    )

    private fun blueSettings(payload: ByteArray): List<GroupedSetting> = buildList {
        add(setting(SettingSection.ARMING, payload, 3, "User arming", ::userArming))
        add(setting(SettingSection.ALARM, payload, 6, "Arm / disarm tones", ::onOff))
        add(setting(SettingSection.SENSORS, payload, 7, "Active-low trunk input", ::onOff))
        add(
            setting(SettingSection.SENSORS, payload, 8, "Trunk shunt trigger") {
                choice(it, "Positive", "Negative")
            },
        )
        add(setting(SettingSection.SENSORS, payload, 9, "Active-low door inputs", ::onOff))
        add(
            setting(SettingSection.ARMING, payload, 11, "Arm / disarm sensitivity") {
                choice(it, "1.5", "3", "4.5", "6")
            },
        )
        add(
            setting(SettingSection.ARMING, payload, 12, "Arm / disarm trigger polarity") {
                choice(it, "Active low", "Active high")
            },
        )
        add(
            setting(SettingSection.SENSORS, payload, 13, "Inhibit input mode") {
                choice(it, "Automatic", "Active ground")
            },
        )
        add(setting(SettingSection.ALARM, payload, 14, "Alarm output", ::alarmOutput))
        add(
            setting(SettingSection.SENSORS, payload, 15, "Dome-light fade") {
                choice(it, "Off", "5 seconds", "Learn")
            },
        )
        add(setting(SettingSection.LOCKING, payload, 16, "Unlock in user mode", ::onOff))
        add(
            setting(SettingSection.ALARM, payload, 19, "OEM trigger duration", ::oemTriggerDuration),
        )
        if (payload.size > 22) {
            add(setting(SettingSection.ALARM, payload, 22, "Parking lights as OEM trigger", ::onOff))
        }
    }

    private fun greenSettings(payload: ByteArray): List<GroupedSetting> = listOf(
        setting(SettingSection.SENSORS, payload, 9, "Active-low door inputs", ::onOff),
        setting(
            SettingSection.ALARM,
            payload,
            11,
            "Factory-alarm output duration",
            ::factoryOutputDuration,
        ),
    )

    private fun redSettings(payload: ByteArray): List<GroupedSetting> = listOf(
        setting(SettingSection.ARMING, payload, 3, "User arming", ::userArming),
        setting(SettingSection.ALARM, payload, 6, "Arm / disarm tones", ::onOff),
        setting(SettingSection.SENSORS, payload, 7, "Active-low trunk input", ::onOff),
        setting(SettingSection.LOCKING, payload, 8, "Step unlock", ::onOff),
        setting(SettingSection.SENSORS, payload, 9, "Active-low door inputs", ::onOff),
        setting(SettingSection.ALARM, payload, 14, "Alarm output", ::alarmOutput),
        setting(SettingSection.SENSORS, payload, 15, "Dome-light fade") {
            choice(it, "Off", "5 seconds", "Learn")
        },
    )

    /**
     * Bit positions mirror the recovered ViolationViewModel.UpdateInhibit.
     * Unmapped flags remain visible instead of being assigned guessed meanings.
     */
    private fun decodeViolationInhibit(
        payload: ByteArray,
        unitModel: KarrUnitModel?,
    ): QtDecodedResponse {
        val mask = payload.u16LittleEndian()
            ?: return malformed(
                heading = "Violation inhibits",
                expectation = "a two-byte inhibit mask",
                actualBytes = payload.size,
            )
        val inhibited = ViolationInhibit.parse(mask, unitModel)
            .map { input -> input.label(unitModel) }
        val unmappedMask = ViolationInhibit.unmappedBits(mask, unitModel)

        return QtDecodedResponse(
            heading = "Violation inhibits",
            violationInhibitMask = mask,
            lines = buildList {
                add(
                    "Inhibited triggers: " +
                        if (inhibited.isEmpty()) {
                            "None"
                        } else {
                            inhibited.joinToString()
                        },
                )
                if (unmappedMask != 0) {
                    add(
                        "Unmapped inhibit flags: 0x${
                            unmappedMask
                                .toString(16)
                                .padStart(4, '0')
                                .uppercase(Locale.US)
                        }",
                    )
                }
                if (payload.size > VIOLATION_INHIBIT_BYTES) {
                    add(
                        "${payload.size - VIOLATION_INHIBIT_BYTES} additional payload " +
                            "bytes were not mapped.",
                    )
                }
            },
        )
    }

    /**
     * CAN-controller health from CHECK_CAN_ERRORS: four independent status bytes, each a boolean
     * fault flag. Byte order and meaning mirror the recovered dealer and customer UpdateDisplay
     * handlers (Data[0] bus-off, Data[1] RX-passive, Data[2] TX-passive, Data[3] transmit-error),
     * which both build the same status string from these four bytes.
     */
    private fun decodeCanErrors(payload: ByteArray): QtDecodedResponse {
        if (payload.size < CAN_ERROR_FLAG_BYTES) {
            return malformed(
                heading = "CAN bus health",
                expectation = "four CAN-controller status bytes",
                actualBytes = payload.size,
            )
        }
        val faults = buildList {
            if (payload[0].unsigned() != 0) add("Bus off")
            if (payload[1].unsigned() != 0) add("RX passive")
            if (payload[2].unsigned() != 0) add("TX passive")
            if (payload[3].unsigned() != 0) add("Transmit error")
        }
        return QtDecodedResponse(
            heading = "CAN bus health",
            lines = buildList {
                if (faults.isEmpty()) {
                    add("Bus status: healthy — no CAN-controller faults reported")
                } else {
                    add("Bus faults: ${faults.joinToString()}")
                }
                if (payload.size > CAN_ERROR_FLAG_BYTES) {
                    add(
                        "${payload.size - CAN_ERROR_FLAG_BYTES} additional payload " +
                            "bytes were not mapped.",
                    )
                }
            },
        )
    }

    /**
     * CAN read flag from CAN_READ_FLAG: a single status byte, reported as set/clear. The recovered
     * customer handler only distinguishes zero from non-zero (startPage.ValueZero), so no finer
     * meaning is asserted here than that distinction and the raw byte.
     */
    private fun decodeCanReadFlag(payload: ByteArray): QtDecodedResponse {
        val flag = payload.getOrNull(0)?.unsigned()
            ?: return malformed(
                heading = "CAN read flag",
                expectation = "a single flag byte",
                actualBytes = payload.size,
            )
        return QtDecodedResponse(
            heading = "CAN read flag",
            lines = buildList {
                add("Flag: ${if (flag != 0) "Set (non-zero)" else "Clear (zero)"}")
                add("Raw value: 0x${flag.toString(16).padStart(2, '0').uppercase(Locale.US)}")
                if (payload.size > 1) {
                    add("${payload.size - 1} additional payload bytes were not mapped.")
                }
            },
        )
    }

    /**
     * Learned remotes from READ_REMOTES: up to eight fixed 5-byte records. Each record is a
     * little-endian uint32 serial (bytes 0-3) and a flags byte (byte 4: bit0 active, bit1 battery
     * low), mirroring the recovered RemoteModel(byte[], index) constructor and the installer loop
     * that keeps only Active records. Only active records are listed, as the recovered app does.
     */
    private fun decodeRemotes(payload: ByteArray): QtDecodedResponse {
        if (payload.size < REMOTE_RECORD_BYTES) {
            return malformed(
                heading = "Learned remotes",
                expectation = "at least one $REMOTE_RECORD_BYTES-byte remote record",
                actualBytes = payload.size,
            )
        }
        val availableSlots = payload.size / REMOTE_RECORD_BYTES
        val slotCount = minOf(availableSlots, MAX_REMOTE_SLOTS)
        val active = mutableListOf<String>()
        val activeTrace = mutableListOf<String>()
        repeat(slotCount) { slot ->
            val offset = slot * REMOTE_RECORD_BYTES
            val flags = payload[offset + REMOTE_FLAGS_OFFSET].unsigned()
            if (flags and REMOTE_ACTIVE_BIT != 0) {
                val serial = payload.u32LittleEndian(offset)!!
                val battery = if (flags and REMOTE_BATTERY_LOW_BIT != 0) {
                    "battery low"
                } else {
                    "battery OK"
                }
                active.add("Remote ${slot + 1}: serial $serial, $battery")
                // Trace-safe: the per-fob serial is an identifier, so keep only slot + battery.
                activeTrace.add("Remote ${slot + 1}: $battery")
            }
        }
        // The count/empty/partial framing is identical for the UI lines and the redacted trace form.
        fun frame(entries: List<String>): List<String> = buildList {
            add("Learned remotes: ${entries.size}")
            if (entries.isEmpty()) {
                add("No active remotes are stored in the returned records.")
            } else {
                addAll(entries)
            }
            if (availableSlots < MAX_REMOTE_SLOTS) {
                add("Partial list: $availableSlots of $MAX_REMOTE_SLOTS slots returned.")
            }
        }
        return QtDecodedResponse(
            heading = "Learned remotes",
            lines = frame(active),
            traceLines = frame(activeTrace),
        )
    }

    /**
     * Unsolicited VEHICLE_EVENT push. Data[0] is the EnumQTInputs event source; the remaining
     * bytes carry per-source detail. The source->detail mapping and byte offsets reproduce the
     * installer's recovered HandleVehicleEvents dispatcher exactly (ignition state at Data[1];
     * door state at Data[1] with the door id at Data[2]; bump kind and valet button at Data[1],
     * valet press count a little-endian u16 at Data[2..3]; arm/disarm and bus state carry no
     * detail). The customer app corroborates the framing and the ignition case. Sources the
     * dispatcher does not expand are named from the recovered EnumQTInputs ordinals.
     */
    private fun decodeVehicleEvent(payload: ByteArray): QtDecodedResponse {
        val source = payload.getOrNull(0)?.unsigned()
            ?: return malformed(
                heading = "Vehicle event",
                expectation = "at least one event-source byte",
                actualBytes = payload.size,
            )
        fun data(index: Int): Int? = payload.getOrNull(index)?.unsigned()
        val line = when (source) {
            INPUT_IGNITION -> "Ignition: ${ignitionState(data(1))}"
            INPUT_DOORS -> "${doorName(data(2))}: ${doorState(data(1))}"
            INPUT_BUMP -> "Bump: ${bumpKind(data(1))}"
            INPUT_VALET -> {
                val press = valetButton(data(1))
                if (payload.size >= 4) {
                    val count = data(2)!! or (data(3)!! shl 8)
                    "Valet button: $press (count $count)"
                } else {
                    "Valet button: $press"
                }
            }
            INPUT_BUS_ACTIVE -> "Bus active"
            INPUT_BUS_SLEEP -> "Bus sleep"
            INPUT_ARM -> "Arm"
            INPUT_DISARM -> "Disarm"
            else -> inputName(source)
        }
        return QtDecodedResponse(heading = "Vehicle event", lines = listOf(line))
    }

    /**
     * Unsolicited REMOTE_LEARNT push: the unit reports that a remote was learned. QTAP only
     * hex-dumps the payload (StartPage.cs:640-643, BitConverter.ToString(Data)); the fob-id byte
     * layout and length are NOT established, so the payload is surfaced raw and labelled undecoded,
     * never read as a serial or matched to READ_REMOTES records.
     */
    private fun decodeRemoteLearnt(payload: ByteArray): QtDecodedResponse {
        val hex = if (payload.isEmpty()) {
            "(no payload)"
        } else {
            payload.joinToString(" ") { hex2(it.unsigned()) }
        }
        return QtDecodedResponse(
            heading = "Remote learned",
            lines = listOf("A remote was learned — raw payload $hex (undecoded)."),
        )
    }

    /**
     * Unsolicited REMOTE_TEST_RECEIVED push: the unit reports that a test remote was pressed. The
     * installer's UpdateDisplay shows "Remote Pressed" on this command without reading
     * message.Data, so the frame is only recognised and no payload is interpreted.
     */
    private fun decodeRemoteTestReceived() = QtDecodedResponse(
        heading = "Remote test",
        lines = listOf("Test remote detected"),
    )

    private fun hex2(value: Int): String = value.toString(16).padStart(2, '0').uppercase(Locale.US)

    private fun ignitionState(value: Int?): String = when (value) {
        0 -> "Off"
        1 -> "On"
        null -> "unknown"
        else -> "0x${hex2(value)}"
    }

    private fun doorState(value: Int?): String = when (value) {
        0 -> "Closed"
        1 -> "Open"
        null -> "unknown"
        else -> "0x${hex2(value)}"
    }

    private fun bumpKind(value: Int?): String = when (value) {
        0 -> "Early warning"
        1 -> "Test trigger"
        2 -> "Full trigger"
        null -> "unknown"
        else -> "0x${hex2(value)}"
    }

    private fun valetButton(value: Int?): String = when (value) {
        0 -> "Released"
        1 -> "Pressed"
        null -> "unknown"
        else -> "0x${hex2(value)}"
    }

    private fun doorName(value: Int?): String = when (value) {
        0 -> "Front left door"
        1 -> "Front right door"
        2 -> "Rear left door"
        3 -> "Rear right door"
        4 -> "Trunk"
        5 -> "Hood"
        6 -> "Door"
        14 -> "Any door"
        null -> "Door"
        else -> "Door 0x${hex2(value)}"
    }

    private fun inputName(value: Int): String = when (value) {
        0 -> "Ignition"
        1 -> "Doors"
        2 -> "Disarm"
        3 -> "Disarm 2"
        4 -> "Arm"
        5 -> "Disarm inhibit"
        6 -> "Arm inhibit"
        7 -> "Bump"
        8 -> "Valet"
        9 -> "Trunk shunt"
        10 -> "Tilt"
        11 -> "Remote start"
        12 -> "Bus sleep"
        13 -> "Bus active"
        14 -> "GSM test result"
        15 -> "GPS test result"
        16 -> "Server test result"
        17 -> "GPS position update"
        else -> "Unknown event source (0x${hex2(value)})"
    }

    /** Presentation sections for decoded settings, declared in display order. */
    private enum class SettingSection(val label: String) {
        LOCKING("Locking"),
        ARMING("Arming"),
        ALARM("Alarm & chirps"),
        SENSORS("Sensors & inputs"),
        OTHER("Other"),
    }

    private data class GroupedSetting(val section: SettingSection, val line: String)

    private fun setting(
        section: SettingSection,
        payload: ByteArray,
        offset: Int,
        label: String,
        display: (Int) -> String,
    ): GroupedSetting =
        GroupedSetting(section, "$label: ${display(payload[offset].unsigned())}")

    private fun onOff(value: Int): String = choice(value, "Off", "On")

    private fun userArming(value: Int): String = choice(
        value,
        "Passive after doors",
        "Active",
        "Passive after timer",
    )

    private fun factoryOutputDuration(value: Int): String = choice(
        value,
        "2 seconds",
        "1 second",
        "3 seconds",
        "Not available",
    )

    private fun alarmOutput(value: Int): String = choice(value, "Siren", "Horn")

    private fun oemTriggerDuration(value: Int): String = choice(
        value,
        "1 second",
        "2 seconds",
        "3 seconds",
        "Not available",
    )

    private fun choice(
        value: Int,
        vararg labels: String,
    ): String = labels.getOrNull(value) ?: "Unknown value $value"

    private fun decodeState(payload: ByteArray): QtDecodedResponse {
        if (payload.isEmpty()) {
            return malformed(
                heading = "Vehicle state",
                expectation = "at least one state byte",
                actualBytes = payload.size,
            )
        }

        val primary = payload[0].unsigned()
        val secondary = payload.getOrNull(1)?.unsigned()
        val securityState = secondary?.toSecurityState(ARMED_MASK)
        val vehiclePosition = decodeVehiclePosition(payload)
        val batteryMillivolts = payload.u16LittleEndian(STATE_BATTERY_OFFSET)
        val positionLine = vehiclePosition?.let { position ->
            "Position: " + String.format(
                Locale.US,
                "%.6f, %.6f",
                position.latitude,
                position.longitude,
            )
        }
        val openDoors = buildList {
            if (primary and FRONT_DRIVER_MASK != 0) add("Front driver / wired doors")
            if (primary and FRONT_PASSENGER_MASK != 0) add("Front passenger")
            if (primary and REAR_DRIVER_MASK != 0) add("Rear driver")
            if (primary and REAR_PASSENGER_MASK != 0) add("Rear passenger")
        }
        val lines = buildList {
            add("Ignition: ${openClosed(primary, IGNITION_MASK, "On", "Off")}")
            add("Security: ${securityState?.displayName ?: "Not returned"}")
            add(
                "Front driver / wired doors: " +
                    openClosed(primary, FRONT_DRIVER_MASK),
            )
            add("Front passenger door: ${openClosed(primary, FRONT_PASSENGER_MASK)}")
            add("Rear driver door: ${openClosed(primary, REAR_DRIVER_MASK)}")
            add("Rear passenger door: ${openClosed(primary, REAR_PASSENGER_MASK)}")
            add("Hood: ${openClosed(primary, HOOD_MASK)}")
            add("Trunk: ${openClosed(primary, TRUNK_MASK)}")
            add("Trunk shunt input: ${openClosed(primary, TRUNK_SHUNT_MASK)}")
            if (secondary != null) {
                add("Arm inhibit: ${yesNo(secondary and ARM_INHIBIT_MASK != 0)}")
                add("Disarm inhibit: ${yesNo(secondary and DISARM_INHIBIT_MASK != 0)}")
            }

            batteryMillivolts?.let { millivolts ->
                add("Battery: ${formatMillivolts(millivolts)}")
            }

            positionLine?.let { add(it) }
        }
        return QtDecodedResponse(
            heading = "Vehicle state",
            lines = lines,
            // GPS coordinates are an identifier: keep them in the UI lines but mask them in the
            // trace-safe form by exact-value match (never the display label, which could be
            // reworded), so the redaction fails closed. The MAP channel is cleaned separately.
            traceLines = if (positionLine == null) {
                lines
            } else {
                lines.map { if (it == positionLine) "Position: [redacted]" else it }
            },
            securityState = securityState,
            vehiclePosition = vehiclePosition,
            batteryVolts = batteryMillivolts?.let { it / 1000.0 },
            ignitionOn = primary and IGNITION_MASK != 0,
            hoodOpen = primary and HOOD_MASK != 0,
            trunkOpen = primary and TRUNK_MASK != 0,
            openDoors = openDoors,
        )
    }

    /**
     * Decodes the unit's self-reported GPS from the extended-position layout, or null when the
     * response is the short state format or the coordinates are out of range. Offsets and the
     * 1e6 fixed-point scaling mirror the recovered extended READ_STATE payload.
     */
    private fun decodeVehiclePosition(payload: ByteArray): VehiclePosition? {
        if (payload.size != EXTENDED_STATE_BYTES) {
            return null
        }
        val latitudeRaw = payload.u32LittleEndian(STATE_LATITUDE_OFFSET) ?: return null
        val longitudeRaw = payload.u32LittleEndian(STATE_LONGITUDE_OFFSET) ?: return null
        val latitude = latitudeRaw / COORDINATE_SCALE - LATITUDE_OFFSET
        val longitude = longitudeRaw / COORDINATE_SCALE - LONGITUDE_OFFSET
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) {
            return null
        }
        return VehiclePosition(latitude, longitude)
    }

    private fun decodeFirmware(payload: ByteArray): QtDecodedResponse {
        if (payload.size < FIRMWARE_RESPONSE_BYTES) {
            return malformed(
                heading = "Firmware information",
                expectation = "a firmware selector and version byte",
                actualBytes = payload.size,
            )
        }
        return QtDecodedResponse(
            heading = "Firmware information",
            lines = listOf(
                "Firmware version: ${payload[1].unsigned()}",
                "Firmware selector: 0x${payload[0].hex()}",
            ),
        )
    }

    private fun decodeViolations(payload: ByteArray): QtDecodedResponse {
        if (payload.size < VIOLATION_HEADER_BYTES) {
            return malformed(
                heading = "Violation history",
                expectation = "a four-byte unit timestamp",
                actualBytes = payload.size,
            )
        }

        val nowStamp = payload.u32LittleEndian(0)!!
        val availableSlots = (payload.size - VIOLATION_HEADER_BYTES) / VIOLATION_SLOT_BYTES
        val slotCount = minOf(availableSlots, MAX_VIOLATION_SLOTS)
        val violations = buildList {
            repeat(slotCount) { slot ->
                val offset = VIOLATION_HEADER_BYTES + slot * VIOLATION_SLOT_BYTES
                val eventStamp = payload.u32LittleEndian(offset)!!
                val sourceCode = payload[offset + 4].unsigned()
                if (sourceCode == NO_VIOLATION_SOURCE) {
                    return@repeat
                }
                val elapsed = if (nowStamp >= eventStamp) {
                    nowStamp - eventStamp
                } else {
                    null
                }
                add(
                    buildString {
                        append("Slot ${slot + 1}: ")
                        append(triggerSourceName(sourceCode))
                        if (elapsed != null) {
                            append(" — ")
                            append(formatElapsed(elapsed))
                            append(" ago")
                        } else {
                            append(" — timestamp is ahead of the unit clock")
                        }
                    },
                )
            }
        }
        return QtDecodedResponse(
            heading = "Violation history",
            lines = buildList {
                add("Stored triggers: ${violations.size}")
                if (violations.isEmpty()) {
                    add("No triggers are stored in the returned history.")
                } else {
                    addAll(violations)
                }
                if (availableSlots < MAX_VIOLATION_SLOTS) {
                    add(
                        "Partial history: $availableSlots of $MAX_VIOLATION_SLOTS slots returned.",
                    )
                }
            },
        )
    }

    private fun decodeMode(payload: ByteArray): QtDecodedResponse {
        if (payload.size < MODE_RESPONSE_BYTES) {
            return malformed(
                heading = "Unit identity",
                expectation = "mode, unit type, and version bytes",
                actualBytes = payload.size,
            )
        }
        val status = payload[0].unsigned()
        val unitModel = KarrUnitModel.fromTypeByte(payload[1])
        val securityState = status.toSecurityState(MODE_ARMED_MASK)
        return QtDecodedResponse(
            heading = "Unit identity",
            lines = listOf(
                "Mode: ${
                    KarrDeviceMode
                        .fromStatusByte(payload[0])
                        .name
                        .lowercase()
                        .replaceFirstChar(Char::uppercase)
                        .replace('_', ' ')
                }",
                "Security: ${securityState.displayName}",
                "Unit type: ${unitModel.displayName}",
                "Unit version: ${payload[2].unsigned()}",
            ),
            securityState = securityState,
            unitModel = unitModel,
            unitVersion = payload[2].unsigned(),
        )
    }

    private fun malformed(
        heading: String,
        expectation: String,
        actualBytes: Int,
    ) = QtDecodedResponse(
        heading = heading,
        lines = listOf(
            "Unable to decode: expected $expectation; received $actualBytes payload bytes.",
        ),
    )

    private fun ByteArray.u16LittleEndian(offset: Int = 0): Int? {
        if (size < offset + 2) {
            return null
        }
        return this[offset].unsigned() or (this[offset + 1].unsigned() shl 8)
    }

    private fun ByteArray.u32LittleEndian(offset: Int): Long? {
        if (size < offset + 4) {
            return null
        }
        return (this[offset].unsigned().toLong()) or
            (this[offset + 1].unsigned().toLong() shl 8) or
            (this[offset + 2].unsigned().toLong() shl 16) or
            (this[offset + 3].unsigned().toLong() shl 24)
    }

    private fun Byte.unsigned(): Int = toInt() and 0xff

    private fun Int.toSecurityState(armedMask: Int): QtSecurityState =
        if (this and armedMask != 0) {
            QtSecurityState.ARMED
        } else {
            QtSecurityState.DISARMED
        }

    private fun Byte.hex(): String =
        unsigned().toString(16).padStart(2, '0').uppercase(Locale.US)

    private fun openClosed(
        value: Int?,
        mask: Int,
        active: String = "Open",
        inactive: String = "Closed",
    ): String = if (value != null && value and mask != 0) active else inactive

    private fun yesNo(value: Boolean): String = if (value) "Yes" else "No"

    private fun formatMillivolts(millivolts: Int): String =
        "${millivolts / 1000}.${(millivolts % 1000).toString().padStart(3, '0')} V"

    private fun triggerSourceName(source: Int): String = when (source) {
        0 -> "Shock"
        1 -> "Door"
        2 -> "Hood"
        3 -> "Trunk"
        4 -> "Driver door"
        5 -> "Front passenger door"
        6 -> "Rear driver door"
        7 -> "Rear passenger door"
        8 -> "Tilt"
        9 -> "App"
        10 -> "Panic"
        11 -> "Server"
        12 -> "Crash"
        else -> "Unknown trigger 0x${source.toString(16).padStart(2, '0').uppercase(Locale.US)}"
    }

    private fun formatElapsed(totalSeconds: Long): String {
        val days = totalSeconds / SECONDS_PER_DAY
        val hours = totalSeconds % SECONDS_PER_DAY / SECONDS_PER_HOUR
        val minutes = totalSeconds % SECONDS_PER_HOUR / SECONDS_PER_MINUTE
        return when {
            days > 0 -> "${days}d ${hours}h"
            hours > 0 -> "${hours}h ${minutes}m"
            minutes > 0 -> "${minutes}m"
            else -> "${totalSeconds}s"
        }
    }

    private const val FRONT_DRIVER_MASK = 0x01
    private const val VIN_LENGTH = 17
    private const val VIN_CHARACTERS = "ABCDEFGHJKLMNPRSTUVWXYZ0123456789"
    private const val FRONT_PASSENGER_MASK = 0x02
    private const val REAR_DRIVER_MASK = 0x04
    private const val REAR_PASSENGER_MASK = 0x08
    private const val HOOD_MASK = 0x10
    private const val TRUNK_MASK = 0x20
    private const val IGNITION_MASK = 0x40
    private const val TRUNK_SHUNT_MASK = 0x80
    private const val ARMED_MASK = 0x04
    private const val ARM_INHIBIT_MASK = 0x08
    private const val DISARM_INHIBIT_MASK = 0x10
    private const val STATE_BATTERY_OFFSET = 2
    private const val EXTENDED_STATE_BYTES = 23
    private const val STATE_LATITUDE_OFFSET = 15
    private const val STATE_LONGITUDE_OFFSET = 19
    private const val FIRMWARE_RESPONSE_BYTES = 2
    private const val VIOLATION_HEADER_BYTES = 4
    private const val VIOLATION_SLOT_BYTES = 5
    private const val MAX_VIOLATION_SLOTS = 12
    private const val NO_VIOLATION_SOURCE = 0xff
    private const val MODE_RESPONSE_BYTES = 3
    // QTAP's StartPage decodes the Read_Mode status byte as armed when bit 3 OR bit 7 is set
    // (Armed = ((Data[0] & 8) >> 3) | ((Data[0] & 0x80) >> 7)); the any-bit mask reproduces that,
    // so a unit that reports only the high bit is not mis-read as disarmed.
    private const val MODE_ARMED_MASK = 0x88
    private const val SETTINGS_RESPONSE_BYTES = 22
    private const val VIOLATION_INHIBIT_BYTES = 2
    private const val CAN_ERROR_FLAG_BYTES = 4
    private const val REMOTE_RECORD_BYTES = 5
    private const val MAX_REMOTE_SLOTS = 8
    private const val REMOTE_FLAGS_OFFSET = 4
    private const val REMOTE_ACTIVE_BIT = 0x01
    private const val REMOTE_BATTERY_LOW_BIT = 0x02

    // EnumQTInputs ordinals that HandleVehicleEvents expands with per-source detail.
    private const val INPUT_IGNITION = 0
    private const val INPUT_DOORS = 1
    private const val INPUT_DISARM = 2
    private const val INPUT_ARM = 4
    private const val INPUT_BUMP = 7
    private const val INPUT_VALET = 8
    private const val INPUT_BUS_SLEEP = 12
    private const val INPUT_BUS_ACTIVE = 13
    private const val COORDINATE_SCALE = 1_000_000.0
    private const val LATITUDE_OFFSET = 90.0
    private const val LONGITUDE_OFFSET = 180.0
    private const val SECONDS_PER_MINUTE = 60L
    private const val SECONDS_PER_HOUR = 60L * SECONDS_PER_MINUTE
    private const val SECONDS_PER_DAY = 24L * SECONDS_PER_HOUR
}
