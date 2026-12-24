package com.karr.key.data

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Display strings for the read-only operation history, shared so the Android and desktop views
 * cannot drift. State emphasis is expressed through [isFailure] / [isPending] and text, never color.
 */
object OperationHistoryFormatter {
    const val EMPTY_MESSAGE = "No operations recorded yet."

    private const val SEPARATOR = " · "

    // Origin prefixes the executors stamp onto the stored type (BLE_ from phone/desktop, AUTO_ from
    // Android Auto). The same action must read the same whichever surface sent it.
    private val ORIGIN_PREFIXES = listOf("BLE_", "AUTO_")

    // Protocol acronyms that must survive humanizing a command name (otherwise "CAN" -> "can" etc.).
    private val ACRONYMS = setOf("CAN", "GPIO", "VIN", "BT", "IO", "GMLAN", "PIC2", "ACK")

    // The executors store this sentinel as the scope when no unit was connected at send time.
    private const val NO_UNIT_SENTINEL = "no-ready-device"

    // Locale.ROOT keeps the exported log's digits ASCII regardless of device locale, so a copied
    // timestamp always round-trips as a plain machine-readable value.
    private val ABSOLUTE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT)

    fun title(op: LocalOperation): String {
        var name = op.type
        for (prefix in ORIGIN_PREFIXES) name = name.removePrefix(prefix)
        return name.split('_')
            .filter { it.isNotEmpty() }
            .joinToString(" ") { word ->
                if (word.uppercase() in ACRONYMS) word.uppercase() else word.lowercase()
            }
            .replaceFirstChar { it.uppercase() }
    }

    fun stateLabel(state: LocalOperationState): String = when (state) {
        LocalOperationState.PENDING -> "Pending"
        LocalOperationState.IN_FLIGHT -> "In progress"
        LocalOperationState.DELIVERED_TO_GATT -> "Sent"
        LocalOperationState.SUCCEEDED -> "Succeeded"
        LocalOperationState.FAILED_RETRYABLE -> "Failed (will retry)"
        LocalOperationState.FAILED_PERMANENT -> "Failed"
    }

    fun isFailure(state: LocalOperationState): Boolean =
        state == LocalOperationState.FAILED_RETRYABLE ||
            state == LocalOperationState.FAILED_PERMANENT

    fun isPending(state: LocalOperationState): Boolean =
        state == LocalOperationState.PENDING || state == LocalOperationState.IN_FLIGHT

    /** [stateLabel] with a leading mark on failures, so they stand out without color. */
    fun markedStateLabel(state: LocalOperationState): String =
        if (isFailure(state)) "! ${stateLabel(state)}" else stateLabel(state)

    /** A count line that doubles as the empty-state message; announced so a load always confirms. */
    fun summaryLabel(count: Int): String = when (count) {
        0 -> EMPTY_MESSAGE
        1 -> "1 operation"
        else -> "$count operations"
    }

    /** The unit, the attempt count when retried, and the error if there is one. */
    fun detail(op: LocalOperation): String = listOfNotNull(
        scopeLabel(op.scope),
        "${op.attempts} attempts".takeIf { op.attempts > 1 },
        op.lastError,
    ).joinToString(SEPARATOR)

    private fun scopeLabel(scope: String): String =
        if (scope == NO_UNIT_SENTINEL) "No unit connected" else scope

    /** Ages of a week or more, counted from [now], are shown as a date in [zone]. */
    fun relativeTime(
        createdUtc: Instant,
        now: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val age = Duration.between(createdUtc, now)
        return when {
            age.toMinutes() < 1 -> "just now"
            age.toHours() < 1 -> "${age.toMinutes()} min ago"
            age.toDays() < 1 -> "${age.toHours()} h ago"
            age.toDays() < 7 -> "${age.toDays()} d ago"
            else -> DateTimeFormatter.ISO_LOCAL_DATE.format(createdUtc.atZone(zone))
        }
    }

    private fun absoluteTime(instant: Instant, zone: ZoneId): String =
        ABSOLUTE_TIME.format(instant.atZone(zone))

    /**
     * A copy/export of the log. Unlike the on-screen rows (relative ages), the export carries
     * absolute timestamps and an export header, so it still reads correctly once pasted or aged.
     */
    fun plainTextReport(
        ops: List<LocalOperation>,
        now: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (ops.isEmpty()) return EMPTY_MESSAGE
        val header = "KARR Key operation history (exported ${absoluteTime(now, zone)})"
        val lines = ops.joinToString("\n") { op ->
            listOf(
                absoluteTime(op.createdUtc, zone),
                title(op),
                stateLabel(op.state),
                // An error message may span lines; keep the report one line per operation.
                detail(op).replace(Regex("[\\r\\n]+"), " "),
            ).joinToString(SEPARATOR)
        }
        return "$header\n\n$lines"
    }
}
