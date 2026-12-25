package com.karr.key.auto

import com.karr.key.ble.BleSessionState
import com.karr.key.ble.DiscoveredDevice
import com.karr.key.ble.KarrCandidateTier
import com.karr.key.ble.KarrDeviceClassification
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The car scan list's device selection: favorite-first ordering, candidate filtering and the host cap. */
@OptIn(ExperimentalCoroutinesApi::class)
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
    fun theListIsCappedToTheHostLimitLeavingRoomForTheStopAndMapRows() {
        val devices = (1..10).map { unit("00:00:00:00:00:" + it.toString().padStart(2, '0'), rssi = -it) }
        val trailingRows = scanStateActions(BleSessionState.Scanning).size + 1

        // limit 6 -> show 4, then Stop scanning and the map row.
        assertEquals(4, carConnectDevices(devices, favoriteAddress = null, contentLimit = 6).size)
        listOf(3, 6, 7, 10, 12, 100).forEach { limit ->
            val shown = carConnectDevices(devices, favoriteAddress = null, contentLimit = limit).size
            assertEquals("limit $limit", minOf(devices.size, limit - trailingRows), shown)
            assertTrue("limit $limit", shown + trailingRows <= limit)
        }
        // A degenerate tiny limit still shows at least one unit.
        assertEquals(1, carConnectDevices(devices, favoriteAddress = null, contentLimit = 1).size)
    }

    @Test
    fun shownRowsKeepTheirOrderWhenSignalsChangeAndNewUnitsAreAppended() {
        val devices = listOf(
            unit("11:11:11:11:11:11", rssi = -80),
            unit("22:22:22:22:22:22", rssi = -40),
            unit("33:33:33:33:33:33", rssi = -20),
        )

        val ordered = carConnectDevices(
            devices,
            favoriteAddress = null,
            contentLimit = 6,
            shownOrder = listOf("11:11:11:11:11:11", "22:22:22:22:22:22"),
        )

        assertEquals(
            listOf("11:11:11:11:11:11", "22:22:22:22:22:22", "33:33:33:33:33:33"),
            ordered.map { it.address },
        )
    }

    @Test
    fun aFavoriteFoundLaterStillLeads() {
        val devices = listOf(
            unit("11:11:11:11:11:11", rssi = -40),
            unit("22:22:22:22:22:22", rssi = -80),
        )

        val ordered = carConnectDevices(
            devices,
            favoriteAddress = "22:22:22:22:22:22",
            contentLimit = 2,
            shownOrder = listOf("11:11:11:11:11:11"),
        )

        assertEquals(listOf("22:22:22:22:22:22"), ordered.map { it.address })
    }

    @Test
    fun theScanListRefreshesForAddedDevicesButNotForSignalChanges() = runTest {
        val devices = MutableStateFlow(emptyList<DiscoveredDevice>())
        val emitted = mutableListOf<Set<String>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            devices
                .visibleAddressChanges { carConnectDevices(it, favoriteAddress = null, contentLimit = 6) }
                .toList(emitted)
        }

        devices.value = listOf(unit("11:11:11:11:11:11", rssi = -40))
        devices.value = listOf(unit("11:11:11:11:11:11", rssi = -70))
        devices.value = listOf(
            unit("11:11:11:11:11:11", rssi = -70),
            unit("22:22:22:22:22:22", rssi = -30),
        )
        // Reordering by signal alone is not a change either.
        devices.value = listOf(
            unit("22:22:22:22:22:22", rssi = -90),
            unit("11:11:11:11:11:11", rssi = -20),
        )

        assertEquals(
            listOf(
                emptySet(),
                setOf("11:11:11:11:11:11"),
                setOf("11:11:11:11:11:11", "22:22:22:22:22:22"),
            ),
            emitted,
        )
    }

    @Test
    fun theFavoriteRowIsLabeledOnItsSecondaryLine() {
        val device = unit("AA:BB:CC:DD:EE:01", rssi = -60)

        assertEquals("Favorite \u00b7 Signal -60 dBm", carScanRowText(device, "aa:bb:cc:dd:ee:01"))
        assertEquals("Signal -60 dBm", carScanRowText(device, "11:22:33:44:55:66"))
        assertEquals("Signal -60 dBm", carScanRowText(device, null))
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
