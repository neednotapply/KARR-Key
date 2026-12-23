package com.karr.key.protocol

/**
 * Dealer "snow mode": a temporary reduced-sensitivity window. Recovered byte-exact from the dealer
 * app (FRMBLEDealerApp 3.131) UpdateSnowMode / GetSnowMode callers for command 71 (SNOW_MODE):
 *   - set:   Send(71, [hours])  where hours = Convert.ToByte(SnowModeHours), only when hours > 0
 *   - query: Send(71)           empty payload
 */
object SnowMode {
    const val MIN_HOURS = 1
    const val MAX_HOURS = 255

    /** The one-byte SET payload for a duration in hours, or an empty payload when out of range. */
    fun payloadForHours(hours: Int): List<Int> =
        if (hours in MIN_HOURS..MAX_HOURS) listOf(hours and 0xff) else emptyList()

    /** The duration a one-byte payload sets, or null when it isn't a single in-range byte. */
    fun hoursFromPayload(payloadBytes: List<Int>): Int? {
        if (payloadBytes.size != 1) return null
        val h = payloadBytes[0] and 0xff
        return if (h in MIN_HOURS..MAX_HOURS) h else null
    }
}
