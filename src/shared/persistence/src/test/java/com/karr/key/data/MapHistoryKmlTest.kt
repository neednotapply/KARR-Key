package com.karr.key.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val LARGE_FILE_PLACEMARKS = 20_000

class MapHistoryKmlTest {
    @Test
    fun decodesAConfirmedFormatPlacemark() {
        val content = decode(document(placemark()))

        assertEquals(
            listOf(
                LocalMapObservation(
                    id = "",
                    observedUtc = Instant.parse("2024-05-01T12:34:56Z"),
                    deviceAddress = "02:00:00:00:00:AB",
                    deviceName = "QT 1A2B3C4D",
                    classificationTier = MapCandidateTier.CONFIRMED_FORMAT,
                    classificationEvidence = "Recovered QT serial format",
                    rssi = -80,
                    phoneLatitude = 12.5,
                    phoneLongitude = -98.75,
                    phoneAccuracyMeters = 50f,
                    locationProvider = "wigle",
                    estimatedRangeMeters = 7.5,
                    confidenceRadiusMeters = 57.5,
                ),
            ),
            content.observations,
        )
        assertEquals(0, content.skippedCount)
        assertTrue(content.readsByAddress.isEmpty())
        assertTrue(content.profilesByAddress.isEmpty())
    }

    @Test
    fun trustsTheStoredPossibleTierAndEvidence() {
        // The name alone would classify as CONFIRMED_FORMAT; the stored tier wins, as in CSV.
        val observation = decode(
            document(placemark(tier = "POSSIBLE", evidence = "Seen by \"another\" rule & <more>")),
        ).observations.single()

        assertEquals(MapCandidateTier.POSSIBLE, observation.classificationTier)
        assertEquals("Seen by \"another\" rule & <more>", observation.classificationEvidence)
    }

    @Test
    fun readsCoordinatesAsLongitudeThenLatitudeAndTrimsThem() {
        val observation = decode(
            document(placemark(coordinates = "\n    -98.75,12.5,0\n  ")),
        ).observations.single()

        assertEquals(12.5, observation.phoneLatitude, 0.0)
        assertEquals(-98.75, observation.phoneLongitude, 0.0)
    }

    @Test
    fun takesThePositionFromThePointNotFromExtendedData() {
        val content = decode(
            document(
                placemark(
                    extra = data("CurrentLatitude", "1.0") + data("CurrentLongitude", "2.0"),
                ),
                placemark(
                    mac = "02:00:00:00:00:02",
                    coordinates = null,
                    extra = data("CurrentLatitude", "1.0") + data("CurrentLongitude", "2.0"),
                ),
            ),
        )

        val observation = content.observations.single()
        assertEquals(12.5, observation.phoneLatitude, 0.0)
        assertEquals(-98.75, observation.phoneLongitude, 0.0)
        assertEquals(1, content.skippedCount)
    }

    @Test
    fun findsPlacemarksNestedInCountyAndCityFolders() {
        val content = decode(
            document(
                "<Folder><name>County A</name>" +
                    "<Folder><name>City A</name>" +
                    placemark(mac = "02:00:00:00:00:01") +
                    placemark(mac = "02:00:00:00:00:02") +
                    "</Folder>" +
                    "<Folder><name>City B</name>" +
                    placemark(mac = "02:00:00:00:00:03") +
                    "</Folder></Folder>",
                "<Folder><name>County B</name><Folder><name>City C</name>" +
                    placemark(mac = "02:00:00:00:00:04") +
                    "</Folder></Folder>",
            ),
        )

        assertEquals(
            (1..4).map { "02:00:00:00:00:0$it" },
            content.observations.map { it.deviceAddress },
        )
        assertEquals(0, content.skippedCount)
    }

    @Test
    fun skipsMalformedPlacemarksWithoutLosingTheRestOfTheFile() {
        val content = decode(
            document(
                placemark(mac = ""),
                placemark(mac = null),
                placemark(coordinates = null),
                placemark(coordinates = ""),
                placemark(coordinates = "-98.75"),
                placemark(coordinates = "west,north,0"),
                placemark(coordinates = "NaN,NaN,0"),
                // Latitude and longitude swapped: -98.75 is no latitude.
                placemark(coordinates = "12.5,-98.75,0"),
                placemark(rssi = "strong"),
                placemark(type = "WIFI"),
                // A line's coordinates don't locate a device.
                placemark(
                    coordinates = null,
                    extra = "",
                    geometry = "<LineString><coordinates>-98.75,12.5,0 -98,12,0</coordinates></LineString>",
                ),
                "<Placemark><name>A landmark</name></Placemark>",
                placemark(mac = "02:00:00:00:00:99"),
            ),
        )

        assertEquals(listOf("02:00:00:00:00:99"), content.observations.map { it.deviceAddress })
        assertEquals(12, content.skippedCount)
    }

