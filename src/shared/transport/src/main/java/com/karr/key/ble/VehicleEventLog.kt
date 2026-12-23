package com.karr.key.ble

/** A decoded vehicle event paired with the wall-clock time the app observed it. */
data class TimedVehicleEvent(
    val record: VehicleEventRecord,
    val receivedAtMillis: Long,
)

/**
 * A short, human-readable age label for a vehicle event ("just now", "12s ago", "3m ago",
 * "2h ago", "4d ago"), computed against the app clock passed in. Pure and deterministic:
 * [nowMillis] is supplied by the caller so this is unit-testable and has no side effects.
 */
fun vehicleEventAgeLabel(nowMillis: Long, receivedAtMillis: Long): String {
    val seconds = ((nowMillis - receivedAtMillis).coerceAtLeast(0L)) / 1000L
    return when {
        seconds < 5L -> "just now"
        seconds < 60L -> "${seconds}s ago"
        seconds < 3600L -> "${seconds / 60L}m ago"
        seconds < 86_400L -> "${seconds / 3600L}h ago"
        else -> "${seconds / 86_400L}d ago"
    }
}
