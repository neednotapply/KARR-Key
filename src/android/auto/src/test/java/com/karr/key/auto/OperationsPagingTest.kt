package com.karr.key.auto

import com.karr.key.core.FeatureCatalog
import com.karr.key.core.Session
import com.karr.key.core.UserRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OperationsPagingTest {

    @Test
    fun everythingIsADirectRowWhenAtOrUnderLimit() {
        assertEquals(OperationsMenu(6, emptyList()), operationsMenu(total = 6, limit = 6))
        assertEquals(OperationsMenu(0, emptyList()), operationsMenu(total = 0, limit = 6))
    }

    @Test
    fun oneOverTheLimitTradesOneRowForAGroup() {
        assertEquals(OperationsMenu(5, listOf(5..6)), operationsMenu(total = 7, limit = 6))
    }

    @Test
    fun everyOperationAppearsOnceAndNoScreenExceedsTheLimit() {
        for (total in 0..80) {
            for (limit in 2..8) {
                val visited = mutableListOf<Int>()
                walk((0 until total).toList(), limit, 1) { index, _ -> visited.add(index) }
                assertEquals("total=$total limit=$limit", (0 until total).toList(), visited)
            }
        }
    }

    @Test
    fun upToLimitSquaredNeedsAtMostOneGroupPush() {
        for (limit in 2..8) {
            for (total in 0..limit * limit) {
                walk((0 until total).toList(), limit, 1) { _, screens ->
                    assertTrue("total=$total limit=$limit", screens <= 2)
                }
            }
        }
    }

    // Home, menu, group and confirmation make four templates, inside the host's five.
    @Test
    fun theWholeCarCatalogIsAtMostOneGroupDeepAtTheSmallestHostLimit() {
        val roles = setOf(UserRole.CUSTOMER)
        val operations = CarOperationPolicy.carVisibleOperations(
            Session("Test session", roles, FeatureCatalog.capabilitiesFor(roles)),
        )

        assertTrue("catalog outgrew one level: ${operations.size}", operations.size <= 36)
    }

    /** Visits every operation the way [OperationsScreen] lays them out. */
    private fun walk(items: List<Int>, limit: Int, screens: Int, visit: (Int, Int) -> Unit) {
        val menu = operationsMenu(items.size, limit)
        assertTrue(menu.directCount + menu.groups.size <= limit)
        items.take(menu.directCount).forEach { visit(it, screens) }
        menu.groups.forEach { walk(items.slice(it), limit, screens + 1, visit) }
    }
}
