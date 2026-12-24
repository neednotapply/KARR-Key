package com.karr.key.protocol

/**
 * The last-known status of the connected unit, built up from the decoded responses the app has
 * observed so far. This is a STATIC "last read" snapshot, not a live feed, and nothing here
 * triggers any BLE traffic.
 *
 * Callers must reset this to an empty [LiveUnitStatus] whenever the session stops being ready or
 * the connected unit's address changes, so one unit's status is never shown as another's.
 */
data class LiveUnitStatus(
    val armed: QtSecurityState? = null,
    val batteryVolts: Double? = null,
    val unitVersion: Int? = null,
    val ignitionOn: Boolean? = null,
    val hoodOpen: Boolean? = null,
    val trunkOpen: Boolean? = null,
    /** Empty means all doors closed; null means not yet read. */
    val openDoors: List<String>? = null,
) {
    /**
     * Folds in a decoded response. Each field takes the latest non-null value; a null [decoded] or a
     * field the response doesn't carry leaves the prior value unchanged.
     */
    fun mergedWith(decoded: QtDecodedResponse?): LiveUnitStatus {
        if (decoded == null) return this
        return copy(
            armed = decoded.securityState ?: armed,
            batteryVolts = decoded.batteryVolts ?: batteryVolts,
            unitVersion = decoded.unitVersion ?: unitVersion,
            ignitionOn = decoded.ignitionOn ?: ignitionOn,
            hoodOpen = decoded.hoodOpen ?: hoodOpen,
            trunkOpen = decoded.trunkOpen ?: trunkOpen,
            openDoors = decoded.openDoors ?: openDoors,
        )
    }
}
