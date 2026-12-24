package com.karr.key.data

import com.karr.key.ble.DisconnectSignal
import org.junit.Assert.assertEquals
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
}
