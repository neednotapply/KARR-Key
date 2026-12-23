package com.karr.key.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QtUnitSettingsFormTest {
    @Test
    fun fieldsMatchReadViewLabelsAndOrder() {
        SUPPORTED.forEach { model ->
            assertEquals(
                model.displayName,
                decode(model, fullPayload(model)).lines.map { it.substringBefore(": ") },
                seed(model).editableFields(model).map { it.label },
            )
        }
    }

    @Test
    fun blueWithoutTheTrailingByteReadsEverythingButTheParkingLight() {
        val model = KarrUnitModel.QT6_BLUE
        val fields = seed(model).editableFields(model)

        assertEquals("parkLightAsOemTrigger", fields.last().id)
        assertEquals(
            decode(model, CAPTURED_PAYLOAD).lines.map { it.substringBefore(": ") },
            fields.dropLast(1).map { it.label },
        )
    }

    @Test
    fun fieldSectionsMatchReadViewGroups() {
        SUPPORTED.forEach { model ->
            val groups = decode(model, fullPayload(model)).settingGroups!!
            seed(model).editableFields(model).forEach { field ->
                val group = groups.single { group ->
                    group.lines.any { it.substringBefore(": ") == field.label }
                }
                assertEquals(
                    "${model.displayName} ${field.label}",
                    group.label,
                    field.section.label,
                )
            }
        }
    }

    @Test
    fun everyFieldIsLive() {
        SUPPORTED.forEach { model -> assertEveryFieldLive(model, seed(model)) }
    }

    @Test
    fun everyFieldIsLiveOnCanWithBlueAlarmColor() {
        val payload = CAPTURED_PAYLOAD.copyOf().also { it[19] = 1 }
        val settings = QtUnitSettings.parse(payload, KarrUnitModel.QT6_CAN)!!
        assertEquals(QtAlarmColour.BLUE, settings.color)

        assertEveryFieldLive(KarrUnitModel.QT6_CAN, settings)
    }

    @Test
    fun switchingCanToBlueKeepsTheShownOutputDuration() {
        val model = KarrUnitModel.QT6_CAN
        val settings = seed(model)
        val color = settings.editableFields(model)
            .filterIsInstance<QtSettingField.Choice>()
            .single { it.id == "color" }

        val bytes = color.select(settings, QtAlarmColour.BLUE).serialize(model)!!

        assertEquals(settings.serialize(model)!![11], bytes[11])
    }

    @Test
    fun choicesReadAndSelectTheCurrentValue() {
        SUPPORTED.forEach { model ->
            val settings = seed(model)
            settings.editableFields(model).forEach { field ->
                val current = settings.property(field.id)
                when (field) {
                    is QtSettingField.Choice -> {
                        assertEquals(field.id, current, field.selected)
                        assertEquals(field.id, current, field.read(settings))
                        assertTrue(field.id, field.selected in field.options)
                    }
                    is QtSettingField.Number -> {
                        assertEquals(field.id, current, field.value)
                        assertEquals(field.id, 0, field.min)
                        assertEquals(
                            field.id,
                            if (field.id == "shockSensorSensitivity") 15 else 21,
                            field.max,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun everyOfferedOptionSurvivesWriteThenRead() {
        editorStates().forEach { (model, settings) ->
            settings.choices(model).forEach { field ->
                field.options.forEach { option ->
                    val payload = field.select(settings, option).serialize(model)!!
                    assertEquals(
                        "${model.displayName} ${field.id}",
                        option,
                        field.read(QtUnitSettings.parse(payload, model)!!),
                    )
                }
            }
        }
    }

    @Test
    fun onlyDiscardedOrUnselectableValuesAreWithheld() {
        editorStates().forEach { (model, settings) ->
            settings.choices(model).forEach { field ->
                val all: List<QtSettingValue> = field.selected.javaClass.enumConstants!!.toList()
                val withheld = EXPECTED_WITHHELD[model]?.get(field.id).orEmpty()

                assertTrue(field.id, all.containsAll(withheld))
                assertEquals(
                    "${model.displayName} ${field.id}",
                    all - withheld.toSet(),
                    field.options,
                )
                assertFalse(field.id, QtArmingTrigger.UNDEFINED_2 in field.options)
                assertTrue(field.id, field.selected in field.options)
            }
        }
    }

    @Test
    fun aReportedUnselectableTriggerStaysListedOnlyWhileItIsCurrent() {
        val payload = CAPTURED_PAYLOAD.copyOf().also { it[12] = 2 }
        listOf(KarrUnitModel.QT6_CAN, KarrUnitModel.DR1_CAN).forEach { model ->
            val settings = QtUnitSettings.parse(payload, model)!!
            val field = settings.choices(model).single { it.id == "armDisarmTriggers" }

            assertEquals(QtArmingTrigger.UNDEFINED_2, field.selected)
            assertEquals(QtArmingTrigger.entries.toList(), field.options)

            val changed = field.select(settings, QtArmingTrigger.ACTIVE_HIGH)
            assertFalse(
                QtArmingTrigger.UNDEFINED_2 in
                    changed.choices(model).single { it.id == "armDisarmTriggers" }.options,
            )
        }
    }

    @Test
    fun reapplyingCurrentValuesChangesNothing() {
        SUPPORTED.forEach { model ->
            val settings = seed(model)
            val reapplied = settings.editableFields(model).fold(settings) { acc, field ->
                when (field) {
                    is QtSettingField.Choice -> field.select(acc, field.selected)
                    is QtSettingField.Number -> field.set(acc, field.value)
                }
            }

            assertEquals(model.displayName, settings, reapplied)
            assertArrayEquals(settings.serialize(model), reapplied.serialize(model))
        }
    }

    @Test
    fun unsupportedModelsHaveNoFields() {
        (KarrUnitModel.known + KarrUnitModel.fromCode(0x0E)).filterNot { it in SUPPORTED }.forEach { model ->
            assertTrue(model.displayName, QtUnitSettings().editableFields(model).isEmpty())
        }
    }

    private fun assertEveryFieldLive(model: KarrUnitModel, settings: QtUnitSettings) {
        val unedited = settings.serialize(model)!!
        settings.editableFields(model).forEach { field ->
            val name = "${model.displayName} ${field.id}"
            when (field) {
                is QtSettingField.Choice -> {
                    assertArrayEquals(
                        name,
                        unedited,
                        field.select(settings, field.selected).serialize(model),
                    )
                    field.options.filter { it != field.selected }.forEach { option ->
                        assertFalse(
                            "$name $option",
                            unedited.contentEquals(
                                field.select(settings, option).serialize(model),
                            ),
                        )
                    }
                }
                is QtSettingField.Number -> {
                    assertArrayEquals(
                        name,
                        unedited,
                        field.set(settings, field.value).serialize(model),
                    )
                    assertFalse(
                        name,
                        field.set(settings, field.min).serialize(model)!!
                            .contentEquals(field.set(settings, field.max).serialize(model)),
                    )
                }
            }
        }
    }

    /** The captured state for every model, plus QT6 CAN with a blue alarm color. */
    private fun editorStates(): List<Pair<KarrUnitModel, QtUnitSettings>> {
        val bluePayload = CAPTURED_PAYLOAD.copyOf().also { it[19] = 1 }
        return SUPPORTED.map { it to seed(it) } +
            (KarrUnitModel.QT6_CAN to
                QtUnitSettings.parse(bluePayload, KarrUnitModel.QT6_CAN)!!)
    }

    private fun QtUnitSettings.choices(model: KarrUnitModel): List<QtSettingField.Choice> =
        editableFields(model).filterIsInstance<QtSettingField.Choice>()

    private fun seed(model: KarrUnitModel): QtUnitSettings =
        QtUnitSettings.parse(CAPTURED_PAYLOAD, model)!!

    /** The Blue read view lists its parking-light setting only when byte 22 is present. */
    private fun fullPayload(model: KarrUnitModel): ByteArray =
        if (model == KarrUnitModel.QT6_BLUE) CAPTURED_PAYLOAD + 0x00.toByte() else CAPTURED_PAYLOAD

    private fun decode(model: KarrUnitModel, payload: ByteArray): QtDecodedResponse =
        QtResponseDecoder.decode(
            QtPacket(
                mode = ProtocolMode.ORIGINAL,
                commandCode = QtCommand.READ_ALL_SETTINGS.code,
                payload = payload,
            ),
            model,
        )!!

    /** The [QtUnitSettings] property named [id], read through its Java getter. */
    private fun QtUnitSettings.property(id: String): Any? =
        javaClass.getMethod("get" + id.replaceFirstChar(Char::uppercaseChar)).invoke(this)

    private companion object {
        val SUPPORTED = listOf(
            KarrUnitModel.QT6_CAN,
            KarrUnitModel.QT6_BLUE,
            KarrUnitModel.QT6_GREEN,
            KarrUnitModel.QT6_RED,
            KarrUnitModel.DR1_CAN,
        )

        private val CAN_OR_DR_WITHHELD: Map<String, List<QtSettingValue>> = mapOf(
            "color" to listOf(QtAlarmColour.RED),
            "factoryAlarmOutputDuration" to listOf(QtFactoryAlarmOutputTime.NOT_AVAILABLE),
            "armDisarmTriggers" to listOf(QtArmingTrigger.UNDEFINED_2),
        )

        /** Field id to the enum entries not offered; every other field offers its full enum. */
        val EXPECTED_WITHHELD: Map<KarrUnitModel, Map<String, List<QtSettingValue>>> = mapOf(
            KarrUnitModel.QT6_CAN to CAN_OR_DR_WITHHELD,
            KarrUnitModel.DR1_CAN to CAN_OR_DR_WITHHELD,
            KarrUnitModel.QT6_BLUE to mapOf(
                "oemTriggerDuration" to listOf(QtOemTriggerTime.NOT_AVAILABLE),
                "armDisarmTriggers" to listOf(QtArmingTrigger.UNDEFINED_2),
            ),
            KarrUnitModel.QT6_GREEN to mapOf(
                "factoryAlarmOutputDuration" to listOf(QtFactoryAlarmOutputTime.NOT_AVAILABLE),
            ),
        )

        val CAPTURED_PAYLOAD = intArrayOf(
            0x00, 0x00, 0x01, 0x01, 0x02, 0x01, 0x01, 0x00,
            0x00, 0x00, 0x01, 0x02, 0x00, 0x00, 0x01, 0x00,
            0x00, 0x0A, 0x03, 0x00, 0x00, 0x00,
        ).let { values -> ByteArray(values.size) { values[it].toByte() } }
    }
}
