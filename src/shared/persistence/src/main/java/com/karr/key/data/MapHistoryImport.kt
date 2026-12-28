package com.karr.key.data

import java.io.BufferedInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Decodes a map-history file of any supported format: a WiGLE CSV ([MapHistoryCsv]) or a KML
 * export ([MapHistoryKml]), either one optionally gzip-compressed (WiGLE's own export is
 * `.csv.gz`).
 *
 * The format is read from the content, not the file name or MIME type, since Android content
 * providers don't reliably report either.
 */
object MapHistoryImport {
    /** Reads [source] to the end; closing it remains the caller's job. */
    fun decode(source: InputStream): MapHistoryImportContent {
        val stream = decompressed(BufferedInputStream(source))
        return if (looksLikeXml(stream)) {
            MapHistoryKml.decodeContent(stream)
        } else {
            // Streamed line by line: a real WiGLE export can be too large to hold as one String.
            MapHistoryCsv.decodeContent(stream.bufferedReader(Charsets.UTF_8).lineSequence())
        }
    }

    private fun decompressed(stream: BufferedInputStream): BufferedInputStream {
        val magic = stream.peek(2)
        val gzipped = magic.size == 2 && magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte()
        return if (gzipped) BufferedInputStream(GZIPInputStream(stream)) else stream
    }

    /** XML starts with `<`, possibly after a byte-order mark or blank space; a CSV never does. */
    private fun looksLikeXml(stream: BufferedInputStream): Boolean =
        stream.peek(SNIFF_BYTES).firstOrNull { it !in IGNORED_LEADING_BYTES } == '<'.code.toByte()

    private fun BufferedInputStream.peek(count: Int): ByteArray {
        mark(count)
        val buffer = ByteArray(count)
        var filled = 0
        while (filled < count) {
            val read = read(buffer, filled, count - filled)
            if (read < 0) break
            filled += read
        }
        reset()
        return buffer.copyOf(filled)
    }

    private const val SNIFF_BYTES = 512

    // Whitespace, the UTF-8 and UTF-16 byte-order marks, and the zero half of UTF-16 text.
    private val IGNORED_LEADING_BYTES: Set<Byte> =
        setOf(0x20, 0x09, 0x0a, 0x0d, 0x00, 0xef, 0xbb, 0xbf, 0xfe, 0xff)
            .map { it.toByte() }
            .toSet()
}
