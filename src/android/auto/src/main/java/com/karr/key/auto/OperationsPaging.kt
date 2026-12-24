package com.karr.key.auto

/**
 * How one [OperationsScreen] lays out a list that may exceed the host's row limit. Paging is a
 * one-level fan-out rather than a chain of "More" screens: the first [directCount] operations are
 * rows of their own and each remaining row opens one group, so no operation is more than one push
 * below the menu as long as there are at most `limit * limit` of them. A chain would run past the
 * host's five-template task limit.
 */
internal data class OperationsMenu(
    /** Operations shown as rows on this screen, taken from the start of the list. */
    val directCount: Int,
    /** Index ranges behind the group rows, in order, covering everything after [directCount]. */
    val groups: List<IntRange>,
)

/**
 * Lays out [total] operations under a host row [limit], keeping as many direct rows as possible.
 * A group that is itself longer than [limit] (only when [total] exceeds `limit * limit`) is laid
 * out again by the screen it opens, so nothing is ever dropped.
 */
internal fun operationsMenu(total: Int, limit: Int): OperationsMenu {
    val rowLimit = limit.coerceAtLeast(2) // a real head unit caps lists well above this
    if (total <= rowLimit) return OperationsMenu(total.coerceAtLeast(0), emptyList())
    val groupCount = (1..rowLimit)
        .firstOrNull { groups -> rowLimit - groups + groups * rowLimit >= total }
        ?: rowLimit
    val directCount = rowLimit - groupCount
    val rest = total - directCount
    val groupSize = maxOf(rowLimit, (rest + groupCount - 1) / groupCount)
    val groups = (directCount until total step groupSize)
        .map { from -> from until minOf(from + groupSize, total) }
    return OperationsMenu(directCount, groups)
}
