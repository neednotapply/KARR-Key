package com.karr.key.protocol

/** Editor sections; labels equal the section labels of [QtResponseDecoder]'s settings view. */
enum class QtSettingSection(val label: String) {
    LOCKING("Locking"),
    ARMING("Arming"),
    ALARM("Alarm & chirps"),
    SENSORS("Sensors & inputs"),
}

/** One editable unit setting, described so a UI can render it without knowing the byte layout. */
sealed interface QtSettingField {
    /** Stable key: the [QtUnitSettings] property name. */
    val id: String
    val label: String
    val section: QtSettingSection

    data class Choice(
        override val id: String,
        override val label: String,
        override val section: QtSettingSection,
        /**
         * The values a user can pick: those that are selectable and that the unit's layout reads
         * back unchanged. Always includes [selected].
         */
        val options: List<QtSettingValue>,
        val selected: QtSettingValue,
        /** Reads this field's value from [QtUnitSettings]. */
        val read: (QtUnitSettings) -> QtSettingValue,
        /** Returns a copy with the value set; the value must be one of [options]. */
        val select: (QtUnitSettings, QtSettingValue) -> QtUnitSettings,
    ) : QtSettingField

    data class Number(
        override val id: String,
        override val label: String,
        override val section: QtSettingSection,
        val value: Int,
        val min: Int,
        val max: Int,
        /** Returns a copy with the value set; the value must be in [min]..[max]. */
        val set: (QtUnitSettings, Int) -> QtUnitSettings,
    ) : QtSettingField
}

/**
 * The editable settings of [model], in the order the settings read view lists them. Empty when no
 * layout was recovered for [model].
 *
 * The QT6 BLUE list always ends with the parking-light setting, which the layout writes at offset
 * 22; the read view lists it only when the unit returned that byte.
 */
fun QtUnitSettings.editableFields(model: KarrUnitModel): List<QtSettingField> =
    layoutFields(model).map { field ->
        when (field) {
            is QtSettingField.Choice -> field.copy(
                options = field.options.filter { option ->
                    option == field.selected ||
                        (option.selectable && survivesRoundTrip(field, option, model))
                },
            )
            is QtSettingField.Number -> field
        }
    }

/** Whether writing [option] through [field] and reading the payload back yields [option]. */
private fun QtUnitSettings.survivesRoundTrip(
    field: QtSettingField.Choice,
    option: QtSettingValue,
    model: KarrUnitModel,
): Boolean {
    val payload = field.select(this, option).serialize(model) ?: return false
    val readBack = QtUnitSettings.parse(payload, model) ?: return false
    return field.read(readBack) == option
}

private fun QtUnitSettings.layoutFields(model: KarrUnitModel): List<QtSettingField> = when (model) {
    KarrUnitModel.QT6_CAN -> commonFields() + canOrDrFields(
        parkLight = parkLightAsOemTriggerField(),
        output = canFactoryOutputField(),
        color = canColorField(),
    )
    KarrUnitModel.DR1_CAN -> commonFields() + canOrDrFields(
        parkLight = parkLightOemTriggerField(),
        output = factoryOutputField(),
        color = colorField(),
    )
    KarrUnitModel.QT6_BLUE -> commonFields() + blueFields()
    KarrUnitModel.QT6_GREEN -> commonFields() + greenFields()
    KarrUnitModel.QT6_RED -> commonFields() + redFields()
    else -> emptyList()
}

private fun QtUnitSettings.commonFields(): List<QtSettingField> = listOf(
    choice(
        "autoLockWithIgnition",
        QtUnitSettingNames.AUTO_LOCK_WITH_IGNITION,
        QtSettingSection.LOCKING,
        { it.autoLockWithIgnition },
    ) { s, v -> s.copy(autoLockWithIgnition = v) },
    choice(
        "autoUnlockWithIgnition",
        QtUnitSettingNames.AUTO_UNLOCK_WITH_IGNITION,
        QtSettingSection.LOCKING,
        { it.autoUnlockWithIgnition },
    ) { s, v -> s.copy(autoUnlockWithIgnition = v) },
    choice(
        "passiveArmWithLock",
        QtUnitSettingNames.PASSIVE_ARM_WITH_LOCK,
        QtSettingSection.LOCKING,
        { it.passiveArmWithLock },
    ) { s, v -> s.copy(passiveArmWithLock = v) },
    choice(
        "lockUnlockDuration",
        QtUnitSettingNames.LOCK_UNLOCK_DURATION,
        QtSettingSection.LOCKING,
        { it.lockUnlockDuration },
    ) { s, v -> s.copy(lockUnlockDuration = v) },
    choice(
        "shortLockUnlockDuration",
        QtUnitSettingNames.SHORT_LOCK_UNLOCK_DURATION,
        QtSettingSection.LOCKING,
        { it.shortLockUnlockDuration },
    ) { s, v -> s.copy(shortLockUnlockDuration = v) },
    choice(
        "chirpDuration",
        QtUnitSettingNames.CHIRP_DURATION,
        QtSettingSection.ALARM,
        { it.chirpDuration },
    ) { s, v -> s.copy(chirpDuration = v) },
    QtSettingField.Number(
        id = "shockSensorSensitivity",
        label = QtUnitSettingNames.SHOCK_SENSOR_SENSITIVITY,
        section = QtSettingSection.SENSORS,
        value = shockSensorSensitivity,
        min = 0,
        max = 15,
        set = { s, v -> s.copy(shockSensorSensitivity = v) },
    ),
    QtSettingField.Number(
        id = "bcaModeDays",
        label = QtUnitSettingNames.BCA_MODE_DAYS,
        section = QtSettingSection.ARMING,
        value = bcaModeDays,
        min = 0,
        max = 21,
        set = { s, v -> s.copy(bcaModeDays = v) },
    ),
    choice(
        "dealerArmType",
        QtUnitSettingNames.DEALER_ARM_TYPE,
        QtSettingSection.ARMING,
        { it.dealerArmType },
    ) { s, v -> s.copy(dealerArmType = v) },
    choice(
        "autoLockOnBtDisconnect",
        QtUnitSettingNames.AUTO_LOCK_ON_BT_DISCONNECT,
        QtSettingSection.LOCKING,
        { it.autoLockOnBtDisconnect },
    ) { s, v -> s.copy(autoLockOnBtDisconnect = v) },
)

