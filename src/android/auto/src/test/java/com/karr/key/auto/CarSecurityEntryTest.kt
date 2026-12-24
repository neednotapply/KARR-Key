package com.karr.key.auto

import com.karr.key.core.FeatureCatalog
import com.karr.key.core.Session
import com.karr.key.core.UserRole
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtSecurityState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CarSecurityEntryTest {

    private val roles = setOf(UserRole.CUSTOMER)
    private val operations = CarOperationPolicy.carVisibleOperations(
        Session("Test session", roles, FeatureCatalog.capabilitiesFor(roles)),
    )

    @Test
    fun armedOffersUnlock() {
        val entry = securityEntry(QtSecurityState.ARMED, operations) { true } as CarSecurityEntry.Direct
        assertEquals(QtCommand.UNLOCK_DOORS, entry.operation.command)
        // The fixed-title row names the action in its detail text.
        assertEquals(entry.operation.label, entry.detail)
    }

    @Test
    fun disarmedOffersLock() {
        assertEquals(QtCommand.LOCK_DOORS, directCommand(QtSecurityState.DISARMED))
    }

    @Test
    fun unknownStateAsksRatherThanGuesses() {
        val entry = securityEntry(null, operations) { true }
        assertTrue(entry is CarSecurityEntry.Choose)
        assertEquals("Choose lock or unlock", (entry as CarSecurityEntry.Choose).detail)
    }

    @Test
    fun unknownStateWithOneDirectionAvailableNamesThatOne() {
        val entry = securityEntry(null, operations) { it.command == QtCommand.UNLOCK_DOORS }

        assertEquals(QtCommand.UNLOCK_DOORS, (entry as CarSecurityEntry.Direct).operation.command)
    }

    @Test
    fun blockedStaysPresentAsChooseNeverTheOppositeAction() {
        // The row keeps a fixed presence (so the Ready list stays a refresh): a blocked action
        // becomes a Choose that routes to the full list -- it never vanishes, and is never swapped
        // for the opposite direction.
        listOf(null, QtSecurityState.ARMED, QtSecurityState.DISARMED).forEach { armed ->
            val entry = securityEntry(armed, operations) { false }
            assertTrue(entry is CarSecurityEntry.Choose)
            assertEquals("Not available here", (entry as CarSecurityEntry.Choose).detail)
        }
        // Armed but unlock blocked: offered as a Choose, never as a Direct "lock".
        assertTrue(
            securityEntry(QtSecurityState.ARMED, operations) {
                it.command != QtCommand.UNLOCK_DOORS
            } is CarSecurityEntry.Choose,
        )
    }

    @Test
    fun offeredActionsRequireConfirmation() {
        listOf(QtSecurityState.ARMED, QtSecurityState.DISARMED).forEach { armed ->
            val entry = securityEntry(armed, operations) { true } as CarSecurityEntry.Direct
            assertTrue(CarOperationPolicy.requiresConfirmation(entry.operation))
        }
    }

    @Test
    fun everydayActionsSortAheadOfTheOtherReads() {
        val sorted = operations.frequentFirst()

        assertEquals(
            listOf(
                QtCommand.LOCK_DOORS,
                QtCommand.UNLOCK_DOORS,
                QtCommand.SILENT_LOCK,
                QtCommand.SILENT_UNLOCK,
            ),
            sorted.take(4).map { it.command },
        )
        assertTrue(
            sorted.indexOfFirst { it.command == QtCommand.VEHICLE_CONTROL } <
                sorted.indexOfFirst { it.command == QtCommand.READ_VIN },
        )
        assertEquals(operations.toSet(), sorted.toSet())
    }

    private fun directCommand(armed: QtSecurityState): QtCommand =
        (securityEntry(armed, operations) { true } as CarSecurityEntry.Direct).operation.command
}
