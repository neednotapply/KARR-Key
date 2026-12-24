package com.karr.key.data

import com.karr.key.core.UserRole
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OperationHistoryFormatterTest {
    private val now = Instant.parse("2026-05-20T12:00:00Z")

    @Test
    fun titleStripsBlePrefixAndSentenceCases() {
        assertEquals("Lock doors", OperationHistoryFormatter.title(op(type = "BLE_LOCK_DOORS")))
        assertEquals("Read state", OperationHistoryFormatter.title(op(type = "BLE_READ_STATE")))
        assertEquals("Sync queue", OperationHistoryFormatter.title(op(type = "SYNC_QUEUE")))
        assertEquals("Read VIN", OperationHistoryFormatter.title(op(type = "BLE_READ_VIN")))
        assertEquals(
            "CAN file chunk",
            OperationHistoryFormatter.title(op(type = "BLE_CAN_FILE_CHUNK")),
        )
        assertEquals("Read GPIO", OperationHistoryFormatter.title(op(type = "BLE_READ_GPIO")))
        assertEquals("Disconnect BT", OperationHistoryFormatter.title(op(type = "BLE_DISCONNECT_BT")))
        assertEquals("Lock doors", OperationHistoryFormatter.title(op(type = "AUTO_LOCK_DOORS")))
    }

    @Test
    fun everyStateHasALabel() {
        assertEquals(
            listOf("Pending", "In progress", "Sent", "Succeeded", "Failed (will retry)", "Failed"),
            LocalOperationState.entries.map(OperationHistoryFormatter::stateLabel),
        )
    }

    @Test
    fun onlyFailuresAreMarked() {
        LocalOperationState.entries.forEach { state ->
            val failed = state.name.startsWith("FAILED")
            assertEquals(failed, OperationHistoryFormatter.isFailure(state))
            assertEquals(failed, OperationHistoryFormatter.markedStateLabel(state).startsWith("! "))
        }
        assertTrue(OperationHistoryFormatter.isPending(LocalOperationState.IN_FLIGHT))
        assertFalse(OperationHistoryFormatter.isPending(LocalOperationState.DELIVERED_TO_GATT))
    }

    @Test
    fun relativeTimeBuckets() {
        fun at(secondsAgo: Long) = OperationHistoryFormatter.relativeTime(
            now.minusSeconds(secondsAgo),
            now,
            ZoneOffset.UTC,
        )

        assertEquals("just now", at(-30))
        assertEquals("just now", at(59))
        assertEquals("1 min ago", at(60))
        assertEquals("59 min ago", at(3_599))
        assertEquals("1 h ago", at(3_600))
        assertEquals("23 h ago", at(86_399))
        assertEquals("1 d ago", at(86_400))
        assertEquals("6 d ago", at(7 * 86_400 - 1))
        assertEquals("2026-05-13", at(7 * 86_400))
    }

    @Test
    fun detailCombinesUnitAttemptsAndError() {
        assertEquals("KARR-1", OperationHistoryFormatter.detail(op()))
        assertEquals("KARR-1", OperationHistoryFormatter.detail(op(attempts = 1)))
        assertEquals(
            "KARR-1 \u00b7 3 attempts \u00b7 Link lost.",
            OperationHistoryFormatter.detail(op(attempts = 3, lastError = "Link lost.")),
        )
        assertEquals(
            "No unit connected",
            OperationHistoryFormatter.detail(op(scope = "no-ready-device")),
        )
    }

    @Test
    fun summaryLabelCountsAndEmpty() {
        assertEquals(
            OperationHistoryFormatter.EMPTY_MESSAGE,
            OperationHistoryFormatter.summaryLabel(0),
        )
        assertEquals("1 operation", OperationHistoryFormatter.summaryLabel(1))
        assertEquals("5 operations", OperationHistoryFormatter.summaryLabel(5))
    }

    @Test
    fun newestFirstOrdersBySubSecondInstant() {
        val a = op().copy(id = "a", createdUtc = Instant.parse("2026-05-20T12:00:00Z"))
        val b = op().copy(id = "b", createdUtc = Instant.parse("2026-05-20T12:00:00.500Z"))

        assertEquals(listOf("b", "a"), listOf(a, b).newestFirst().map { it.id })
    }

    @Test
    fun plainTextReportHasOneLinePerOperation() {
        val report = OperationHistoryFormatter.plainTextReport(
            listOf(
                op(state = LocalOperationState.FAILED_PERMANENT, lastError = "Link\nlost."),
                op(type = "BLE_READ_STATE"),
            ),
            now,
            ZoneOffset.UTC,
        )

        assertEquals(
            "KARR Key operation history (exported 2026-05-20 12:00:00)\n\n" +
                "2026-05-20 11:55:00 \u00b7 Lock doors \u00b7 Failed \u00b7 KARR-1 \u00b7 Link lost.\n" +
                "2026-05-20 11:55:00 \u00b7 Read state \u00b7 Succeeded \u00b7 KARR-1",
            report,
        )
        assertEquals(
            OperationHistoryFormatter.EMPTY_MESSAGE,
            OperationHistoryFormatter.plainTextReport(emptyList(), now, ZoneOffset.UTC),
        )
    }

    private fun op(
        type: String = "BLE_LOCK_DOORS",
        state: LocalOperationState = LocalOperationState.SUCCEEDED,
        attempts: Int = 1,
        lastError: String? = null,
        scope: String = "KARR-1",
    ) = LocalOperation(
        id = "id",
        role = UserRole.entries.first(),
        type = type,
        scope = scope,
        payload = "payload_bytes=0",
        idempotencyKey = "key",
        state = state,
        attempts = attempts,
        createdUtc = now.minusSeconds(300),
        updatedUtc = now.minusSeconds(300),
        lastError = lastError,
    )
}
