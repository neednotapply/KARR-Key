package com.karr.key.data

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** All identifiers and coordinates here are made up. */
class MapImportIndexTest {
    @Test
    fun matchesTheSameDeviceAtTheSameInstantWhateverItsCasing() {
        val index = index(sighting("a", "2001-01-01T00:00:00Z"))

        val found = index.find(sighting("", "2001-01-01T00:00:00Z", address = MAC.lowercase()))

        assertEquals("a", found?.id)
    }

    @Test
    fun matchesAWholeSecondCopyOfASightingRecordedToTheMillisecond() {
        val index = index(sighting("a", "2001-01-01T00:00:00.750Z"))
        val exported = sighting("", "2001-01-01T00:00:00Z")

        val found = index.find(exported)!!

        assertEquals("a", found.id)
        // The stored time keeps its fraction.
        assertEquals(Instant.parse("2001-01-01T00:00:00.750Z"), exported.replacing(found).observedUtc)
    }

    @Test
    fun keepsSightingsFromDifferentPlacesInOneSecondApart() {
        val index = index(sighting("a", "2001-01-01T00:00:00.750Z"))

        assertNull(index.find(sighting("", "2001-01-01T00:00:00Z", latitude = 1.5)))
    }

    @Test
    fun keepsTwoMillisecondSightingsInOneSecondApart() {
        val index = index(sighting("a", "2001-01-01T00:00:00.100Z"))

        assertNull(index.find(sighting("", "2001-01-01T00:00:00.900Z")))
    }

    @Test
    fun keepsOtherDevicesAndOtherSecondsApart() {
        val index = index(sighting("a", "2001-01-01T00:00:00Z"))

        assertNull(index.find(sighting("", "2001-01-01T00:00:00Z", address = OTHER_MAC)))
        assertNull(index.find(sighting("", "2001-01-01T00:00:01Z")))
    }

    @Test
    fun keepsTwoPlacesReportedForOneSecondAsTwoSightings() {
        // What restoring the store's own export does: two millisecond sightings in one second come
        // back with the same whole second.
        val index = MapImportIndex(emptyList())
        val first = sighting("", "2001-01-01T00:00:00Z")
        val second = sighting("", "2001-01-01T00:00:00Z", latitude = 1.5)

        assertNull(index.find(first))
        index.written(first.copy(id = "a"))

        assertNull(index.find(second))
        index.written(second.copy(id = "b"))
        assertEquals("a", index.find(first)?.id)
        assertEquals("b", index.find(second)?.id)
    }

    @Test
    fun updatesAStoredSightingWhosePositionMovedAFewMetres() {
        val index = index(sighting("a", "2001-01-01T00:00:00Z"))

        val found = index.find(sighting("", "2001-01-01T00:00:00Z", latitude = 1.00002))

        assertEquals("a", found?.id)
    }

    @Test
    fun neverOverwritesASightingFromSomewhereElse() {
        // Two places stored for one second; a file reports a third, then repeats the first.
        val index = index(
            sighting("x", "2001-01-01T00:00:00Z"),
            sighting("y", "2001-01-01T00:00:00Z", latitude = 1.5),
        )

        assertNull(index.find(sighting("", "2001-01-01T00:00:00Z", latitude = 2.0)))
        assertEquals("x", index.find(sighting("", "2001-01-01T00:00:00Z"))?.id)
    }

    @Test
    fun matchesASightingThatAnotherFileFormatNamesDifferently() {
        val index = index(sighting("a", "2001-01-01T00:00:00Z"))
        val other = sighting("", "2001-01-01T00:00:00Z").copy(locationProvider = "imported")

        assertEquals("a", index.find(other)?.id)
        assertNull(index.find(other.copy(locationProvider = VEHICLE_GPS_PROVIDER)))
    }

    @Test
    fun picksTheStoredSightingAtTheSamePlaceWhenTwoShareAnInstant() {
        val index = index(
            sighting("a", "2001-01-01T00:00:00Z"),
            sighting("b", "2001-01-01T00:00:00Z", latitude = 1.5),
        )

        val found = index.find(sighting("", "2001-01-01T00:00:00Z", latitude = 1.5))

        assertEquals("b", found?.id)
    }

    @Test
    fun matchesASightingWithoutATimeByPlaceAndKeepsTheStoredTime() {
        val index = index(sighting("a", "2001-01-01T00:00:00.250Z"))
        val undated = sighting("", "2009-09-09T09:09:09.999Z").copy(observedUtcUnknown = true)

        val found = index.find(undated)!!

        assertEquals("a", found.id)
        assertEquals(
            Instant.parse("2001-01-01T00:00:00.250Z"),
            undated.replacing(found).observedUtc,
        )
        assertNull(index.find(undated.copy(phoneLatitude = 1.5)))
        assertNull(index.find(undated.copy(deviceAddress = OTHER_MAC)))
    }

    @Test
    fun marksARowWhoseFileGaveNoTime() {
        val csv = MapHistoryCsv.encode(listOf(sighting("a", "2001-01-01T00:00:00Z")))

        val dated = MapHistoryCsv.decode(csv).single()
        val undated = MapHistoryCsv.decode(csv.replace("2001-01-01 00:00:00", "")).single()

        assertFalse(dated.observedUtcUnknown)
        assertTrue(undated.observedUtcUnknown)
    }

    @Test
    fun readsEncryptedFieldsOnlyForSightingsInTheSameSecond() {
        var addressReads = 0
        var positionReads = 0
        val stored = (0 until 100).map { second ->
            StoredMapSighting(
                id = "$second",
                observedUtc = Instant.parse("2001-01-01T00:00:00Z").plusSeconds(second.toLong()),
                address = { addressReads++; MAC },
                provider = { "gps" },
                position = { positionReads++; 1.0 to -150.0 },
            )
        }
        val index = MapImportIndex(stored)

        repeat(2) { index.find(sighting("", "2001-01-01T00:00:42Z")) }

        assertEquals(1, addressReads)
        assertEquals(1, positionReads)
    }

    @Test
    fun findsEverySightingAgainAfterACsvRoundTrip() {
        val recorded = (0 until 20).map { i ->
            sighting("$i", "2001-01-01T00:00:00.123Z", address = "02:00:00:00:00:%02X".format(i))
        }

        val imported = MapHistoryCsv.decode(MapHistoryCsv.encode(recorded))
        val index = MapImportIndex(recorded.map(::StoredMapSighting))

        assertEquals(recorded.map { it.id }, imported.map { index.find(it)?.id })
    }

    private fun index(vararg stored: LocalMapObservation) =
        MapImportIndex(stored.map(::StoredMapSighting))

    private fun sighting(
        id: String,
        observedUtc: String,
        address: String = MAC,
        latitude: Double = 1.0,
    ) = LocalMapObservation(
        id = id,
        observedUtc = Instant.parse(observedUtc),
        deviceAddress = address,
        deviceName = "DR 00000001",
        classificationTier = MapCandidateTier.CONFIRMED_FORMAT,
        classificationEvidence = "test",
        rssi = -60,
        phoneLatitude = latitude,
        phoneLongitude = -150.0,
        phoneAccuracyMeters = 5f,
        locationProvider = "gps",
        estimatedRangeMeters = 10.0,
        confidenceRadiusMeters = 15.0,
    )

    private companion object {
        const val MAC = "02:00:00:00:AB:01"
        const val OTHER_MAC = "02:00:00:00:AB:02"
    }
}
