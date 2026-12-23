package com.karr.key.protocol

/** A unit-setting choice: [code] is the on-wire byte, [label] the string the read view shows. */
interface QtSettingValue {
    val code: Int
    val label: String

    /** False for a value an editor must not offer, though it may still be read and written. */
    val selectable: Boolean get() = true
}

enum class QtOnOff(override val code: Int, override val label: String) : QtSettingValue {
    OFF(0, "Off"),
    ON(1, "On"),
}

enum class QtPassiveArmLock(override val code: Int, override val label: String) : QtSettingValue {
    NO_LOCK(0, "No"),
    LOCK(1, "Yes"),
}

enum class QtUserArmType(override val code: Int, override val label: String) : QtSettingValue {
    PASSIVE_AFTER_DOORS(0, "Passive after doors"),
    ACTIVE(1, "Active"),
    PASSIVE_AFTER_TIMER(2, "Passive after timer"),
}

enum class QtLockDuration(override val code: Int, override val label: String) : QtSettingValue {
    SECONDS_3_5(0, "3.5 seconds"),
    SHORT_PULSE(1, "Short pulse"),
    DOUBLE_UNLOCK(2, "Double unlock"),
}

enum class QtShortLockTime(override val code: Int, override val label: String) : QtSettingValue {
    MS_600(0, "600 ms"),
    MS_400(1, "400 ms"),
    MS_800(2, "800 ms"),
}

enum class QtTrunkShuntTrigger(override val code: Int, override val label: String) : QtSettingValue {
    POSITIVE(0, "Positive"),
    NEGATIVE(1, "Negative"),
}

enum class QtChirpDuration(override val code: Int, override val label: String) : QtSettingValue {
    MS_35(0, "35 ms"),
    MS_14(1, "14 ms"),
    MS_55(2, "55 ms"),
}

enum class QtArmDisarmSensitivity(
    override val code: Int,
    override val label: String,
) : QtSettingValue {
    V1_5(0, "1.5"),
    V3(1, "3"),
    V4_5(2, "4.5"),
    V6(3, "6"),
}

enum class QtAlarmOutput(override val code: Int, override val label: String) : QtSettingValue {
    SIREN(0, "Siren"),
    HORN(1, "Horn"),
}

enum class QtDomeLightFade(override val code: Int, override val label: String) : QtSettingValue {
    OFF(0, "Off"),
    SECONDS_5(1, "5 seconds"),
    LEARN(2, "Learn"),
}

enum class QtDealerArmType(override val code: Int, override val label: String) : QtSettingValue {
    PASSIVE_AFTER_DOORS(0, "Passive after doors"),
    PASSIVE_AFTER_TIMER(1, "Passive after timer"),
}

enum class QtArmingTrigger(override val code: Int, override val label: String) : QtSettingValue {
    ACTIVE_LOW(0, "Active low"),
    ACTIVE_HIGH(1, "Active high"),

    /**
     * Not a member of the C# enum, but ParseCAN/ParseDR accept byte 2 (`data[12] <= 2`) and
     * GetBytes writes it back, so it has to survive a round trip.
     */
    UNDEFINED_2(2, "Unknown value 2"),
    ;

    override val selectable: Boolean get() = this != UNDEFINED_2
}

enum class QtInhibitMode(override val code: Int, override val label: String) : QtSettingValue {
    AUTO(0, "Automatic"),
    ACTIVE_GROUND(1, "Active ground"),
}

enum class QtOemTriggerTime(override val code: Int, override val label: String) : QtSettingValue {
    SEC_1(0, "1 second"),
    SEC_2(1, "2 seconds"),
    SEC_3(2, "3 seconds"),
    NOT_AVAILABLE(3, "Not available"),
}

/** Note the recovered ordinal order: 2 seconds precedes 1 second. */
enum class QtFactoryAlarmOutputTime(
    override val code: Int,
    override val label: String,
) : QtSettingValue {
    SEC_2(0, "2 seconds"),
    SEC_1(1, "1 second"),
    SEC_3(2, "3 seconds"),
    NOT_AVAILABLE(3, "Not available"),
}

enum class QtAlarmColour(override val code: Int, override val label: String) : QtSettingValue {
    GREEN(0, "Green"),
    BLUE(1, "Blue"),
    RED(2, "Red"),
}

