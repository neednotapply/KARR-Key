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

    @Test
    fun orderedForConnectionPutsTheFavoriteFirstEvenWithAWeakerSignal() {
        val stronger = unit("11:22:33:44:55:66", rssi = -40)
        val favorite = unit("AA:BB:CC:DD:EE:01", rssi = -85)

        val ordered = listOf(stronger, favorite).orderedForConnection("AA:BB:CC:DD:EE:01")

        assertEquals(listOf("AA:BB:CC:DD:EE:01", "11:22:33:44:55:66"), ordered.map { it.address })
    }

    @Test
    fun orderedForConnectionMatchesTheFavoriteCaseInsensitively() {
        val stronger = unit("11:22:33:44:55:66", rssi = -40)
        val favorite = unit("AA:BB:CC:DD:EE:01", rssi = -85)

        val ordered = listOf(stronger, favorite).orderedForConnection("aa:bb:cc:dd:ee:01")

        assertEquals("AA:BB:CC:DD:EE:01", ordered.first().address)
    }

    @Test
    fun orderedForConnectionWithoutAFavoriteIsStrongestSignalThenName() {
        val weak = unit("33:33:33:33:33:33", rssi = -70, name = "Zeta")
        val strongBeta = unit("11:11:11:11:11:11", rssi = -45, name = "Beta")
        val strongAlpha = unit("22:22:22:22:22:22", rssi = -45, name = "Alpha")

        val ordered = listOf(weak, strongBeta, strongAlpha).orderedForConnection(favoriteAddress = null)

        // -45 ahead of -70; tied signal breaks by name (Alpha before Beta).
        assertEquals(
            listOf("22:22:22:22:22:22", "11:11:11:11:11:11", "33:33:33:33:33:33"),
            ordered.map { it.address },
        )
    }

    private fun unit(address: String, rssi: Int, name: String? = null): DiscoveredDevice =
        DiscoveredDevice(
            address = address,
            name = name,
            rssi = rssi,
            connectable = true,
            classification = KarrDeviceClassification(
                tier = KarrCandidateTier.CONFIRMED_FORMAT,
                evidence = "test",
            ),
        )
}