    @Test
    fun classifiesByNameWhenTheTierIsAbsentAndDropsOtherDevices() {
        val content = decode(
            document(
                placemark(mac = "02:00:00:00:00:01", name = "DR 1A2B3C4D", tier = null),
                placemark(mac = "02:00:00:00:00:02", name = "Fitness band", tier = null),
                placemark(mac = "02:00:00:00:00:03", name = "", tier = null),
            ),
        )

        val observation = content.observations.single()
        assertEquals("02:00:00:00:00:01", observation.deviceAddress)
        assertEquals(MapCandidateTier.CONFIRMED_FORMAT, observation.classificationTier)
        assertEquals("Recovered DR serial format", observation.classificationEvidence)
        assertEquals(2, content.skippedCount)
    }

    @Test
    fun leavesAnEmptyDeviceNameNull() {
        assertNull(decode(document(placemark(name = ""))).observations.single().deviceName)
    }

    @Test
    fun matchesTheEquivalentWigleCsvExactly() {
        val csv = buildString {
            appendLine("WigleWifi-1.4,appRelease=1.0.3")
            appendLine(
                "MAC,SSID,AuthMode,FirstSeen,Channel,RSSI,CurrentLatitude,CurrentLongitude," +
                    "AltitudeMeters,AccuracyMeters,Type,KarrTier,KarrEvidence," +
                    "EstimatedRangeMeters,ConfidenceRadiusMeters,LocationProvider," +
                    "KarrReadData,KarrDeviceProfile",
            )
            appendLine(
                "02:00:00:00:00:AB,QT 1A2B3C4D,[BLE],2024-05-01 12:34:56,0,-80,12.5,-98.75," +
                    "0.0,50.0,BLE,CONFIRMED_FORMAT,Recovered QT serial format,7.5,57.5,wigle,,",
            )
        }

        assertEquals(
            MapHistoryCsv.decodeContent(csv).observations,
            decode(document(placemark())).observations,
        )
    }

    @Test
    fun keepsFreeTextAsWrittenAndTrimsParsedValues() {
        // The exporter can leave a trailing space on a name, and its CSV carried the same one.
        val observation = decode(
            document(
                placemark(mac = " 02:00:00:00:00:01\n", name = "QT 1A2B3C4D ", rssi = " -80 "),
            ),
        ).observations.single()

        assertEquals("QT 1A2B3C4D ", observation.deviceName)
        assertEquals("02:00:00:00:00:01", observation.deviceAddress)
        assertEquals(-80, observation.rssi)
    }

    @Test
    fun acceptsANamespacePrefixAndIgnoresDescriptionMarkup() {
        val kml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
            "<k:kml xmlns:k=\"http://www.opengis.net/kml/2.2\"><k:Document><k:Placemark>" +
            "<k:description><![CDATA[<!DOCTYPE html><value>not data</value>]]></k:description>" +
            "<k:ExtendedData>" +
            listOf("MAC" to "02:00:00:00:00:01", "Type" to "BLE", "RSSI" to "-60")
                .joinToString("") { (key, value) ->
                    "<k:Data name=\"$key\"><k:value>$value</k:value></k:Data>"
                } +
            "<k:Data name=\"SSID\"><k:value>DR 1A2B3C4D</k:value></k:Data>" +
            "</k:ExtendedData>" +
            "<k:Point><k:coordinates>-98.75,12.5</k:coordinates></k:Point>" +
            "</k:Placemark></k:Document></k:kml>"

        assertEquals("02:00:00:00:00:01", decode(kml).observations.single().deviceAddress)
    }

    @Test
    fun refusesADoctypeAndNeverReadsAnExternalEntity() {
        val secret = File.createTempFile("kml-xxe", ".txt").apply {
            writeText("02:00:00:00:00:66")
            deleteOnExit()
        }
        val kml = "<?xml version=\"1.0\"?>" +
            "<!DOCTYPE kml [<!ENTITY leak SYSTEM \"${secret.toURI()}\">]>" +
            "<kml><Document>${placemark(mac = "&leak;")}</Document></kml>"

        assertThrows(IllegalArgumentException::class.java) { decode(kml) }
        // Without the parser features, as on Android, the refusal must still happen.
        val failure = assertThrows(IllegalArgumentException::class.java) {
            MapHistoryKml.decodeContent(kml.toByteArray().inputStream(), parserFeatures = emptyMap())
        }
        assertEquals("A DOCTYPE is not allowed.", failure.cause?.message)
    }

