package com.karr.key.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QtUnitSettingsWritePatchTest {
    /** Synthetic 22-byte payload with non-zero values at offsets DR1 CAN does not model. */
    private fun payload(vararg overrides: Pair<Int, Int>, size: Int = 22): ByteArray {
        val values = intArrayOf(
            0, 0, 1, 1, 2, 1, 1, 0, 0x05, 0x01, 1, 2, 0, 0, 1, 0x02, 0, 10, 3, 0, 0, 0,
        ).copyOf(size)
        overrides.forEach { (offset, value) -> values[offset] = value }
        return ByteArray(size) { values[it].toByte() }
    }

    private fun parse(bytes: ByteArray, model: KarrUnitModel) =
        checkNotNull(QtUnitSettings.parse(bytes, model))

    private fun patch(
        baseline: ByteArray,
        model: KarrUnitModel,
        edit: (QtUnitSettings) -> QtUnitSettings,
    ): ByteArray {
        val seed = parse(baseline, model)
        return checkNotNull(QtUnitSettings.writePatch(baseline, seed, edit(seed), model))
    }

    private fun changedOffsets(
        baseline: ByteArray,
        model: KarrUnitModel,
        edit: (QtUnitSettings) -> QtUnitSettings,
    ): List<Int> {
        val seed = parse(baseline, model)
        return QtUnitSettings.writePatchChangedOffsets(baseline, seed, edit(seed), model)
    }

    @Test
    fun `DR1 CAN keeps unmodeled bytes that serialize would zero`() {
        val model = KarrUnitModel.DR1_CAN
        val baseline = payload()
        val seed = parse(baseline, model)
        val edited = seed.copy(shockSensorSensitivity = 4)

        val out = patch(baseline, model) { edited }

        assertArrayEquals(payload(17 to 4), out)
        assertEquals(listOf(17), changedOffsets(baseline, model) { edited })
        // The whole-form payload is what would have clobbered them.
        val whole = checkNotNull(edited.serialize(model))
        assertEquals(listOf(0, 0, 0), listOf(8, 9, 15).map { whole[it].toInt() })
    }

    @Test
    fun `a clamped value survives unless its field is edited`() {
        val model = KarrUnitModel.QT6_CAN
        val baseline = payload(19 to QtAlarmColour.RED.code)

        assertEquals(2, patch(baseline, model) { it.copy(shockSensorSensitivity = 4) }[19].toInt())

        val recolored = patch(baseline, model) { it.copy(color = QtAlarmColour.GREEN) }
        assertEquals(QtAlarmColour.GREEN.code, recolored[19].toInt())
    }

    @Test
    fun `an unchanged edit reproduces the baseline on every layout`() {
        val models = listOf(
            KarrUnitModel.QT6_CAN,
            KarrUnitModel.QT6_BLUE,
            KarrUnitModel.QT6_GREEN,
            KarrUnitModel.QT6_RED,
            KarrUnitModel.DR1_CAN,
        )
        // Out-of-range and unknown values that a whole-form serialize would rewrite.
        val baseline = payload(11 to 9, 17 to 200, 18 to 99, 19 to 7)
        models.forEach { model ->
            assertArrayEquals(model.displayName, baseline, patch(baseline, model) { it })
            assertEquals(model.displayName, emptyList<Int>(), changedOffsets(baseline, model) { it })
        }
    }

    @Test
    fun `trailing bytes the layout does not emit are kept`() {
        val baseline = payload(22 to 0x55, 23 to 0x66, size = 24)

        val out = patch(baseline, KarrUnitModel.DR1_CAN) { it.copy(bcaModeDays = 7) }

        assertArrayEquals(payload(18 to 7, 22 to 0x55, 23 to 0x66, size = 24), out)
    }

    @Test
    fun `QT6 BLUE grows to 23 bytes when the parking light changes`() {
        val baseline = payload()

        val out = patch(baseline, KarrUnitModel.QT6_BLUE) {
            it.copy(parkLightAsOemTrigger = QtOnOff.ON)
        }

        assertEquals(23, out.size)
        assertEquals(QtOnOff.ON.code, out[22].toInt())
        assertArrayEquals(baseline, out.copyOf(22))
        assertEquals(
            listOf(22),
            changedOffsets(baseline, KarrUnitModel.QT6_BLUE) {
                it.copy(parkLightAsOemTrigger = QtOnOff.ON)
            },
        )
    }

    @Test
    fun `QT6 BLUE stays at 22 bytes when another field changes`() {
        val out = patch(payload(), KarrUnitModel.QT6_BLUE) { it.copy(shockSensorSensitivity = 4) }

        assertArrayEquals(payload(17 to 4), out)
    }

    @Test
    fun `no patch for an unsupported model or a short baseline`() {
        val seed = QtUnitSettings()
        val unsupported = KarrUnitModel.known.first { seed.serialize(it) == null }

        assertNull(QtUnitSettings.writePatch(payload(), seed, seed, unsupported))
        assertNull(
            QtUnitSettings.writePatch(payload(size = 21), seed, seed, KarrUnitModel.DR1_CAN),
        )
    }

    @Test
    fun `verification reports identical, different and missing re-reads`() {
        val sent = payload()

        assertEquals(SettingsWriteVerification.VERIFIED, verifySettingsWrite(sent, payload()))
        assertEquals(SettingsWriteVerification.DIFFERS, verifySettingsWrite(sent, payload(17 to 4)))
        assertEquals(listOf(17), settingsByteDiff(sent, payload(17 to 4)))
        assertEquals(listOf(22), settingsByteDiff(sent, payload(size = 23)))
        assertEquals(SettingsWriteVerification.UNKNOWN, verifySettingsWrite(sent, null))
        assertEquals(
            "Re-read matches what was written.",
            settingsWriteVerificationMessage(sent, payload()),
        )
        assertEquals("Could not re-read to verify.", settingsWriteVerificationMessage(sent, null))
    }

    @Test
    fun `writing needs a supported model in User or Valet mode`() {
        val model = KarrUnitModel.DR1_CAN
        KarrDeviceMode.values().forEach { mode ->
            val allowed = mode == KarrDeviceMode.USER || mode == KarrDeviceMode.VALET
            assertEquals(
                mode.name,
                if (allowed) null else "Switch to User or Valet mode to write settings.",
                settingsWriteBlockReason(model, mode),
            )
        }
        assertEquals(
            "Switch to User or Valet mode to write settings.",
            settingsWriteBlockReason(model, null),
        )
        assertEquals(
            "Writing settings is not supported for this unit model.",
            settingsWriteBlockReason(null, KarrDeviceMode.USER),
        )
    }
}
