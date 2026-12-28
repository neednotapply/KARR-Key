package com.karr.key.data

import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import javax.xml.parsers.SAXParser
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.ext.LexicalHandler
import org.xml.sax.helpers.DefaultHandler

/**
 * Decodes the KML written by the KARR WiGLE exporter: one `<Placemark>` per BLE device, at any
 * depth (the combined file nests them in county and city `<Folder>`s). Each placemark carries
 * its fields as `<ExtendedData><Data name="..."><value>` pairs named like the WiGLE CSV columns,
 * and its position as `<Point><coordinates>longitude,latitude[,altitude]`. Columns the KML does
 * not carry take the same defaults as an empty CSV column, and classification is the CSV
 * importer's own (see [MapHistoryCsv.RecordCollector]). `<name>` and `<description>` are for
 * people and are ignored.
 *
 * A placemark that can't become a sighting (no MAC, no usable point, not a KARR BLE device) is
 * counted in [MapHistoryImportContent.skippedCount] without failing the rest of the file. A
 * file that isn't well-formed XML fails as a whole.
 *
 * SAX is used because both Android and the desktop JVM ship it, and it streams.
 */
object MapHistoryKml {
    fun decodeContent(input: InputStream): MapHistoryImportContent =
        decodeContent(input, HARDENING_FEATURES)

    /**
     * [parserFeatures] is a parameter so a test can leave them out, which is how Android's
     * parser behaves, and exercise the DOCTYPE refusal that the phone relies on.
     */
    internal fun decodeContent(
        input: InputStream,
        parserFeatures: Map<String, Boolean>,
    ): MapHistoryImportContent {
        val handler = PlacemarkHandler()
        try {
            newParser(parserFeatures).parse(input, handler)
        } catch (failure: SAXException) {
            val line = (failure as? SAXParseException)?.lineNumber?.takeIf { it > 0 }
            throw unreadable(line, failure)
        } catch (failure: IOException) {
            // Includes bytes that aren't valid in the file's declared encoding.
            throw unreadable(line = null, failure)
        }
        return handler.content()
    }

    private fun unreadable(line: Int?, cause: Exception): IllegalArgumentException {
        val where = line?.let { " (line $it)" }.orEmpty()
        return IllegalArgumentException("Couldn't read that KML file$where.", cause)
    }

    /**
     * A parser for untrusted files. A DOCTYPE is refused (our exports never contain one), and
     * nothing a file points at is ever fetched, which rules out XXE.
     */
    private fun newParser(features: Map<String, Boolean>): SAXParser {
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        // Best effort: parsers differ in which of these they recognize (Android's knows none of
        // the Apache ones). The lexical handler below is what every parser enforces.
        features.forEach { (feature, enabled) ->
            runCatching { factory.setFeature(feature, enabled) }
        }
        return factory.newSAXParser().apply {
            setProperty("http://xml.org/sax/properties/lexical-handler", DoctypeRejecter)
        }
    }

    private val HARDENING_FEATURES = mapOf(
        "http://apache.org/xml/features/disallow-doctype-decl" to true,
        "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
        "http://xml.org/sax/features/external-general-entities" to false,
        "http://xml.org/sax/features/external-parameter-entities" to false,
    )

    private object DoctypeRejecter : LexicalHandler {
        override fun startDTD(name: String?, publicId: String?, systemId: String?) {
            throw SAXException("A DOCTYPE is not allowed.")
        }

        override fun endDTD() = Unit
        override fun startEntity(name: String?) = Unit
        override fun endEntity(name: String?) = Unit
        override fun startCDATA() = Unit
        override fun endCDATA() = Unit
        override fun comment(ch: CharArray?, start: Int, length: Int) = Unit
    }

    // Free text, kept as written so it matches the same field read from a CSV; the values the
    // importer parses are trimmed.
    private val VERBATIM_FIELDS = setOf("SSID", "KarrEvidence")

    private class PlacemarkHandler : DefaultHandler() {
        private val collector = MapHistoryCsv.RecordCollector()
        private var skipped = 0

        /** The open placemark's ExtendedData; null outside a placemark. */
        private var fields: MutableMap<String, String>? = null
        private var coordinates: String? = null
        private var dataName: String? = null
        private var inPoint = false

        /** Non-null only while inside an element whose text is wanted. */
        private var text: StringBuilder? = null

        fun content() = collector.content(skippedCount = skipped)

        // Never fetch anything a file points at, whatever the parser's features allow.
        override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
            InputSource(StringReader(""))

        override fun startElement(
            uri: String?,
            localName: String?,
            qName: String?,
            attributes: Attributes,
        ) {
            when (elementName(localName, qName)) {
                "Placemark" -> {
                    fields = mutableMapOf()
                    coordinates = null
                }
                "Data" -> dataName = attributes.getValue("name")
                "Point" -> inPoint = true
                "value" -> if (fields != null && dataName != null) text = StringBuilder()
                // Only a Point locates the device; lines and polygons have coordinates too.
                "coordinates" -> if (fields != null && inPoint) text = StringBuilder()
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            text?.append(ch, start, length)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            when (elementName(localName, qName)) {
                "value" -> {
                    val name = dataName
                    val value = text
                    if (name != null && value != null) {
                        val raw = value.toString()
                        fields?.put(name, if (name in VERBATIM_FIELDS) raw else raw.trim())
                    }
                    text = null
                }
                "coordinates" -> {
                    text?.let { coordinates = it.toString() }
                    text = null
                }
                "Data" -> dataName = null
                "Point" -> inPoint = false
                "Placemark" -> {
                    fields?.let { if (!addPlacemark(it, coordinates)) skipped++ }
                    fields = null
                }
            }
        }

        private fun addPlacemark(data: Map<String, String>, point: String?): Boolean {
            val (latitude, longitude) = parsePoint(point) ?: return false
            // The position comes from the Point alone, overriding any same-named data.
            val columns = data + mapOf(
                "CurrentLatitude" to latitude.toString(),
                "CurrentLongitude" to longitude.toString(),
            )
            return collector.add { name -> columns[name]?.takeIf(String::isNotBlank) }
        }

        private fun elementName(localName: String?, qName: String?): String =
            localName?.takeIf(String::isNotEmpty) ?: qName.orEmpty().substringAfter(':')

        /** `longitude,latitude[,altitude]` to latitude and longitude, or null if unusable. */
        private fun parsePoint(point: String?): Pair<Double, Double>? {
            val parts = point?.split(',') ?: return null
            val longitude = parts.getOrNull(0)?.trim()?.toDoubleOrNull() ?: return null
            val latitude = parts.getOrNull(1)?.trim()?.toDoubleOrNull() ?: return null
            // Also rejects NaN, which is outside every range.
            if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
            return latitude to longitude
        }
    }
}
