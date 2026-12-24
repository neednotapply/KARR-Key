package com.karr.key.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FavoriteSelectionTest {
    @Test
    fun starringANewUnitStoresTheUppercasedAddressAndName() {
        val next = nextFavorite(current = null, tapped = device("aa:bb:cc:dd:ee:01", "My car"))

        assertEquals("AA:BB:CC:DD:EE:01", next.address)
        assertEquals("My car", next.name)
    }

    @Test
    fun starringTheCurrentFavoriteClearsItRegardlessOfAddressCase() {
        val next = nextFavorite(
            current = "AA:BB:CC:DD:EE:01",
            tapped = device("aa:bb:cc:dd:ee:01", "My car"),
        )

        assertNull(next.address)
        assertNull(next.name)
    }

    @Test
    fun starringADifferentUnitReplacesThePreviousFavorite() {
        val next = nextFavorite(
            current = "AA:BB:CC:DD:EE:01",
            tapped = device("11:22:33:44:55:66", "Other unit"),
        )

        assertEquals("11:22:33:44:55:66", next.address)
        assertEquals("Other unit", next.name)
    }

    private fun device(address: String, name: String?): DiscoveredDevice = DiscoveredDevice(
        address = address,
        name = name,
        rssi = -50,
        connectable = true,
        classification = KarrDeviceClassification(
            tier = KarrCandidateTier.CONFIRMED_FORMAT,
            evidence = "test",
        ),
    )
}
