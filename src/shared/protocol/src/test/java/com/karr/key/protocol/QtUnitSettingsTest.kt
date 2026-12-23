package com.karr.key.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class QtUnitSettingsTest {

    @Test
    fun canBytesRoundTrip() = assertBytesRoundTrip(
        KarrUnitModel.QT6_CAN,
        bytes(1, 1, 0, 2, 2, 2, 1, 1, J, J, 2, 2, 1, 1, 0, J, 1, 15, 21, 0, 1, 1),
        CAN_DR_OFFSETS,
    )

    @Test
    fun drBytesRoundTrip() = assertBytesRoundTrip(
        KarrUnitModel.DR1_CAN,
        bytes(1, 0, 1, 0, 1, 0, 0, 1, J, J, 0, 0, 2, 1, 1, J, 1, 7, 9, 1, 1, 0),
        CAN_DR_OFFSETS,
    )

    @Test
    fun blueBytesRoundTrip() = assertBytesRoundTrip(
        KarrUnitModel.QT6_BLUE,
        bytes(1, 1, 1, 2, 2, 2, 1, 1, 1, 1, 2, 3, 1, 1, 1, 2, 1, 15, 21, 2, 1, 1, 1),
        (0..22).toSet(),
    )

    @Test
    fun greenBytesRoundTrip() = assertBytesRoundTrip(
        KarrUnitModel.QT6_GREEN,
        bytes(1, 1, 1, J, 2, 2, J, J, J, 1, 2, 2, J, J, J, J, J, 15, 21, J, 1, 1),
        setOf(0, 1, 2, 4, 5, 9, 10, 11, 17, 18, 20, 21),
    )

    @Test
    fun redBytesRoundTrip() = assertBytesRoundTrip(
        KarrUnitModel.QT6_RED,
        bytes(1, 1, 1, 2, 2, 2, 1, 1, 1, 1, 2, J, J, J, 1, 2, J, 15, 21, J, 1, 1),
        (0..10).toSet() + setOf(14, 15, 17, 18, 20, 21),
    )

    @Test
    fun capturedPayloadRoundTripsOnEveryModel() {
        SUPPORTED.forEach { model ->
            val serialized = QtUnitSettings.parse(CAPTURED_PAYLOAD, model)!!.serialize(model)!!
            val expected = when (model) {
                KarrUnitModel.QT6_BLUE -> CAPTURED_PAYLOAD.copyOf(23).also {
                    // Blue writes a 23rd byte; a 22-byte read leaves parking lights off.
                    it[22] = 0
                }
                KarrUnitModel.QT6_GREEN -> CAPTURED_PAYLOAD.zeroedAt(3, 6, 14)
                KarrUnitModel.QT6_RED -> CAPTURED_PAYLOAD.zeroedAt(11)
                else -> CAPTURED_PAYLOAD
            }
            assertArrayEquals(model.displayName, expected, serialized)
        }
    }

    @Test
    fun canObjectRoundTrips() = assertObjectRoundTrip(
        KarrUnitModel.QT6_CAN,
        canOrDrSample().copy(parkLightAsOemTrigger = QtOnOff.ON),
    )

    @Test
    fun blueColouredCanObjectRoundTripsThroughOemTriggerDuration() = assertObjectRoundTrip(
        KarrUnitModel.QT6_CAN,
        canOrDrSample().copy(
            color = QtAlarmColour.BLUE,
            oemTriggerDuration = QtOemTriggerTime.SEC_2,
            factoryAlarmOutputDuration = QtFactoryAlarmOutputTime.SEC_2,
        ),
    )

    @Test
    fun drObjectRoundTrips() = assertObjectRoundTrip(
        KarrUnitModel.DR1_CAN,
        canOrDrSample().copy(parkLightOemTrigger = QtOnOff.ON),
    )

    @Test
    fun blueObjectRoundTrips() = assertObjectRoundTrip(
        KarrUnitModel.QT6_BLUE,
        commonSample().copy(
            userArmType = QtUserArmType.PASSIVE_AFTER_TIMER,
            armDisarmTones = QtOnOff.ON,
            activeLowTrunk = QtOnOff.ON,
            trunkShuntTriggerState = QtTrunkShuntTrigger.NEGATIVE,
            activeLowDoors = QtOnOff.ON,
            armDisarmSensitivity = QtArmDisarmSensitivity.V4_5,
            armDisarmTriggers = QtArmingTrigger.ACTIVE_HIGH,
            inhibitOptions = QtInhibitMode.ACTIVE_GROUND,
            triggerType = QtAlarmOutput.HORN,
            domeLightFade = QtDomeLightFade.LEARN,
            unlockInUserMode = QtOnOff.ON,
            oemTriggerDuration = QtOemTriggerTime.SEC_3,
            parkLightAsOemTrigger = QtOnOff.ON,
        ),
    )

    @Test
    fun greenObjectRoundTrips() = assertObjectRoundTrip(
        KarrUnitModel.QT6_GREEN,
        commonSample().copy(
            activeLowDoors = QtOnOff.ON,
            factoryAlarmOutputDuration = QtFactoryAlarmOutputTime.SEC_3,
        ),
    )

    @Test
    fun redObjectRoundTrips() = assertObjectRoundTrip(
        KarrUnitModel.QT6_RED,
        commonSample().copy(
            userArmType = QtUserArmType.ACTIVE,
            armDisarmTones = QtOnOff.ON,
            activeLowTrunk = QtOnOff.ON,
            stepUnlock = QtOnOff.ON,
            activeLowDoors = QtOnOff.ON,
            triggerType = QtAlarmOutput.HORN,
            domeLightFade = QtDomeLightFade.SECONDS_5,
        ),
    )

    @Test
    fun fieldsLandAtRecoveredOffsets() {
        val settings = QtUnitSettings(
            shockSensorSensitivity = 12,
            color = QtAlarmColour.RED,
            dealerArmType = QtDealerArmType.PASSIVE_AFTER_TIMER,
            oemTriggerDuration = QtOemTriggerTime.SEC_3,
            stepUnlock = QtOnOff.ON,
            parkLightAsOemTrigger = QtOnOff.ON,
        )

        val can = settings.serialize(KarrUnitModel.QT6_CAN)!!
        assertEquals(22, can.size)
        assertEquals(12, can[17].toInt())
        assertEquals(2, can[19].toInt())
        assertEquals(1, can[20].toInt())
        assertEquals(1, can[7].toInt())

        val blue = settings.serialize(KarrUnitModel.QT6_BLUE)!!
        assertEquals(23, blue.size)
        assertEquals(2, blue[19].toInt())
        assertEquals(1, blue[22].toInt())

        assertEquals(1, settings.serialize(KarrUnitModel.QT6_RED)!![8].toInt())
        assertEquals(22, settings.serialize(KarrUnitModel.QT6_GREEN)!!.size)
        // DR reads its own park-light field, which is still off.
        assertEquals(0, settings.serialize(KarrUnitModel.DR1_CAN)!![7].toInt())
    }

    @Test
    fun blueColouredCanDerivesOutputByteFromOemTriggerButDrDoesNot() {
        val settings = QtUnitSettings(
            color = QtAlarmColour.BLUE,
            oemTriggerDuration = QtOemTriggerTime.SEC_1,
            factoryAlarmOutputDuration = QtFactoryAlarmOutputTime.SEC_3,
        )

        // sec_1 is ordinal 1 in the output-duration enum but 0 in the OEM enum.
        assertEquals(1, settings.serialize(KarrUnitModel.QT6_CAN)!![11].toInt())
        assertEquals(2, settings.serialize(KarrUnitModel.DR1_CAN)!![11].toInt())
    }

    @Test
    fun outOfRangeBytesClampLikeTheRecoveredReaders() {
        val payload = ByteArray(23) { 0xff.toByte() }
        val common = QtUnitSettings(
            passiveArmWithLock = QtPassiveArmLock.LOCK,
            lockUnlockDuration = QtLockDuration.SHORT_PULSE,
            shortLockUnlockDuration = QtShortLockTime.MS_400,
            chirpDuration = QtChirpDuration.MS_14,
            shockSensorSensitivity = 8,
            bcaModeDays = 3,
        )
        val canOrDr = common.copy(
            userArmType = QtUserArmType.ACTIVE,
            armDisarmTones = QtOnOff.ON,
            factoryAlarmOutputDuration = QtFactoryAlarmOutputTime.SEC_1,
            triggerType = QtAlarmOutput.HORN,
            color = QtAlarmColour.BLUE,
        )

        assertEquals(
            canOrDr.copy(parkLightAsOemTrigger = QtOnOff.ON),
            QtUnitSettings.parse(payload, KarrUnitModel.QT6_CAN),
        )
        assertEquals(
            canOrDr.copy(parkLightOemTrigger = QtOnOff.ON),
            QtUnitSettings.parse(payload, KarrUnitModel.DR1_CAN),
        )
        assertEquals(
            common.copy(
                userArmType = QtUserArmType.ACTIVE,
                armDisarmTones = QtOnOff.ON,
                activeLowTrunk = QtOnOff.ON,
                trunkShuntTriggerState = QtTrunkShuntTrigger.NEGATIVE,
                activeLowDoors = QtOnOff.ON,
                armDisarmSensitivity = QtArmDisarmSensitivity.V6,
                triggerType = QtAlarmOutput.HORN,
            ),
            QtUnitSettings.parse(payload, KarrUnitModel.QT6_BLUE),
        )
        assertEquals(
            common.copy(
                activeLowDoors = QtOnOff.ON,
                factoryAlarmOutputDuration = QtFactoryAlarmOutputTime.SEC_1,
            ),
            QtUnitSettings.parse(payload, KarrUnitModel.QT6_GREEN),
        )
        assertEquals(
            common.copy(
                userArmType = QtUserArmType.ACTIVE,
                armDisarmTones = QtOnOff.ON,
                activeLowTrunk = QtOnOff.ON,
                stepUnlock = QtOnOff.ON,
                activeLowDoors = QtOnOff.ON,
                triggerType = QtAlarmOutput.HORN,
            ),
            QtUnitSettings.parse(payload, KarrUnitModel.QT6_RED),
        )
    }

    @Test
    fun parsedValuesAgreeWithTheShippedReadDecoder() {
        listOf(KarrUnitModel.QT6_CAN, KarrUnitModel.DR1_CAN).forEach { model ->
            val s = QtUnitSettings.parse(CAPTURED_PAYLOAD, model)!!
            val names = QtUnitSettingNames
            val parkLight = if (model == KarrUnitModel.DR1_CAN) {
                "${names.PARK_LIGHT_OEM_TRIGGER}: ${s.parkLightOemTrigger.label}"
            } else {
                "${names.PARK_LIGHT_AS_OEM_TRIGGER}: ${s.parkLightAsOemTrigger.label}"
            }
            val expected = listOf(
                "${names.AUTO_LOCK_WITH_IGNITION}: ${s.autoLockWithIgnition.label}",
                "${names.AUTO_UNLOCK_WITH_IGNITION}: ${s.autoUnlockWithIgnition.label}",
                "${names.PASSIVE_ARM_WITH_LOCK}: ${s.passiveArmWithLock.label}",
                "${names.LOCK_UNLOCK_DURATION}: ${s.lockUnlockDuration.label}",
                "${names.SHORT_LOCK_UNLOCK_DURATION}: ${s.shortLockUnlockDuration.label}",
                "${names.CHIRP_DURATION}: ${s.chirpDuration.label}",
                "${names.SHOCK_SENSOR_SENSITIVITY}: Level ${s.shockSensorSensitivity}",
                "${names.BCA_MODE_DAYS}: ${s.bcaModeDays} days",
                "${names.DEALER_ARM_TYPE}: ${s.dealerArmType.label}",
                "${names.AUTO_LOCK_ON_BT_DISCONNECT}: ${s.autoLockOnBtDisconnect.label}",
                "${names.USER_ARM_TYPE}: ${s.userArmType.label}",
                "${names.ARM_DISARM_TONES}: ${s.armDisarmTones.label}",
                parkLight,
                "${names.FACTORY_ALARM_OUTPUT_DURATION}: ${s.factoryAlarmOutputDuration.label}",
                "${names.ARM_DISARM_TRIGGERS}: ${s.armDisarmTriggers.label}",
                "${names.USER_FACTORY_ALARM_INHIBIT}: ${s.userFactoryAlarmInhibit.label}",
                "${names.TRIGGER_TYPE}: ${s.triggerType.label}",
                "${names.UNLOCK_IN_USER_MODE}: ${s.unlockInUserMode.label}",
                "${names.COLOR}: ${s.color.label}",
            )
            val decoded = QtResponseDecoder.decode(
                QtPacket(
                    mode = ProtocolMode.ORIGINAL,
                    commandCode = QtCommand.READ_ALL_SETTINGS.code,
                    payload = CAPTURED_PAYLOAD,
                ),
                model,
            )!!

            assertEquals(expected, decoded.lines)
        }
    }

    @Test
    fun rejectsShortPayloads() {
        SUPPORTED.forEach { model ->
            assertNull(QtUnitSettings.parse(ByteArray(21), model))
            assertNotNull(QtUnitSettings.parse(ByteArray(22), model))
        }
    }

    @Test
    fun unsupportedModelsHaveNoLayout() {
        listOf(
            KarrUnitModel.VW_PROGRAMMER,
            KarrUnitModel.CIU,
            KarrUnitModel.DR2_ESP,
            KarrUnitModel.QT7_GREEN,
            KarrUnitModel.fromCode(0x0f),
        ).forEach { model ->
            assertNull(QtUnitSettings().serialize(model))
            assertNull(QtUnitSettings.parse(CAPTURED_PAYLOAD, model))
        }
    }

    @Test
    fun rejectsOutOfRangeNumbers() {
        assertThrows(IllegalArgumentException::class.java) {
            QtUnitSettings(shockSensorSensitivity = 16)
        }
        assertThrows(IllegalArgumentException::class.java) { QtUnitSettings(bcaModeDays = 22) }
    }

    private fun assertBytesRoundTrip(model: KarrUnitModel, original: ByteArray, defined: Set<Int>) {
        val serialized = QtUnitSettings.parse(original, model)!!.serialize(model)!!

        assertEquals(original.size, serialized.size)
        original.indices.forEach { offset ->
            val expected = if (offset in defined) original[offset] else 0.toByte()
            assertEquals("${model.displayName} offset $offset", expected, serialized[offset])
        }
    }

    private fun assertObjectRoundTrip(model: KarrUnitModel, settings: QtUnitSettings) {
        assertEquals(settings, QtUnitSettings.parse(settings.serialize(model)!!, model))
    }

    private fun commonSample() = QtUnitSettings(
        autoLockWithIgnition = QtOnOff.ON,
        autoUnlockWithIgnition = QtOnOff.ON,
        passiveArmWithLock = QtPassiveArmLock.LOCK,
        lockUnlockDuration = QtLockDuration.DOUBLE_UNLOCK,
        shortLockUnlockDuration = QtShortLockTime.MS_800,
        chirpDuration = QtChirpDuration.MS_55,
        shockSensorSensitivity = 11,
        bcaModeDays = 14,
        dealerArmType = QtDealerArmType.PASSIVE_AFTER_TIMER,
        autoLockOnBtDisconnect = QtOnOff.ON,
    )

    private fun canOrDrSample() = commonSample().copy(
        userArmType = QtUserArmType.PASSIVE_AFTER_TIMER,
        armDisarmTones = QtOnOff.ON,
        factoryAlarmOutputDuration = QtFactoryAlarmOutputTime.SEC_3,
        armDisarmTriggers = QtArmingTrigger.ACTIVE_HIGH,
        userFactoryAlarmInhibit = QtOnOff.ON,
        triggerType = QtAlarmOutput.HORN,
        unlockInUserMode = QtOnOff.ON,
    )

    private fun ByteArray.zeroedAt(vararg offsets: Int): ByteArray =
        copyOf().also { copy -> offsets.forEach { copy[it] = 0 } }

    private companion object {
        /** Filler for offsets a layout ignores, so zero-filling is observable. */
        const val J = 0x5a

        val SUPPORTED = listOf(
            KarrUnitModel.QT6_CAN,
            KarrUnitModel.QT6_BLUE,
            KarrUnitModel.QT6_GREEN,
            KarrUnitModel.QT6_RED,
            KarrUnitModel.DR1_CAN,
        )

        val CAN_DR_OFFSETS = (0..7).toSet() + (10..14) + (16..21)

        val CAPTURED_PAYLOAD = bytes(
            0x00, 0x00, 0x01, 0x01, 0x02, 0x01, 0x01, 0x00,
            0x00, 0x00, 0x01, 0x02, 0x00, 0x00, 0x01, 0x00,
            0x00, 0x0A, 0x03, 0x00, 0x00, 0x00,
        )

        fun bytes(vararg values: Int): ByteArray =
            ByteArray(values.size) { values[it].toByte() }
    }
}
