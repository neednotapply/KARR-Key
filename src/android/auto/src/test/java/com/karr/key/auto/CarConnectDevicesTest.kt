package com.karr.key.auto

import com.karr.key.ble.DiscoveredDevice
import com.karr.key.ble.KarrCandidateTier
import com.karr.key.ble.KarrDeviceClassification
import org.junit.Assert.assertEquals
import org.junit.Test

/** The car scan list's device selection: favorite-first ordering, candidate filtering and the host cap. */
class CarConnectDevicesTest {

    @Test
    fun favoriteIsListedFirstEvenWithAWeakerSignal() {
        val devices = listOf(
            unit("11:22:33:44:55:66", rssi = -40),
            unit("AA:BB:CC:DD:EE:01", rssi = -85),
        )

        val ordered = carConnectDevices(devices, favoriteAddress = "aa:bb:cc:dd:ee:01", contentLimit = 6)

        assertEquals(listOf("AA:BB:CC:DD:EE:01", "11:22:33:44:55:66"), ordered.map { it.address })
    }

    @Test
    fun onlyManualProbeEligibleUnitsAreShown() {
        val devices = listOf(
            unit("11:11:11:11:11:11", rssi = -40),
            unit("22:22:22:22:22:22", rssi = -30, connectable = false),
            unit("33:33:33:33:33:33", rssi = -35, tier = KarrCandidateTier.OTHER),
        )

        val ordered = carConnectDevices(devices, favoriteAddress = null, contentLimit = 6)

        assertEquals(listOf("11:11:11:11:11:11"), ordered.map { it.address })
    }

    @Test
    fun theListIsCappedToTheHostLimitReservingTheMapRowSlot() {
        val devices = (1..10).map { unit("00:00:00:00:00:" + it.toString().padStart(2, '0'), rssi = -it) }

        // limit 6 -> show 5 (one slot reserved for the always-appended map row).
        assertEquals(5, carConnectDevices(devices, favoriteAddress = null, contentLimit = 6).size)
        // A degenerate tiny limit still shows at least one unit.
        assertEquals(1, carConnectDevices(devices, favoriteAddress = null, contentLimit = 1).size)
    }

    private fun unit(
        address: String,
        rssi: Int,
        connectable: Boolean = true,
        tier: KarrCandidateTier = KarrCandidateTier.CONFIRMED_FORMAT,
        name: String? = null,
    ): DiscoveredDevice = DiscoveredDevice(
        address = address,
        name = name,
        rssi = rssi,
        connectable = connectable,
        classification = KarrDeviceClassification(tier = tier, evidence = "test"),
    )
}
