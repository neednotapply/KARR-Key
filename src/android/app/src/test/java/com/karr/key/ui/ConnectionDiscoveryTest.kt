package com.karr.key.ui

import com.karr.key.ble.BleSessionState
import com.karr.key.ble.DiscoveredDevice
import com.karr.key.ble.KarrCandidateTier
import com.karr.key.ble.KarrDeviceClassification
import com.karr.key.protocol.KarrVulnerabilityStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionDiscoveryTest {
    @Test
    fun scanningStatusKeepsDiscoveryCountsInTheResultsHeader() {
        val label = BleSessionState.Scanning.connectionStatusLabel()

        assertEquals("Scanning", label)
        assertFalse(label.contains("confirmed"))
        assertFalse(label.contains("possible"))
        assertFalse(label.contains("nearby"))
    }

    @Test
    fun connectionListKeepsPossibleMatchesVisibleAndSortsByStrongestRssi() {
        val devices = listOf(
            device(
                address = "00:00:00:00:00:01",
                name = "DR WEAKER01",
                rssi = -88,
                tier = KarrCandidateTier.CONFIRMED_FORMAT,
            ),
            device(
                address = "00:00:00:00:00:02",
                name = "KARR POSSIBLE",
                rssi = -30,
                tier = KarrCandidateTier.POSSIBLE,
            ),
            device(
                address = "00:00:00:00:00:03",
                name = "QT STRONG01",
                rssi = -51,
                tier = KarrCandidateTier.CONFIRMED_FORMAT,
            ),
            device(
                address = "00:00:00:00:00:04",
                name = "Nearby speaker",
                rssi = -20,
                tier = KarrCandidateTier.OTHER,
            ),
        )

        val karr = karrDevicesForConnection(devices)
        val other = otherDevicesForConnection(devices)
        assertEquals(
            listOf(
                "00:00:00:00:00:02",
                "00:00:00:00:00:03",
                "00:00:00:00:00:01",
            ),
            karr.map { it.address },
        )
        assertEquals(
            listOf("00:00:00:00:00:04"),
            other.map { it.address },
        )
        assertEquals(
            "3 KARR units / 4 nearby",
            scanCountLabel(
                karrUnitCount = karr.size,
                nearbyCount = devices.size,
            ),
        )
        assertEquals(
            "Possible KARR match: test",
            karr.first().classificationDescription(),
        )
        assertEquals("Probe connection", karr.first().connectionActionLabel())
        assertEquals("1 KARR unit / 4 nearby", scanCountLabel(1, devices.size))
    }

    @Test
    fun favoriteUnitSortsFirstRegardlessOfRssiAndAddressCase() {
        val devices = listOf(
            device("00:00:00:00:00:0A", "weak favorite", -95, KarrCandidateTier.CONFIRMED_FORMAT),
            device("00:00:00:00:00:02", "strong", -30, KarrCandidateTier.CONFIRMED_FORMAT),
            device("00:00:00:00:00:03", "middle", -60, KarrCandidateTier.POSSIBLE),
            device("00:00:00:00:00:04", "speaker", -20, KarrCandidateTier.OTHER),
        )

        assertEquals(
            listOf("00:00:00:00:00:0A", "00:00:00:00:00:02", "00:00:00:00:00:03"),
            karrDevicesForConnection(devices, "00:00:00:00:00:0a").map { it.address },
        )
        // A favorite that is not a KARR candidate is not pulled into the list.
        assertEquals(
            listOf("00:00:00:00:00:02", "00:00:00:00:00:03", "00:00:00:00:00:0A"),
            karrDevicesForConnection(devices, "00:00:00:00:00:04").map { it.address },
        )
    }

    @Test
    fun onlyKarrCandidatesCarryAnUnknownVulnerabilityStatus() {
        fun badge(tier: KarrCandidateTier, recorded: KarrVulnerabilityStatus? = null) =
            device("00:00:00:00:00:01", "unit", -40, tier).vulnerabilityBadgeStatus(recorded)

        assertEquals(
            KarrVulnerabilityStatus.UNKNOWN,
            badge(KarrCandidateTier.CONFIRMED_FORMAT),
        )
        assertEquals(KarrVulnerabilityStatus.UNKNOWN, badge(KarrCandidateTier.POSSIBLE))
        assertEquals(
            KarrVulnerabilityStatus.PATCHED,
            badge(KarrCandidateTier.CONFIRMED_FORMAT, KarrVulnerabilityStatus.PATCHED),
        )
        assertNull(badge(KarrCandidateTier.OTHER))
    }

    private fun device(
        address: String,
        name: String,
        rssi: Int,
        tier: KarrCandidateTier,
    ): DiscoveredDevice = DiscoveredDevice(
        address = address,
        name = name,
        rssi = rssi,
        connectable = true,
        classification = KarrDeviceClassification(
            tier = tier,
            evidence = "test",
        ),
    )
}
