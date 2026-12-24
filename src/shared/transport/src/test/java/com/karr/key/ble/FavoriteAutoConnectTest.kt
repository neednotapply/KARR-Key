package com.karr.key.ble

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoriteAutoConnectTest {
    @Test
    fun matchesTheFavoriteAndReturnsTrue() {
        val result = shouldConnectFavorite(
            observation = observation("aa:bb:cc:dd:ee:01"),
            favoriteAddress = "AA:BB:CC:DD:EE:01",
            enabled = true,
            isScanning = true,
        )

        assertTrue(result)
    }

    @Test
    fun returnsFalseForANonFavoriteAddress() {
        val result = shouldConnectFavorite(
            observation = observation("11:22:33:44:55:66"),
            favoriteAddress = "AA:BB:CC:DD:EE:01",
            enabled = true,
            isScanning = true,
        )

        assertFalse(result)
    }

    @Test
    fun falseWhenDisabled() {
        val result = shouldConnectFavorite(
            observation = observation("aa:bb:cc:dd:ee:01"),
            favoriteAddress = "AA:BB:CC:DD:EE:01",
            enabled = false,
            isScanning = true,
        )

        assertFalse(result)
    }

    @Test
    fun falseWhenFavoriteAddressIsNull() {
        val result = shouldConnectFavorite(
            observation = observation("aa:bb:cc:dd:ee:01"),
            favoriteAddress = null,
            enabled = true,
            isScanning = true,
        )

        assertFalse(result)
    }

    @Test
    fun falseWhenFavoriteAddressIsBlank() {
        val result = shouldConnectFavorite(
            observation = observation("aa:bb:cc:dd:ee:01"),
            favoriteAddress = "  ",
            enabled = true,
            isScanning = true,
        )

        assertFalse(result)
    }

    @Test
    fun falseWhenNotScanning() {
        val result = shouldConnectFavorite(
            observation = observation("aa:bb:cc:dd:ee:01"),
            favoriteAddress = "AA:BB:CC:DD:EE:01",
            enabled = true,
            isScanning = false,
        )

        assertFalse(result)
    }

    @Test
    fun matchIsCaseInsensitive() {
        val result = shouldConnectFavorite(
            observation = observation("AA:BB:CC:DD:EE:01"),
            favoriteAddress = "aa:bb:cc:dd:ee:01",
            enabled = true,
            isScanning = true,
        )

        assertTrue(result)
    }

    @Test
    fun falseWhenDeviceIsNotConnectionEligible() {
        val result = shouldConnectFavorite(
            observation = observation("aa:bb:cc:dd:ee:01", tier = KarrCandidateTier.POSSIBLE),
            favoriteAddress = "AA:BB:CC:DD:EE:01",
            enabled = true,
            isScanning = true,
        )

        assertFalse(result)
    }

    private fun observation(
        address: String,
        tier: KarrCandidateTier = KarrCandidateTier.CONFIRMED_FORMAT,
    ): BleScanObservation = BleScanObservation(
        device = DiscoveredDevice(
            address = address,
            name = "My car",
            rssi = -50,
            connectable = true,
            classification = KarrDeviceClassification(tier = tier, evidence = "test"),
        ),
        observedUtcMillis = 0L,
        observedElapsedRealtimeMillis = 0L,
    )
}
