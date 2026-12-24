package com.karr.key.auto

import com.karr.key.protocol.KarrDeviceMode
import com.karr.key.protocol.LiveUnitStatus
import com.karr.key.protocol.QtDecodedResponse
import com.karr.key.protocol.QtSecurityState
import java.util.Locale

/**
 * The live status of one connection. Built only from state-field merges, so [LiveUnitStatus.armed]
 * is never set here: the car's armed line comes solely from the READ_MODE-fed session state.
 */
internal data class CarLiveStatus(
    val address: String? = null,
    val status: LiveUnitStatus = LiveUnitStatus(),
    /** Whether this connection's first successful poll has been seen (and so recorded). */
    val recorded: Boolean = false,
) {
    /** Starts over on a disconnect or unit change, so one unit's status is never shown as another's. */
    fun connectedTo(address: String?): CarLiveStatus =
        if (address == this.address) this else CarLiveStatus(address)

    /** Folds in a READ_STATE response from [address]; a late reply from another unit is dropped. */
    fun observed(address: String, decoded: QtDecodedResponse): CarLiveStatus =
        if (address != this.address) {
            this
        } else {
            copy(status = status.mergedWithStateFields(decoded), recorded = true)
        }
}

/** The armed/mode line of the connected screen. */
internal fun securityLine(armed: QtSecurityState?, unitMode: KarrDeviceMode?): String =
    "Armed: ${armed?.displayName ?: NOT_READ} · Mode: ${unitMode?.displayName ?: NOT_READ}"

/**
 * The two text lines of the vehicle status row. The door list is the only value of unbounded length,
 * so it goes last where truncation can't hide anything else.
 */
internal fun vehicleStatusLines(status: LiveUnitStatus): List<String> = listOf(
    "Ignition: ${status.ignitionOn.label("On", "Off")}" +
        " · Hood: ${status.hoodOpen.label("Open", "Closed")}" +
        " · Trunk: ${status.trunkOpen.label("Open", "Closed")}",
    "Battery: ${status.batteryVolts?.let(::formatCarBatteryVolts) ?: NOT_READ}" +
        " · Doors: ${formatCarDoors(status.openDoors)}",
)

/** Whether a new poll result would look any different on screen, and so is worth a redraw. */
internal fun vehicleStatusChanged(before: LiveUnitStatus, after: LiveUnitStatus): Boolean =
    vehicleStatusLines(before) != vehicleStatusLines(after)

private fun Boolean?.label(whenTrue: String, whenFalse: String): String =
    when (this) {
        null -> NOT_READ
        true -> whenTrue
        false -> whenFalse
    }

private fun formatCarDoors(openDoors: List<String>?): String = when {
    openDoors == null -> NOT_READ
    openDoors.isEmpty() -> "Closed"
    else -> "Open: ${openDoors.joinToString()}"
}

/** One decimal, unlike the phone's three, so millivolt jitter doesn't redraw the car screen. */
private fun formatCarBatteryVolts(volts: Double): String = String.format(Locale.US, "%.1f V", volts)

private const val NOT_READ = "Not yet read"
