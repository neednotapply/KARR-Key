package com.karr.key.ble

/**
 * Connect decision for the opt-in "auto-connect to my vehicle" feature: when a user has starred a
 * favorite unit and enabled this toggle, the app connects to it the moment it appears in a scan
 * and then stays connected -- no command is ever sent automatically. This is distinct from the
 * research auto-connect sweep, which rotates across every vulnerable unit and disconnects after
 * each read; this function must not be used to drive that sweep's behavior.
 *
 * Returns true only when [enabled] is set, [favoriteAddress] names a unit, the controller is
 * actively [BleSessionState.Scanning] (so a connection already under way is never retried --
 * mirroring the sweep's own `is Scanning` guard), [observation]'s device is connection-eligible,
 * and its address matches [favoriteAddress] case-insensitively, consistent with the
 * case-insensitive comparisons [nextFavorite] relies on.
 */
fun shouldConnectFavorite(
    observation: BleScanObservation,
    favoriteAddress: String?,
    enabled: Boolean,
    isScanning: Boolean,
): Boolean {
    if (!enabled) return false
    if (favoriteAddress.isNullOrBlank()) return false
    if (!isScanning) return false
    val device = observation.device
    if (!device.confirmedConnectionEligible) return false
    return device.address.equals(favoriteAddress, ignoreCase = true)
}