    @Test
    fun failsTheWholeFileWithAReadableMessageWhenTheXmlIsBroken() {
        val truncated = document(placemark()).dropLast(40)

        val failure = assertThrows(IllegalArgumentException::class.java) { decode(truncated) }

        assertTrue(failure.message.orEmpty().startsWith("Couldn't read that KML file"))
        assertNotNull(failure.cause)
    }

    @Test
    fun decodesALargeFile() {
        val kml = document(
            *Array(LARGE_FILE_PLACEMARKS) { index ->
                placemark(mac = "02:00:00:00:%02X:%02X".format(index / 256, index % 256))
            },
        )

        val content = decode(kml)

        assertEquals(LARGE_FILE_PLACEMARKS, content.observations.size)
        assertEquals(LARGE_FILE_PLACEMARKS, content.observations.map { it.deviceAddress }.toSet().size)
    }

    @Test
    fun importPicksTheDecoderFromTheContent() {
        val kml = document(placemark())
        val csv = MapHistoryCsv.encode(decode(kml).observations)
        val byteOrderMark = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte())
        val files = mapOf(
            "KML" to kml.toByteArray(),
            "KML with a byte-order mark" to byteOrderMark + kml.toByteArray(),
            "KML with leading blank lines" to "\r\n\r\n<kml>${placemark()}</kml>".toByteArray(),
            "UTF-16 KML" to kml.replace("UTF-8", "UTF-16").toByteArray(Charsets.UTF_16),
            "gzipped KML" to gzip(kml.toByteArray()),
            "CSV" to csv.toByteArray(),
            "gzipped CSV" to gzip(csv.toByteArray()),
        )

        files.forEach { (label, bytes) ->
            val content = MapHistoryImport.decode(bytes.inputStream())
            assertEquals(
                label,
                listOf("02:00:00:00:00:AB"),
                content.observations.map { it.deviceAddress },
            )
        }
    }

    @Test
    fun importReturnsNothingForAnEmptyFile() {
        assertTrue(MapHistoryImport.decode(ByteArray(0).inputStream()).observations.isEmpty())
    }

    private fun decode(kml: String): MapHistoryImportContent =
        MapHistoryKml.decodeContent(kml.toByteArray().inputStream())

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    private fun document(vararg body: String): String =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<kml xmlns=\"http://www.opengis.net/kml/2.2\">\n" +
            "<Document>\n<name>Synthetic export</name>\n${body.joinToString("")}</Document>\n</kml>\n"

    private fun data(key: String, value: String): String =
        "<Data name=\"$key\"><value>$value</value></Data>\n"

    /** One placemark as the exporter writes it, with synthetic values. Null omits a field. */
    private fun placemark(
        mac: String? = "02:00:00:00:00:ab",
        name: String = "QT 1A2B3C4D",
        type: String = "BLE",
        rssi: String = "-80",
        tier: String? = "CONFIRMED_FORMAT",
        evidence: String = "Recovered QT serial format",
        coordinates: String? = "-98.75,12.5,0",
        extra: String = "",
        geometry: String = coordinates?.let { "<Point><coordinates>$it</coordinates></Point>\n" }
            .orEmpty(),
    ): String {
        val fields = listOfNotNull(
            mac?.let { "MAC" to it },
            "SSID" to name,
            "Type" to type,
            "FirstSeen" to "2024-05-01 12:34:56",
            "RSSI" to rssi,
            tier?.let { "KarrTier" to it },
            tier?.let { "KarrEvidence" to evidence.xmlEscaped() },
            "EstimatedRangeMeters" to "7.5",
            "ConfidenceRadiusMeters" to "57.5",
            "LocationProvider" to "wigle",
        )
        return "<Placemark>\n<name>$name</name>\n" +
            "<description>MAC: $mac\nSource: WiGLE</description>\n" +
            "<ExtendedData>\n" +
            fields.joinToString("") { (key, value) -> data(key, value) } +
            extra +
            "</ExtendedData>\n" +
            geometry +
            "</Placemark>\n"
    }

    private fun String.xmlEscaped(): String = replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}
