package com.karr.key.data

import java.time.Instant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** The map store past the 5,000 rows it once stopped at. All data is made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
// The real cursor windows: a large result is not held in one piece.
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class LocalMapHistoryStoreTest {
    private val cipher = PlainCipher()
    private val store = LocalMapHistoryStore(RuntimeEnvironment.getApplication(), cipher)

    @After
    fun close() = store.close()

    @Test
    fun loadsEveryStoredRowNewestFirst() {
        store.upsertAll(sightings(ROWS))

        val all = store.all()

        assertEquals(ROWS, all.size)
        assertEquals(ROWS, all.map { it.deviceAddress }.toSet().size)
        assertEquals(all.map { it.observedUtc }.sortedDescending(), all.map { it.observedUtc })
    }

    @Test
    fun importingTheSameFileAgainAddsNothing() {
        store.upsertAll(sightings(ROWS))

        val again = store.upsertAll(sightings(ROWS))

        assertEquals(MapHistoryImportSummary(inserted = 0, updated = ROWS), again)
        assertEquals(ROWS, store.count())
    }

    @Test
    fun aRepeatWithinOneFileIsStoredOnce() {
        val summary = store.upsertAll(sightings(1) + sightings(1))

        assertEquals(MapHistoryImportSummary(inserted = 1, updated = 1), summary)
        assertEquals(1, store.count())
    }

    @Test
    fun importingTheStoresOwnExportAddsNothing() {
        // Live recording keeps milliseconds; the CSV export does not.
        sightings(3).forEach { live ->
            store.add(live.copy(id = live.deviceAddress, observedUtc = live.observedUtc.plusMillis(250)))
        }
        val before = store.all()

        val summary = store.upsertAll(MapHistoryCsv.decode(MapHistoryCsv.encode(before)))

        assertEquals(MapHistoryImportSummary(inserted = 0, updated = 3), summary)
        assertEquals(before, store.all())
    }

    @Test
    fun removingDuplicatesReachesTheOldestRows() {
        val oldest = sightings(1).single()
        store.upsertAll(sightings(ROWS))
        // The same device at the same spot, long before everything else.
        store.upsertAll(listOf(oldest.copy(observedUtc = oldest.observedUtc.minusSeconds(3600))))

        assertEquals(1, store.deduplicate())
        assertEquals(ROWS, store.count())
    }

    @Test
    fun aSightingRecordedWhileTheStoreIsReadLosesNothing() {
        // Long values, so that the rows are far more than one result window holds.
        val stored = sightings(ROWS).map { it.copy(classificationEvidence = "x".repeat(2_000)) }
        store.upsertAll(stored)
        var decrypted = 0
        cipher.onDecrypt = {
            // Once, well into the read: the live recorder stores a newer sighting.
            if (++decrypted == 10_000) {
                store.add(stored.first().copy(id = "live", observedUtc = Instant.parse("2002-01-01T00:00:00Z")))
            }
        }

        val all = store.all()
        cipher.onDecrypt = null

        assertEquals("a row was read twice", all.size, all.map { it.id }.toSet().size)
        assertEquals("a row was missed", ROWS, all.map { it.deviceAddress }.toSet().size)
    }

    @Test
    fun aRowWithoutATimeIsNotAddedAgain() {
        val undated = sightings(3).map { it.copy(observedUtcUnknown = true) }
        store.upsertAll(undated)

        val again = store.upsertAll(
            undated.map { it.copy(observedUtc = it.observedUtc.plusSeconds(3600)) },
        )

        assertEquals(MapHistoryImportSummary(inserted = 0, updated = 3), again)
        assertEquals(3, store.count())
    }

    private fun sightings(count: Int) = (0 until count).map { i ->
        LocalMapObservation(
            id = "",
            observedUtc = Instant.parse("2001-01-01T00:00:00Z").plusSeconds(i.toLong()),
            deviceAddress = "02:00:00:%02X:%02X:%02X".format(i shr 16, (i shr 8) and 255, i and 255),
            deviceName = "DR %08X".format(i),
            classificationTier = MapCandidateTier.CONFIRMED_FORMAT,
            classificationEvidence = "test",
            rssi = -60,
            phoneLatitude = 1.0 + i * 0.001,
            phoneLongitude = -150.0,
            phoneAccuracyMeters = 5f,
            locationProvider = "imported",
            estimatedRangeMeters = 10.0,
            confidenceRadiusMeters = 15.0,
        )
    }

    private class PlainCipher : StringCipher {
        var onDecrypt: (() -> Unit)? = null

        override fun encrypt(plainText: String) = plainText
        override fun decrypt(cipherText: String): String {
            onDecrypt?.invoke()
            return cipherText
        }
    }

    private companion object {
        const val ROWS = 5_200
    }
}
