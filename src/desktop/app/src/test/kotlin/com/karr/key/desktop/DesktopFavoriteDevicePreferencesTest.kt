package com.karr.key.desktop

import com.karr.key.desktop.data.DesktopFavoriteDevicePreferences
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopFavoriteDevicePreferencesTest {
    private val file = Files.createTempDirectory("karr-favorite-test").resolve("favorite-device.json")

    @Test
    fun favoritePersistsUppercasedAndClears() {
        val preferences = DesktopFavoriteDevicePreferences(file)
        assertNull(preferences.favoriteAddress)
        assertNull(preferences.favoriteName)

        preferences.favoriteAddress = "aa:bb:cc:dd:ee:0f"
        preferences.favoriteName = "DR 1A2B3C4"
        val reopened = DesktopFavoriteDevicePreferences(file)
        assertEquals("AA:BB:CC:DD:EE:0F", reopened.favoriteAddress)
        assertEquals("DR 1A2B3C4", reopened.favoriteName)

        reopened.favoriteAddress = null
        reopened.favoriteName = null
        assertNull(DesktopFavoriteDevicePreferences(file).favoriteAddress)
        assertNull(DesktopFavoriteDevicePreferences(file).favoriteName)
    }

    @Test
    fun favoriteAutoConnectEnabledDefaultsFalseAndRoundTrips() {
        val preferences = DesktopFavoriteDevicePreferences(file)
        assertFalse(preferences.favoriteAutoConnectEnabled)

        preferences.favoriteAutoConnectEnabled = true
        val reopened = DesktopFavoriteDevicePreferences(file)
        assertTrue(reopened.favoriteAutoConnectEnabled)
    }
}