/** Field display names, identical to those in [QtResponseDecoder]'s settings view. */
object QtUnitSettingNames {
    const val AUTO_LOCK_WITH_IGNITION = "Auto-lock with ignition"
    const val AUTO_UNLOCK_WITH_IGNITION = "Auto-unlock with ignition"
    const val PASSIVE_ARM_WITH_LOCK = "Passive arm locks doors"
    const val USER_ARM_TYPE = "User arming"
    const val LOCK_UNLOCK_DURATION = "Lock / unlock pulse"
    const val SHORT_LOCK_UNLOCK_DURATION = "Short pulse duration"
    const val ARM_DISARM_TONES = "Arm / disarm tones"
    const val ACTIVE_LOW_TRUNK = "Active-low trunk input"
    const val TRUNK_SHUNT_TRIGGER_STATE = "Trunk shunt trigger"
    const val STEP_UNLOCK = "Step unlock"
    const val ACTIVE_LOW_DOORS = "Active-low door inputs"
    const val CHIRP_DURATION = "Confirmation chirp duration"
    const val ARM_DISARM_SENSITIVITY = "Arm / disarm sensitivity"
    const val FACTORY_ALARM_OUTPUT_DURATION = "Factory-alarm output duration"
    const val ARM_DISARM_TRIGGERS = "Arm / disarm trigger polarity"
    const val INHIBIT_OPTIONS = "Inhibit input mode"
    const val USER_FACTORY_ALARM_INHIBIT = "User factory-alarm inhibit"
    const val TRIGGER_TYPE = "Alarm output"
    const val DOME_LIGHT_FADE = "Dome-light fade"
    const val UNLOCK_IN_USER_MODE = "Unlock in user mode"
    const val SHOCK_SENSOR_SENSITIVITY = "Shock sensor sensitivity"
    const val BCA_MODE_DAYS = "Borrowed Car Agreement (BCA) mode duration"
    const val OEM_TRIGGER_DURATION = "OEM trigger duration"
    const val COLOR = "Alarm color"
    const val DEALER_ARM_TYPE = "Dealer arming"
    const val AUTO_LOCK_ON_BT_DISCONNECT = "Auto-lock on Bluetooth disconnect"

    /** [QtUnitSettings.parkLightAsOemTrigger] on QT6 CAN and QT6 BLUE. */
    const val PARK_LIGHT_AS_OEM_TRIGGER = "Parking lights as OEM trigger"

    /** [QtUnitSettings.parkLightOemTrigger] on DR1 CAN. */
    const val PARK_LIGHT_OEM_TRIGGER = "Parking-light OEM trigger"
}

/**
 * The customer "Save settings" blob as a pure data model: no transport, no UI.
 *
 * source: QTAP 2.15 QTAP.SettingsUnit.FullSettings (customer Save-settings caller;
 * WRITE_ALL_SETTINGS / cmd 3). [serialize] mirrors GetBytesCAN/Blue/Green/Red/DR and [parse]
 * mirrors ParseCAN/Blue/Green/Red/DR, offset for offset, including zero-fills and read clamping.
 *
 * A layout carries only a subset of these fields. Fields outside it keep their defaults (the C#
 * zero value) after [parse] and are ignored by [serialize].
 */