private fun QtUnitSettings.canOrDrFields(
    parkLight: QtSettingField,
    output: QtSettingField,
    color: QtSettingField,
): List<QtSettingField> = listOf(
    userArmTypeField(),
    armDisarmTonesField(),
    parkLight,
    output,
    armDisarmTriggersField(),
    choice(
        "userFactoryAlarmInhibit",
        QtUnitSettingNames.USER_FACTORY_ALARM_INHIBIT,
        QtSettingSection.ALARM,
        { it.userFactoryAlarmInhibit },
    ) { s, v -> s.copy(userFactoryAlarmInhibit = v) },
    triggerTypeField(),
    unlockInUserModeField(),
    color,
)

private fun QtUnitSettings.blueFields(): List<QtSettingField> = listOf(
    userArmTypeField(),
    armDisarmTonesField(),
    activeLowTrunkField(),
    choice(
        "trunkShuntTriggerState",
        QtUnitSettingNames.TRUNK_SHUNT_TRIGGER_STATE,
        QtSettingSection.SENSORS,
        { it.trunkShuntTriggerState },
    ) { s, v -> s.copy(trunkShuntTriggerState = v) },
    activeLowDoorsField(),
    choice(
        "armDisarmSensitivity",
        QtUnitSettingNames.ARM_DISARM_SENSITIVITY,
        QtSettingSection.ARMING,
        { it.armDisarmSensitivity },
    ) { s, v -> s.copy(armDisarmSensitivity = v) },
    armDisarmTriggersField(),
    choice(
        "inhibitOptions",
        QtUnitSettingNames.INHIBIT_OPTIONS,
        QtSettingSection.SENSORS,
        { it.inhibitOptions },
    ) { s, v -> s.copy(inhibitOptions = v) },
    triggerTypeField(),
    domeLightFadeField(),
    unlockInUserModeField(),
    choice(
        "oemTriggerDuration",
        QtUnitSettingNames.OEM_TRIGGER_DURATION,
        QtSettingSection.ALARM,
        { it.oemTriggerDuration },
    ) { s, v -> s.copy(oemTriggerDuration = v) },
    parkLightAsOemTriggerField(),
)

private fun QtUnitSettings.greenFields(): List<QtSettingField> = listOf(
    activeLowDoorsField(),
    factoryOutputField(),
)

private fun QtUnitSettings.redFields(): List<QtSettingField> = listOf(
    userArmTypeField(),
    armDisarmTonesField(),
    activeLowTrunkField(),
    choice(
        "stepUnlock",
        QtUnitSettingNames.STEP_UNLOCK,
        QtSettingSection.LOCKING,
        { it.stepUnlock },
    ) { s, v -> s.copy(stepUnlock = v) },
    activeLowDoorsField(),
    triggerTypeField(),
    domeLightFadeField(),
)

private fun QtUnitSettings.userArmTypeField() = choice(
    "userArmType",
    QtUnitSettingNames.USER_ARM_TYPE,
    QtSettingSection.ARMING,
    { it.userArmType },
) { s, v -> s.copy(userArmType = v) }

private fun QtUnitSettings.armDisarmTonesField() = choice(
    "armDisarmTones",
    QtUnitSettingNames.ARM_DISARM_TONES,
    QtSettingSection.ALARM,
    { it.armDisarmTones },
) { s, v -> s.copy(armDisarmTones = v) }

private fun QtUnitSettings.armDisarmTriggersField() = choice(
    "armDisarmTriggers",
    QtUnitSettingNames.ARM_DISARM_TRIGGERS,
    QtSettingSection.ARMING,
    { it.armDisarmTriggers },
) { s, v -> s.copy(armDisarmTriggers = v) }

