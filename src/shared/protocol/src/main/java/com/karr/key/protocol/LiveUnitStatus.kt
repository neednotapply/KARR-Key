package com.karr.key.protocol

/**
 * How often the UI re-reads the connected unit while it is connected: READ_MODE (the trusted
 * armed / mode source, folded into the session state) and READ_STATE (the state fields of
 * [LiveUnitStatus] only; it never sets armed). Shared by the phone, desktop and Android Auto so
 * the cadences cannot drift. Each poll read is serialized with the user's own commands through
 * the controller's command lock, so it never crosses a user command's reply, and a conservative
 * interval keeps the extra BLE traffic negligible on top of the already-open connection.
 */
const val LIVE_STATUS_POLL_INTERVAL_MILLIS: Long = 10_000L

/**
 * How long a single live-status poll read may hold the controller's command lock before it is
 * abandoned. Shorter than the default command timeout so a stalled background read cannot delay the
 * user's own command (arm / disarm / panic) for long; a skipped tick is simply retried next
 * interval.
 */
const val LIVE_STATUS_POLL_READ_TIMEOUT_MILLIS: Long = 3_000L

/**
 * The last-known status of the connected unit, built up from the decoded responses the app has
 * observed so far: the connect handshake, unsolicited heartbeats, user-run reads, and the periodic
 * live-status poll ([LIVE_STATUS_POLL_INTERVAL_MILLIS]). The holder itself is passive — it triggers
 * no BLE traffic; the UI drives the reads that feed it.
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

    /**
     * Folds in only the fields a READ_STATE response owns — battery, ignition, hood, trunk and the
     * open-door list — leaving [armed] and [unitVersion] untouched. The periodic live-status poll
     * uses this for its READ_STATE instead of [mergedWith]: the security (armed) state is owned by
     * READ_MODE, which decodes it from a different byte and mask than READ_STATE does, so letting
     * the 10 s poll assert READ_STATE's armed could briefly flip the headline security indicator to
     * a wrong value. The poll instead re-reads armed with a separate READ_MODE, which the
     * controller folds into the session state (as it does passive READ_MODE replies).
     * [unitVersion] likewise comes only from READ_MODE. One-shot and user-initiated reads still use
     * [mergedWith].
     */
    fun mergedWithStateFields(decoded: QtDecodedResponse?): LiveUnitStatus {
        if (decoded == null) return this
        return copy(
            batteryVolts = decoded.batteryVolts ?: batteryVolts,
            ignitionOn = decoded.ignitionOn ?: ignitionOn,
            hoodOpen = decoded.hoodOpen ?: hoodOpen,
            trunkOpen = decoded.trunkOpen ?: trunkOpen,
            openDoors = decoded.openDoors ?: openDoors,
        )
    }
}