data class QtUnitSettings(
    val autoLockWithIgnition: QtOnOff = QtOnOff.OFF,
    val autoUnlockWithIgnition: QtOnOff = QtOnOff.OFF,
    val passiveArmWithLock: QtPassiveArmLock = QtPassiveArmLock.NO_LOCK,
    val userArmType: QtUserArmType = QtUserArmType.PASSIVE_AFTER_DOORS,
    val lockUnlockDuration: QtLockDuration = QtLockDuration.SECONDS_3_5,
    val shortLockUnlockDuration: QtShortLockTime = QtShortLockTime.MS_600,
    val armDisarmTones: QtOnOff = QtOnOff.OFF,
    val trunkShuntTriggerState: QtTrunkShuntTrigger = QtTrunkShuntTrigger.POSITIVE,
    val chirpDuration: QtChirpDuration = QtChirpDuration.MS_35,
    val armDisarmSensitivity: QtArmDisarmSensitivity = QtArmDisarmSensitivity.V1_5,
    val triggerType: QtAlarmOutput = QtAlarmOutput.SIREN,
    val domeLightFade: QtDomeLightFade = QtDomeLightFade.OFF,
    val unlockInUserMode: QtOnOff = QtOnOff.OFF,
    val activeLowDoors: QtOnOff = QtOnOff.OFF,
    val dealerArmType: QtDealerArmType = QtDealerArmType.PASSIVE_AFTER_DOORS,
    val autoLockOnBtDisconnect: QtOnOff = QtOnOff.OFF,
    val activeLowTrunk: QtOnOff = QtOnOff.OFF,
    /** 0..15 */
    val shockSensorSensitivity: Int = 0,
    /** 0..21 */
    val bcaModeDays: Int = 0,
    val armDisarmTriggers: QtArmingTrigger = QtArmingTrigger.ACTIVE_LOW,
    val inhibitOptions: QtInhibitMode = QtInhibitMode.AUTO,
    val parkLightAsOemTrigger: QtOnOff = QtOnOff.OFF,
    val oemTriggerDuration: QtOemTriggerTime = QtOemTriggerTime.SEC_1,
    val parkLightOemTrigger: QtOnOff = QtOnOff.OFF,
    val factoryAlarmOutputDuration: QtFactoryAlarmOutputTime = QtFactoryAlarmOutputTime.SEC_2,
    val color: QtAlarmColour = QtAlarmColour.GREEN,
    val userFactoryAlarmInhibit: QtOnOff = QtOnOff.OFF,
    val stepUnlock: QtOnOff = QtOnOff.OFF,
) {
    init {
        require(shockSensorSensitivity in 0..MAX_SHOCK_LEVEL) {
            "shockSensorSensitivity must be 0..$MAX_SHOCK_LEVEL: $shockSensorSensitivity"
        }
        require(bcaModeDays in 0..MAX_BCA_DAYS) {
            "bcaModeDays must be 0..$MAX_BCA_DAYS: $bcaModeDays"
        }
    }

    /** The WRITE_ALL_SETTINGS payload for [model], or null when no layout was recovered for it. */
    fun serialize(model: KarrUnitModel): ByteArray? = when (model) {
        KarrUnitModel.QT6_CAN -> canBytes()
        KarrUnitModel.QT6_BLUE -> blueBytes()
        KarrUnitModel.QT6_GREEN -> greenBytes()
        KarrUnitModel.QT6_RED -> redBytes()
        KarrUnitModel.DR1_CAN -> drBytes()
        else -> null
    }

    private fun canBytes(): ByteArray {
        // With a blue alarm colour the OEM trigger duration drives the output-duration byte.
        val output = if (color == QtAlarmColour.BLUE) {
            when (oemTriggerDuration) {
                QtOemTriggerTime.SEC_1 -> QtFactoryAlarmOutputTime.SEC_1
                QtOemTriggerTime.SEC_2 -> QtFactoryAlarmOutputTime.SEC_2
                QtOemTriggerTime.SEC_3 -> QtFactoryAlarmOutputTime.SEC_3
                QtOemTriggerTime.NOT_AVAILABLE -> QtFactoryAlarmOutputTime.NOT_AVAILABLE
            }
        } else {
            factoryAlarmOutputDuration
        }
        return canOrDrBytes(parkLightAsOemTrigger, output)
    }

    private fun drBytes(): ByteArray =
        canOrDrBytes(parkLightOemTrigger, factoryAlarmOutputDuration)

    private fun canOrDrBytes(parkLight: QtOnOff, output: QtFactoryAlarmOutputTime): ByteArray =
        byteArrayOf(
            autoLockWithIgnition.byte,
            autoUnlockWithIgnition.byte,
            passiveArmWithLock.byte,
            userArmType.byte,
            lockUnlockDuration.byte,
            shortLockUnlockDuration.byte,
            armDisarmTones.byte,
            parkLight.byte,
            0,
            0,
            chirpDuration.byte,
            output.byte,
            armDisarmTriggers.byte,
            userFactoryAlarmInhibit.byte,
            triggerType.byte,
            0,
            unlockInUserMode.byte,
            shockSensorSensitivity.toByte(),
            bcaModeDays.toByte(),
            color.byte,
            dealerArmType.byte,
            autoLockOnBtDisconnect.byte,
        )

    private fun blueBytes(): ByteArray = byteArrayOf(
        autoLockWithIgnition.byte,
        autoUnlockWithIgnition.byte,
        passiveArmWithLock.byte,
        userArmType.byte,
        lockUnlockDuration.byte,
        shortLockUnlockDuration.byte,
        armDisarmTones.byte,
        activeLowTrunk.byte,
        trunkShuntTriggerState.byte,
        activeLowDoors.byte,
        chirpDuration.byte,
        armDisarmSensitivity.byte,
        armDisarmTriggers.byte,
        inhibitOptions.byte,
        triggerType.byte,
        domeLightFade.byte,
        unlockInUserMode.byte,
        shockSensorSensitivity.toByte(),
        bcaModeDays.toByte(),
        oemTriggerDuration.byte,
        dealerArmType.byte,
        autoLockOnBtDisconnect.byte,
        parkLightAsOemTrigger.byte,
    )

    private fun greenBytes(): ByteArray = byteArrayOf(
        autoLockWithIgnition.byte,
        autoUnlockWithIgnition.byte,
        passiveArmWithLock.byte,
        0,
        lockUnlockDuration.byte,
        shortLockUnlockDuration.byte,
        0,
        0,
        0,
        activeLowDoors.byte,
        chirpDuration.byte,
        factoryAlarmOutputDuration.byte,
        0,
        0,
        0,
        0,
        0,
        shockSensorSensitivity.toByte(),
        bcaModeDays.toByte(),
        0,
        dealerArmType.byte,
        autoLockOnBtDisconnect.byte,
    )

    private fun redBytes(): ByteArray = byteArrayOf(
        autoLockWithIgnition.byte,
        autoUnlockWithIgnition.byte,
        passiveArmWithLock.byte,
        userArmType.byte,
        lockUnlockDuration.byte,
        shortLockUnlockDuration.byte,
        armDisarmTones.byte,
        activeLowTrunk.byte,
        stepUnlock.byte,
        activeLowDoors.byte,
        chirpDuration.byte,
        0,
        0,
        0,
        triggerType.byte,
        domeLightFade.byte,
        0,
        shockSensorSensitivity.toByte(),
        bcaModeDays.toByte(),
        0,
        dealerArmType.byte,
        autoLockOnBtDisconnect.byte,
    )

    private val QtSettingValue.byte: Byte get() = code.toByte()

    companion object {
        private const val MIN_PAYLOAD_BYTES = 22
        private const val BLUE_PARK_LIGHT_OFFSET = 22
        private const val MAX_SHOCK_LEVEL = 15
        private const val DEFAULT_SHOCK_LEVEL = 8
        private const val MAX_BCA_DAYS = 21
        private const val DEFAULT_BCA_DAYS = 3

        /**
         * Reads a READ_ALL_SETTINGS payload in [model]'s layout. Null when no layout was recovered
         * for [model] or the payload is shorter than 22 bytes. Extra bytes are ignored.
         */
        fun parse(bytes: ByteArray, model: KarrUnitModel): QtUnitSettings? {
            if (bytes.size < MIN_PAYLOAD_BYTES) return null
            return when (model) {
                KarrUnitModel.QT6_CAN -> parseCan(bytes)
                KarrUnitModel.QT6_BLUE -> parseBlue(bytes)
                KarrUnitModel.QT6_GREEN -> parseGreen(bytes)
                KarrUnitModel.QT6_RED -> parseRed(bytes)
                KarrUnitModel.DR1_CAN -> parseDr(bytes)
                else -> null
            }
        }

        private fun parseCan(data: ByteArray): QtUnitSettings {
            val settings = parseCanOrDr(data).copy(
                parkLightAsOemTrigger = data.read(7, fallback = QtOnOff.ON),
            )
            if (settings.color != QtAlarmColour.BLUE) return settings
            return settings.copy(
                oemTriggerDuration = when (settings.factoryAlarmOutputDuration) {
                    QtFactoryAlarmOutputTime.SEC_1 -> QtOemTriggerTime.SEC_1
                    QtFactoryAlarmOutputTime.SEC_2 -> QtOemTriggerTime.SEC_2
                    QtFactoryAlarmOutputTime.SEC_3 -> QtOemTriggerTime.SEC_3
                    QtFactoryAlarmOutputTime.NOT_AVAILABLE -> QtOemTriggerTime.NOT_AVAILABLE
                },
            )
        }

        private fun parseDr(data: ByteArray): QtUnitSettings =
            parseCanOrDr(data).copy(parkLightOemTrigger = data.read(7, fallback = QtOnOff.ON))

        /** Everything ParseCAN and ParseDR share; offset 7 is assigned by the caller. */
        private fun parseCanOrDr(data: ByteArray) = parseCommon(data).copy(
            userArmType = data.read(3, fallback = QtUserArmType.ACTIVE),
            armDisarmTones = data.read(6, fallback = QtOnOff.ON),
            factoryAlarmOutputDuration = data.factoryOutput(),
            armDisarmTriggers = data.read(12, fallback = QtArmingTrigger.ACTIVE_LOW),
            userFactoryAlarmInhibit = data.read(13, fallback = QtOnOff.OFF),
            triggerType = data.read(14, fallback = QtAlarmOutput.HORN),
            unlockInUserMode = data.read(16, fallback = QtOnOff.OFF),
            // Red (2) is clamped to Blue, exactly as `(data[19] > 1) ? 1 : data[19]` does.
            color = data.read<QtAlarmColour>(19, max = 1, fallback = QtAlarmColour.BLUE),
        )

        private fun parseBlue(data: ByteArray) = parseCommon(data).copy(
            userArmType = data.read(3, fallback = QtUserArmType.ACTIVE),
            armDisarmTones = data.read(6, fallback = QtOnOff.ON),
            activeLowTrunk = data.read(7, fallback = QtOnOff.ON),
            trunkShuntTriggerState = data.read(8, fallback = QtTrunkShuntTrigger.NEGATIVE),
            activeLowDoors = data.read(9, fallback = QtOnOff.ON),
            armDisarmSensitivity = data.read(11, fallback = QtArmDisarmSensitivity.V6),
            armDisarmTriggers =
                data.read<QtArmingTrigger>(12, max = 1, fallback = QtArmingTrigger.ACTIVE_LOW),
            inhibitOptions = data.read(13, fallback = QtInhibitMode.AUTO),
            triggerType = data.read(14, fallback = QtAlarmOutput.HORN),
            domeLightFade = data.read(15, fallback = QtDomeLightFade.OFF),
            unlockInUserMode = data.read(16, fallback = QtOnOff.OFF),
            oemTriggerDuration =
                data.read<QtOemTriggerTime>(19, max = 2, fallback = QtOemTriggerTime.SEC_1),
            parkLightAsOemTrigger = if (data.size > BLUE_PARK_LIGHT_OFFSET) {
                data.read(BLUE_PARK_LIGHT_OFFSET, fallback = QtOnOff.OFF)
            } else {
                QtOnOff.OFF
            },
        )

        private fun parseGreen(data: ByteArray) = parseCommon(data).copy(
            activeLowDoors = data.read(9, fallback = QtOnOff.ON),
            factoryAlarmOutputDuration = data.factoryOutput(),
        )

        private fun parseRed(data: ByteArray) = parseCommon(data).copy(
            userArmType = data.read(3, fallback = QtUserArmType.ACTIVE),
            armDisarmTones = data.read(6, fallback = QtOnOff.ON),
            activeLowTrunk = data.read(7, fallback = QtOnOff.ON),
            stepUnlock = data.read(8, fallback = QtOnOff.ON),
            activeLowDoors = data.read(9, fallback = QtOnOff.ON),
            triggerType = data.read(14, fallback = QtAlarmOutput.HORN),
            domeLightFade = data.read(15, fallback = QtDomeLightFade.OFF),
        )

        /** The offsets every recovered reader handles identically. */
        private fun parseCommon(data: ByteArray) = QtUnitSettings(
            autoLockWithIgnition = data.read(0, fallback = QtOnOff.OFF),
            autoUnlockWithIgnition = data.read(1, fallback = QtOnOff.OFF),
            passiveArmWithLock = data.read(2, fallback = QtPassiveArmLock.LOCK),
            lockUnlockDuration = data.read(4, fallback = QtLockDuration.SHORT_PULSE),
            shortLockUnlockDuration = data.read(5, fallback = QtShortLockTime.MS_400),
            chirpDuration = data.read(10, fallback = QtChirpDuration.MS_14),
            shockSensorSensitivity = data.number(17, MAX_SHOCK_LEVEL, DEFAULT_SHOCK_LEVEL),
            bcaModeDays = data.number(18, MAX_BCA_DAYS, DEFAULT_BCA_DAYS),
            dealerArmType = data.read(20, fallback = QtDealerArmType.PASSIVE_AFTER_DOORS),
            autoLockOnBtDisconnect = data.read(21, fallback = QtOnOff.OFF),
        )

        private fun ByteArray.factoryOutput(): QtFactoryAlarmOutputTime =
            read<QtFactoryAlarmOutputTime>(11, max = 2, fallback = QtFactoryAlarmOutputTime.SEC_1)

        /** The unsigned byte at [offset] as an enum value, or [fallback] when above [max]. */
        private inline fun <reified T> ByteArray.read(
            offset: Int,
            max: Int = enumValues<T>().size - 1,
            fallback: T,
        ): T where T : Enum<T>, T : QtSettingValue {
            val value = this[offset].toInt() and 0xff
            return if (value > max) fallback else enumValues<T>().first { it.code == value }
        }

        private fun ByteArray.number(offset: Int, max: Int, fallback: Int): Int {
            val value = this[offset].toInt() and 0xff
            return if (value <= max) value else fallback
        }
    }
}
