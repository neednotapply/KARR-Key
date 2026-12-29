package com.karr.key.desktop

import com.karr.key.data.LocalMapObservation
import com.karr.key.data.MapCandidateTier
import com.karr.key.data.MapHistoryCsv
import com.karr.key.data.MapHistoryImportSummary
import com.karr.key.desktop.data.DesktopMapHistoryStore
import com.karr.key.desktop.data.EncryptedTextFile
import com.karr.key.desktop.data.FileStringCipher
import java.nio.file.Files
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

/** The map store past the 5,000 rows the screens once stopped at. All data is made up. */
class DesktopMapHistoryStoreTest {
    private val tmp = Files.createTempDirectory("karr-map-test")
    private val cipher = FileStringCipher(tmp.resolve("secret.key"))
    private val file = tmp.resolve("map.json")
    private val store = DesktopMapHistoryStore(cipher, file)

    @Test
    fun loadsEveryStoredRowAndImportingAgainAddsNothing() {
        store.upsertAll(sightings(ROWS))

        val again = store.upsertAll(sightings(ROWS))

        assertEquals(MapHistoryImportSummary(inserted = 0, updated = ROWS), again)
        assertEquals(ROWS, store.all().size)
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
    fun removingDuplicatesAfterAnImportKeepsEverythingElse() {
        val first = sightings(1).single()
        store.upsertAll(sightings(10))
        store.upsertAll(listOf(first.copy(observedUtc = first.observedUtc.minusSeconds(60))))

        assertEquals(1, store.deduplicate())
        assertEquals(10, store.count())
    }

    @Test
    fun rowsAnEarlierImportSavedWithoutIdsAreNotRemovedTogether() {
        // Three devices plus one repeat, all with the empty id imports used to be saved with.
        val rows = sightings(3) + sightings(1).map { it.copy(observedUtc = it.observedUtc.plusSeconds(60)) }
        val json = rows.joinToString(",", "[", "]") { row ->
            """{"id":"","observedUtc":"${row.observedUtc}","deviceAddress":"${row.deviceAddress}",""" +
                """"deviceName":null,"classificationTier":"CONFIRMED_FORMAT",""" +
                """"classificationEvidence":"test","rssi":-60,"phoneLatitude":${row.phoneLatitude},""" +
                """"phoneLongitude":-150.0,"phoneAccuracyMeters":5,"locationProvider":"imported",""" +
                """"estimatedRangeMeters":10,"confidenceRadiusMeters":15}"""
        }
        EncryptedTextFile(file, cipher).save(json)

        assertEquals(1, store.deduplicate())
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

    private companion object {
        const val ROWS = 6_000
    }
}
