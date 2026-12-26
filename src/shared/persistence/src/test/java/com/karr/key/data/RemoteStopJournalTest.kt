package com.karr.key.data

import com.karr.key.ble.BleCommandExchangeResult
import com.karr.key.core.UserRole
import com.karr.key.protocol.ProtocolMode
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtPacket
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteStopJournalTest {
    private val response = QtPacket(ProtocolMode.ORIGINAL, QtCommand.ACK_OK.code, byteArrayOf())

    @Test
    fun eachResultMapsToItsFinalState() {
        assertEquals(
            listOf(
                LocalOperationState.SUCCEEDED,
                LocalOperationState.DELIVERED_TO_GATT,
                LocalOperationState.FAILED_PERMANENT,
                LocalOperationState.FAILED_PERMANENT,
            ),
            listOf(
                BleCommandExchangeResult.Acknowledged(response, byteArrayOf()),
                BleCommandExchangeResult.TimedOut,
                BleCommandExchangeResult.Rejected(response, byteArrayOf()),
                BleCommandExchangeResult.TransportFailure("write failed"),
            ).map { it.remoteStopJournalState() },
        )
    }

    @Test
    fun aStopWritesOneRowShapedLikeAnExplicitStop() = runBlocking {
        for (command in listOf(QtCommand.REMOTE_LEARN, QtCommand.REMOTE_TEST_MODE)) {
            val journal = FakeJournal()

            journalRemoteStop(command, BleCommandExchangeResult.TimedOut, "Test Unit") { journal }

            val row = journal.rows.single()
            val expectedRole =
                if (command == QtCommand.REMOTE_TEST_MODE) UserRole.INSTALLER else UserRole.CUSTOMER
            assertEquals(expectedRole, row.role)
            assertEquals("BLE_${command.name}", row.type)
            assertEquals("Test Unit", row.scope)
            assertEquals("payload_bytes=1", row.payload)
            assertEquals(LocalOperationState.DELIVERED_TO_GATT, row.state)
            assertEquals(1, row.attempts)
        }
    }

    @Test
    fun aStoreFailureDoesNotReachTheCaller() = runBlocking {
        journalRemoteStop(
            QtCommand.REMOTE_LEARN,
            BleCommandExchangeResult.TimedOut,
            "Test Unit",
        ) { error("store unavailable") }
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
