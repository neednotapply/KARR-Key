package com.karr.key.ble

/**
 * The favorite unit to persist after a star tap. A null [address] clears the favorite; [name]
 * is retained only to label the favorite when it is out of scan range.
 */
data class FavoriteSelection(val address: String?, val name: String?)

/**
 * Resolve the next favorite when [tapped] is starred, given the [current] favorite address.
 *
 * Single-favorite semantics: starring the current favorite clears it, starring any other unit
 * replaces it. The stored address is always upper-cased and the current-favorite check is
 * case-insensitive, so the value round-trips consistently with the case-insensitive comparisons
 * that render the star and pin the unit to the top of the scan list -- the favorite can never
 * reach a state where its star is shown but a tap fails to toggle it off.
 */
fun nextFavorite(current: String?, tapped: DiscoveredDevice): FavoriteSelection {
    val tappedAddress = tapped.address.uppercase()
    return if (tappedAddress.equals(current, ignoreCase = true)) {
        FavoriteSelection(address = null, name = null)
    } else {
        FavoriteSelection(address = tappedAddress, name = tapped.name)
    }
}

/**
 * Order discovered units for a connection list: the favorite first (case-insensitive address
 * match), then strongest signal, then a stable name/address tiebreak. Shared so the phone and
 * Android Auto connection surfaces order the same units the same way and cannot drift.
 */
fun List<DiscoveredDevice>.orderedForConnection(favoriteAddress: String?): List<DiscoveredDevice> =
    sortedWith(
        compareByDescending<DiscoveredDevice> { it.address.equals(favoriteAddress, ignoreCase = true) }
            .thenByDescending { it.rssi }
            .thenBy { it.name ?: it.address },
    )
