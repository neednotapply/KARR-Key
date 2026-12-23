package com.karr.key.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QtSettingGroupsTest {
    @Test
    fun groupsEveryModelLayoutWithoutDroppingOrDuplicatingLines() {
        val models: List<KarrUnitModel?> = KarrUnitModel.known + null

        models.forEach { model ->
            // 23 bytes includes the optional trailing Blue-layout parking-light setting.
            listOf(CAPTURED_PAYLOAD, CAPTURED_PAYLOAD + 0x01.toByte()).forEach { payload ->
                val decoded = decodeSettings(payload, model)
                val groups = decoded.settingGroups!!
                val grouped = groups.flatMap { it.lines }

                assertTrue(groups.isNotEmpty())
                assertTrue(groups.all { it.lines.isNotEmpty() })
                assertEquals(decoded.lines.size, grouped.size)
                assertEquals(decoded.lines.sorted(), grouped.sorted())

                // Labels are known, unique, and in display order.
                val labels = groups.map { it.label }
                assertEquals(DISPLAY_ORDER.filter { it in labels }, labels)

                // Lines keep their decode order within each group.
                groups.forEach { group ->
                    assertEquals(decoded.lines.filter { it in group.lines }, group.lines)
                }

                // Only the unconfirmed-layout notice may fall into the catch-all.
                val other = groups.firstOrNull { it.label == "Other" }?.lines.orEmpty()
                assertTrue(other.all { it.startsWith("Some model-specific fields are hidden") })
            }
        }
    }

    @Test
    fun sectionsCapturedDr1SettingsAndLeavesFlatLinesUnchanged() {
        val decoded = decodeSettings(CAPTURED_PAYLOAD, KarrUnitModel.DR1_CAN)

        assertEquals(
            listOf(
                "Auto-lock with ignition: Off",
                "Auto-unlock with ignition: Off",
                "Passive arm locks doors: Yes",
                "Lock / unlock pulse: Double unlock",
                "Short pulse duration: 400 ms",
                "Confirmation chirp duration: 14 ms",
                "Shock sensor sensitivity: Level 10",
                "Borrowed Car Agreement (BCA) mode duration: 3 days",
                "Dealer arming: Passive after doors",
                "Auto-lock on Bluetooth disconnect: Off",
                "User arming: Active",
                "Arm / disarm tones: On",
                "Parking-light OEM trigger: Off",
                "Factory-alarm output duration: 3 seconds",
                "Arm / disarm trigger polarity: Active low",
                "User factory-alarm inhibit: Off",
                "Alarm output: Horn",
                "Unlock in user mode: Off",
                "Alarm color: Green",
            ),
            decoded.lines,
        )
        assertEquals(
            listOf(
                QtSettingGroup(
                    "Locking",
                    listOf(
                        "Auto-lock with ignition: Off",
                        "Auto-unlock with ignition: Off",
                        "Passive arm locks doors: Yes",
                        "Lock / unlock pulse: Double unlock",
                        "Short pulse duration: 400 ms",
                        "Auto-lock on Bluetooth disconnect: Off",
                        "Unlock in user mode: Off",
                    ),
                ),
                QtSettingGroup(
                    "Arming",
                    listOf(
                        "Borrowed Car Agreement (BCA) mode duration: 3 days",
                        "Dealer arming: Passive after doors",
                        "User arming: Active",
                        "Arm / disarm trigger polarity: Active low",
                    ),
                ),
                QtSettingGroup(
                    "Alarm & chirps",
                    listOf(
                        "Confirmation chirp duration: 14 ms",
                        "Arm / disarm tones: On",
                        "Parking-light OEM trigger: Off",
                        "Factory-alarm output duration: 3 seconds",
                        "User factory-alarm inhibit: Off",
                        "Alarm output: Horn",
                        "Alarm color: Green",
                    ),
                ),
                QtSettingGroup("Sensors & inputs", listOf("Shock sensor sensitivity: Level 10")),
            ),
            decoded.settingGroups,
        )
    }

    @Test
    fun leavesNonSettingsAndMalformedResponsesUngrouped() {
        assertNull(decodeSettings(ByteArray(3), KarrUnitModel.DR1_CAN).settingGroups)

        val specific = QtResponseDecoder.decode(
            packet(QtCommand.READ_SPECIFIC_SETTING, byteArrayOf(0x04, 0x02)),
            KarrUnitModel.DR1_CAN,
        )!!
        assertNull(specific.settingGroups)
    }

    @Test
    fun attachesParsedEditableSettingsForEveryRecoveredModel() {
        // A READ with a recovered layout exposes an editable snapshot that equals a direct parse,
        // so a no-hex editor can seed from the live read.
        val recovered = listOf(
            KarrUnitModel.QT6_CAN,
            KarrUnitModel.QT6_BLUE,
            KarrUnitModel.QT6_GREEN,
            KarrUnitModel.QT6_RED,
            KarrUnitModel.DR1_CAN,
        )
        recovered.forEach { model ->
            val decoded = decodeSettings(CAPTURED_PAYLOAD, model)
            assertNotNull("editable settings for ${model.displayName}", decoded.editableSettings)
            assertEquals(QtUnitSettings.parse(CAPTURED_PAYLOAD, model), decoded.editableSettings)
        }
    }

    @Test
    fun leavesEditableSettingsNullWhenLayoutUnknownOrResponseIsNotSettings() {
        // A model with no recovered layout stays read-only: grouped lines, but nothing to edit.
        assertNull(decodeSettings(CAPTURED_PAYLOAD, KarrUnitModel.DR2_ESP).editableSettings)
        // No model identified yet.
        assertNull(decodeSettings(CAPTURED_PAYLOAD, null).editableSettings)
        // A malformed (too-short) settings payload.
        assertNull(decodeSettings(ByteArray(3), KarrUnitModel.DR1_CAN).editableSettings)
        // A response that is not a settings read.
        val specific = QtResponseDecoder.decode(
            packet(QtCommand.READ_SPECIFIC_SETTING, byteArrayOf(0x04, 0x02)),
            KarrUnitModel.DR1_CAN,
        )!!
        assertNull(specific.editableSettings)
    }

    private fun decodeSettings(payload: ByteArray, model: KarrUnitModel?): QtDecodedResponse =
        QtResponseDecoder.decode(packet(QtCommand.READ_ALL_SETTINGS, payload), model)!!

    private fun packet(command: QtCommand, payload: ByteArray) = QtPacket(
        mode = ProtocolMode.ORIGINAL,
        commandCode = command.code,
        payload = payload,
    )

    private companion object {
        val DISPLAY_ORDER =
            listOf("Locking", "Arming", "Alarm & chirps", "Sensors & inputs", "Other")

        val CAPTURED_PAYLOAD = intArrayOf(
            0x00, 0x00, 0x01, 0x01, 0x02, 0x01, 0x01, 0x00,
            0x00, 0x00, 0x01, 0x02, 0x00, 0x00, 0x01, 0x00,
            0x00, 0x0A, 0x03, 0x00, 0x00, 0x00,
        ).let { values -> ByteArray(values.size) { values[it].toByte() } }
    }
}
