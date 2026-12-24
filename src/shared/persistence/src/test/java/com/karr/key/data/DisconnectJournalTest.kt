package com.karr.key.data

import com.karr.key.ble.DisconnectSignal
import com.karr.key.core.UserRole
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DisconnectJournalTest {
    @Test
    fun onlyAnAttemptedSignalIsJournaledAndNeverAsRetryable() {
        assertEquals(
            listOf(
                null,
                LocalOperationState.SUCCEEDED,
                LocalOperationState.DELIVERED_TO_GATT,
                LocalOperationState.FAILED_PERMANENT,
                LocalOperationState.FAILED_PERMANENT,
            ),
            DisconnectSignal.entries.map { it.journalState() },
        )
    }

    @Test
    fun anAttemptedDisconnectWritesOneRowWithItsFinalState() = runBlocking {
        val journal = FakeJournal()

        journalDisconnect(DisconnectSignal.ACKNOWLEDGED, "Test Unit") { journal }

        val row = journal.rows.single()
        assertEquals(UserRole.CUSTOMER, row.role)
        assertEquals(DISCONNECT_OPERATION_TYPE, row.type)
        assertEquals("Test Unit", row.scope)
        assertEquals("payload_bytes=0", row.payload)
        assertEquals(LocalOperationState.SUCCEEDED, row.state)
        assertEquals(1, row.attempts)
    }

    @Test
    fun aMissingUnitNameIsStillScoped() = runBlocking {
        val journal = FakeJournal()

        journalDisconnect(DisconnectSignal.SENT, null) { journal }

        assertEquals("no-ready-device", journal.rows.single().scope)
    }

    @Test
    fun aSkippedDisconnectNeverOpensTheStore() = runBlocking {
        var opened = false

        journalDisconnect(DisconnectSignal.SKIPPED, "Test Unit") {
            opened = true
            FakeJournal()
        }

        assertFalse(opened)
    }

    @Test
    fun aStoreFailureDoesNotReachTheCaller() = runBlocking {
        journalDisconnect(DisconnectSignal.SENT, "Test Unit") { error("store unavailable") }
    }

    private class FakeJournal : OperationJournal {
        val rows = mutableListOf<LocalOperation>()

        override fun enqueue(role: UserRole, type: String, scope: String, payload: String) =
            LocalOperation(
                id = "row-${rows.size}",
                role = role,
                type = type,
                scope = scope,
                payload = payload,
                idempotencyKey = "key",
                state = LocalOperationState.PENDING,
                attempts = 0,
                createdUtc = Instant.EPOCH,
                updatedUtc = Instant.EPOCH,
                lastError = null,
            ).also(rows::add)

        override fun updateState(
            id: String,
            state: LocalOperationState,
            attempts: Int,
            lastError: String?,
        ) {
            val index = rows.indexOfFirst { it.id == id }
            rows[index] = rows[index].copy(state = state, attempts = attempts, lastError = lastError)
        }
    }
}
