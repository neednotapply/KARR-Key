package com.karr.key.ui

import com.karr.key.core.Capability
import com.karr.key.core.Session
import com.karr.key.core.UserRole
import com.karr.key.protocol.KarrDeviceMode
import com.karr.key.protocol.KarrUnitModel
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtCommandLayer
import com.karr.key.protocol.ViolationInhibitInput
import com.karr.key.protocol.profile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandConsolePayloadTest {
    private val fullAccess = Session(
        displayName = "Test",
        roles = UserRole.entries.toSet(),
        capabilities = Capability.entries.toSet(),
    )

    @Test
    fun consoleExcludesOperationsByCommandIdentity() {
        val operationCommands = setOf(QtCommand.READ_STATE, QtCommand.VEHICLE_CONTROL)

        val commands = commandConsoleCommands(operationCommands)

        assertTrue(QtCommand.READ_STATE !in commands)
        assertTrue(QtCommand.VEHICLE_CONTROL !in commands)
        assertTrue(QtCommand.READ_VIN in commands)
    }

    @Test
    fun defaultConsoleHasNoCommandAlreadyListedInOperations() {
        val operationCommands = listableOperations().map { operation -> operation.command }.toSet()

        assertTrue(commandConsoleCommands().none(operationCommands::contains))
        assertTrue(QtCommand.READ_SPECIFIC_SETTING !in commandConsoleCommands())
    }

    @Test
    fun consoleExcludesUnitEmittedProtocolResponses() {
        val commands = commandConsoleCommands(emptySet())

        assertTrue(commands.none { command -> command.profile.layer == QtCommandLayer.PROTOCOL })
        assertTrue(QtCommand.ACK_OK !in commands)
        assertTrue(QtCommand.ACK_ERROR !in commands)
        assertTrue(QtCommand.CAN_MESSAGE !in commands)
    }

    @Test
    fun consoleSuppressesCommandsCoveredElsewhere() {
        val commands = commandConsoleCommands()

        listOf(
            QtCommand.WRITE_ALL_SETTINGS,
            QtCommand.WRITE_VIOLATION_INHIBIT,
            QtCommand.ALARM_TRIGGER,
            QtCommand.DISCONNECT_BT,
            QtCommand.PROVIDE_AUTH,
        ).forEach { command -> assertTrue("$command should be suppressed", command !in commands) }
        // SNOW_MODE is a curated operation now, so the console no longer lists it.
        assertTrue(QtCommand.SNOW_MODE !in commands)
        // BUS_STATE and GMLAN_TIMING_READ are classified but have neither a recovered caller nor
        // hardware confirmation, so they are not guided operations; the console is their only surface.
        assertTrue(QtCommand.BUS_STATE in commands)
        assertTrue(QtCommand.GMLAN_TIMING_READ in commands)
        assertEquals(32, commands.size)
    }

    @Test
    fun researchedPayloadsExposeOnlyObservedNonDestructiveOptions() {
        assertTrue(QtCommand.READ_SPECIFIC_SETTING !in researchedConsolePayloads)
        // LEARN_DOORS is a curated operation now, so it has no console preset or console entry.
        assertTrue(QtCommand.LEARN_DOORS !in researchedConsolePayloads)
        assertTrue(QtCommand.LEARN_DOORS !in commandConsoleCommands())
        // REMOTE_TEST_MODE is a curated operation now too.
        assertTrue(QtCommand.REMOTE_TEST_MODE !in researchedConsolePayloads)
        assertTrue(QtCommand.REMOTE_TEST_MODE !in commandConsoleCommands())
        assertTrue(QtCommand.SET_SECURE_KEY !in researchedConsolePayloads)
        assertTrue(QtCommand.READ_REGISTER !in researchedConsolePayloads)
        assertTrue(QtCommand.WRITE_SPECIFIC_SETTING !in researchedConsolePayloads)
    }

    @Test
    fun curatedModeGatedActionResolvesOnlyKnownModeGatedCommands() {
        // BUMP_TEST 01 maps to the installer-mode-only bump-test operation, so it is drivable.
        val gated = curatedModeGatedAction(
            QtCommand.BUMP_TEST,
            byteArrayOf(0x01),
            fullAccess,
            KarrUnitModel.DR1_CAN,
            KarrDeviceMode.USER,
        )
        assertTrue(gated != null && gated.modeRequirement != null)

        // A plain read has no mode requirement, so there is nothing to drive.
        assertNull(
            curatedModeGatedAction(
                QtCommand.READ_STATE,
                ByteArray(0),
                fullAccess,
                KarrUnitModel.DR1_CAN,
                KarrDeviceMode.USER,
            ),
        )

        // A raw command with no matching recovered operation resolves to nothing.
        assertNull(
            curatedModeGatedAction(
                QtCommand.BOOTLOAD_ENTER,
                ByteArray(0),
                fullAccess,
                KarrUnitModel.DR1_CAN,
                KarrDeviceMode.USER,
            ),
        )
    }

    @Test
    fun compatLineTagsModelModeCommandOutcomeAndPayload() {
        assertEquals(
            "DR1 CAN / User | READ_VIN(0x23) | ACCEPTED rx=READ_VIN 17B | tx=-",
            compatLogLine(
                KarrUnitModel.DR1_CAN,
                KarrDeviceMode.USER,
                QtCommand.READ_VIN,
                ByteArray(0),
                "ACCEPTED rx=READ_VIN 17B",
            ),
        )
        assertEquals(
            "QT6 CAN / Installer | VEHICLE_CONTROL(0x18) | REJECTED code=0x05 | tx=0A",
            compatLogLine(
                KarrUnitModel.QT6_CAN,
                KarrDeviceMode.INSTALLER,
                QtCommand.VEHICLE_CONTROL,
                byteArrayOf(0x0A),
                "REJECTED code=0x05",
            ),
        )
    }

    @Test
    fun compatLineFallsBackWhenModelOrModeIsUnknown() {
        assertEquals(
            "UNKNOWN-MODEL / ? | READ_STATE(0x21) | NO_RESPONSE | tx=-",
            compatLogLine(null, null, QtCommand.READ_STATE, ByteArray(0), "NO_RESPONSE"),
        )
    }

    @Test
    fun blankInputIsAnEmptyPayload() {
        assertArrayEquals(ByteArray(0), bytesOf("   "))
    }

    @Test
    fun spaceSeparatedHexParses() {
        assertArrayEquals(byteArrayOf(0x01, 0x1E), bytesOf("01 1E"))
    }

    @Test
    fun continuousAndPrefixedFormsAreEquivalent() {
        val expected = byteArrayOf(0x01, 0x1E)
        assertArrayEquals(expected, bytesOf("011E"))
        assertArrayEquals(expected, bytesOf("0x01, 0x1e"))
    }

    @Test
    fun fullByteRangeRoundTrips() {
        assertArrayEquals(byteArrayOf(0x00, 0xFF.toByte(), 0x80.toByte()), bytesOf("00 ff 80"))
    }

    @Test
    fun oddLengthTokenIsRejected() {
        val result = parseHexPayload("123")
        assertTrue(result is HexPayload.Invalid)
    }

    @Test
    fun nonHexIsRejected() {
        val result = parseHexPayload("zz")
        assertTrue(result is HexPayload.Invalid)
    }

    @Test
    fun oversizePayloadIsRejected() {
        val huge = "00".repeat(65_535)
        val result = parseHexPayload(huge)
        assertTrue(result is HexPayload.Invalid)
    }

    @Test
    fun blankPayloadInhibitsNothing() {
        assertTrue(violationInhibitSelection("", KarrUnitModel.DR1_CAN).isEmpty())
    }

    @Test
    fun togglingTiltSetsTheHighByte() {
        val result = violationInhibitToggle("", ViolationInhibitInput.TILT, KarrUnitModel.DR1_CAN)

        assertArrayEquals(byteArrayOf(0x00, 0x01), bytesOf(result))
        assertEquals(
            setOf(ViolationInhibitInput.TILT),
            violationInhibitSelection(result, KarrUnitModel.DR1_CAN),
        )
    }

    @Test
    fun driverDoorBitFollowsTheUnitModel() {
        val input = ViolationInhibitInput.DRIVER_DOOR

        assertArrayEquals(
            byteArrayOf(0x10, 0x00),
            bytesOf(violationInhibitToggle("", input, KarrUnitModel.QT6_CAN)),
        )
        assertArrayEquals(
            byteArrayOf(0x02, 0x00),
            bytesOf(violationInhibitToggle("", input, KarrUnitModel.DR1_CAN)),
        )
    }

    @Test
    fun togglingAnInputTwiceClearsIt() {
        val model = KarrUnitModel.DR1_CAN
        val once = violationInhibitToggle("", ViolationInhibitInput.HOOD, model)
        val twice = violationInhibitToggle(once, ViolationInhibitInput.HOOD, model)

        assertTrue(violationInhibitSelection(twice, model).isEmpty())
    }

    private fun bytesOf(text: String): ByteArray {
        val result = parseHexPayload(text)
        assertTrue("Expected valid payload for \"$text\" but got $result", result is HexPayload.Bytes)
        return (result as HexPayload.Bytes).value
    }
}
