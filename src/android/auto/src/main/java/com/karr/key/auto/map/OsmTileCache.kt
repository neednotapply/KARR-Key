package com.karr.key.auto.map

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Fetches and caches OpenStreetMap raster tiles (the same MAPNIK tiles the phone map draws) for the
 * car surface renderer. [tile] returns a cached bitmap immediately or null while it loads one in the
 * background, invoking [onTileLoaded] when a fetch completes so the renderer can repaint.
 *
 * Two tiers: decoded bitmaps in memory, and the downloaded PNGs on disk under [cacheDir] so they
 * survive cold starts. The disk tier is bounded to 64 MiB and drops tiles unused for 30 days.
 * OSM's tile-usage policy requires an identifying User-Agent, asks clients to cache and discourages
 * bulk downloading; this research/sideloaded build only fetches the tiles it draws.
 */
internal class OsmTileCache(
    cacheDir: File,
    private val onTileLoaded: () -> Unit,
) {
    private val memory = object : LruCache<String, Bitmap>(maxCacheBytes()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val disk = OsmTileDiskStore(File(cacheDir, DISK_DIR), DISK_MAX_BYTES, DISK_MAX_AGE_MS)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val executor = Executors.newFixedThreadPool(TILE_THREADS)

    fun tile(z: Int, x: Int, y: Int): Bitmap? {
        val key = "$z/$x/$y"
        memory.get(key)?.let { return it }
        if (inFlight.add(key)) {
            executor.execute {
                val bitmap = runCatching { loadFromDisk(key) ?: fetch(key, z, x, y) }.getOrNull()
                if (bitmap != null) memory.put(key, bitmap)
                inFlight.remove(key)
                if (bitmap != null) onTileLoaded()
            }
        }
        return null
    }

    fun shutdown() {
        executor.shutdownNow()
        memory.evictAll()
    }

    private fun loadFromDisk(key: String): Bitmap? = disk.get(key)?.let(::decode)

    private fun fetch(key: String, z: Int, x: Int, y: Int): Bitmap? {
        val bytes = download(z, x, y) ?: return null
        // Only persist bytes that actually decode: a (rare) 200 body that isn't a PNG must not sit on
        // disk, or every later render of that tile would re-read it, fail to decode, and re-fetch.
        val bitmap = decode(bytes) ?: return null
        disk.put(key, bytes)
        return bitmap
    }

    private fun decode(bytes: ByteArray): Bitmap? =
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

    private fun download(z: Int, x: Int, y: Int): ByteArray? {
        val connection = URL("https://tile.openstreetmap.org/$z/$x/$y.png")
            .openConnection() as HttpURLConnection
        return connection.runCatching {
            setRequestProperty("User-Agent", USER_AGENT)
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            if (responseCode != HttpURLConnection.HTTP_OK) return@runCatching null
            inputStream.use { it.readBytes() }
        }.also { connection.disconnect() }.getOrNull()
    }

    private companion object {
        const val TILE_THREADS = 4
        const val TIMEOUT_MS = 8_000
        const val DISK_DIR = "osm_tiles"
        const val DISK_MAX_BYTES = 64L * 1024 * 1024
        const val DISK_MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000
        const val USER_AGENT =
            "KARR-Key/1.0 (Android Auto research build; +https://github.com/neednotapply/KARR-Key)"

        fun maxCacheBytes(): Int =
            (Runtime.getRuntime().maxMemory() / 8).coerceIn(8L * 1024 * 1024, 48L * 1024 * 1024)
                .toInt()
    }
}