private fun QtUnitSettings.activeLowTrunkField() = choice(
    "activeLowTrunk",
    QtUnitSettingNames.ACTIVE_LOW_TRUNK,
    QtSettingSection.SENSORS,
    { it.activeLowTrunk },
) { s, v -> s.copy(activeLowTrunk = v) }

private fun QtUnitSettings.activeLowDoorsField() = choice(
    "activeLowDoors",
    QtUnitSettingNames.ACTIVE_LOW_DOORS,
    QtSettingSection.SENSORS,
    { it.activeLowDoors },
) { s, v -> s.copy(activeLowDoors = v) }

private fun QtUnitSettings.triggerTypeField() = choice(
    "triggerType",
    QtUnitSettingNames.TRIGGER_TYPE,
    QtSettingSection.ALARM,
    { it.triggerType },
) { s, v -> s.copy(triggerType = v) }

private fun QtUnitSettings.domeLightFadeField() = choice(
    "domeLightFade",
    QtUnitSettingNames.DOME_LIGHT_FADE,
    QtSettingSection.SENSORS,
    { it.domeLightFade },
) { s, v -> s.copy(domeLightFade = v) }

private fun QtUnitSettings.unlockInUserModeField() = choice(
    "unlockInUserMode",
    QtUnitSettingNames.UNLOCK_IN_USER_MODE,
    QtSettingSection.LOCKING,
    { it.unlockInUserMode },
) { s, v -> s.copy(unlockInUserMode = v) }

private fun QtUnitSettings.parkLightAsOemTriggerField() = choice(
    "parkLightAsOemTrigger",
    QtUnitSettingNames.PARK_LIGHT_AS_OEM_TRIGGER,
    QtSettingSection.ALARM,
    { it.parkLightAsOemTrigger },
) { s, v -> s.copy(parkLightAsOemTrigger = v) }

private fun QtUnitSettings.parkLightOemTriggerField() = choice(
    "parkLightOemTrigger",
    QtUnitSettingNames.PARK_LIGHT_OEM_TRIGGER,
    QtSettingSection.ALARM,
    { it.parkLightOemTrigger },
) { s, v -> s.copy(parkLightOemTrigger = v) }

private fun QtUnitSettings.factoryOutputField() = choice(
    "factoryAlarmOutputDuration",
    QtUnitSettingNames.FACTORY_ALARM_OUTPUT_DURATION,
    QtSettingSection.ALARM,
    { it.factoryAlarmOutputDuration },
) { s, v -> s.copy(factoryAlarmOutputDuration = v) }

private fun QtUnitSettings.colorField() = choice(
    "color",
    QtUnitSettingNames.COLOR,
    QtSettingSection.ALARM,
    { it.color },
) { s, v -> s.copy(color = v) }

/**
 * On QT6 CAN with a blue alarm color, the output-duration byte is written from
 * [QtUnitSettings.oemTriggerDuration], so an edit has to set both to take effect.
 */
private fun QtUnitSettings.canFactoryOutputField() = choice(
    "factoryAlarmOutputDuration",
    QtUnitSettingNames.FACTORY_ALARM_OUTPUT_DURATION,
    QtSettingSection.ALARM,
    { it.factoryAlarmOutputDuration },
) { s, v ->
    if (s.color == QtAlarmColour.BLUE && v != s.factoryAlarmOutputDuration) {
        s.copy(factoryAlarmOutputDuration = v, oemTriggerDuration = v.asOemTriggerTime())
    } else {
        s.copy(factoryAlarmOutputDuration = v)
    }
}

/** Switching QT6 CAN to blue carries the shown output duration over, so that byte is unchanged. */
private fun QtUnitSettings.canColorField() = choice(
    "color",
    QtUnitSettingNames.COLOR,
    QtSettingSection.ALARM,
    { it.color },
) { s, v ->
    if (v == QtAlarmColour.BLUE && s.color != QtAlarmColour.BLUE) {
        s.copy(color = v, oemTriggerDuration = s.factoryAlarmOutputDuration.asOemTriggerTime())
    } else {
        s.copy(color = v)
    }
}

private fun QtFactoryAlarmOutputTime.asOemTriggerTime(): QtOemTriggerTime = when (this) {
    QtFactoryAlarmOutputTime.SEC_1 -> QtOemTriggerTime.SEC_1
    QtFactoryAlarmOutputTime.SEC_2 -> QtOemTriggerTime.SEC_2
    QtFactoryAlarmOutputTime.SEC_3 -> QtOemTriggerTime.SEC_3
    QtFactoryAlarmOutputTime.NOT_AVAILABLE -> QtOemTriggerTime.NOT_AVAILABLE
}

private inline fun <reified T> QtUnitSettings.choice(
    id: String,
    label: String,
    section: QtSettingSection,
    crossinline get: (QtUnitSettings) -> T,
    crossinline update: (QtUnitSettings, T) -> QtUnitSettings,
): QtSettingField.Choice where T : Enum<T>, T : QtSettingValue = QtSettingField.Choice(
    id = id,
    label = label,
    section = section,
    options = enumValues<T>().toList(),
    selected = get(this),
    read = { get(it) },
    select = { settings, value -> update(settings, value as T) },
)
