package com.karr.key.auto.map

import java.io.File

/**
 * A small size- and age-bounded byte cache on disk, one flat file per key. Plain JVM (no android.*)
 * so it is unit-testable. A file's lastModified is its last use: entries unused for longer than
 * [maxAgeMillis] expire, and when the directory outgrows [maxBytes] the least recently used go first.
 * I/O errors are swallowed; a cache failure only ever means a miss.
 */
internal class OsmTileDiskStore(
    private val dir: File,
    private val maxBytes: Long,
    private val maxAgeMillis: Long,
) {
    private val evictionLock = Any()

    fun get(key: String): ByteArray? = runCatching {
        val file = fileFor(key) ?: return@runCatching null
        if (!file.isFile) return@runCatching null
        val now = System.currentTimeMillis()
        if (now - file.lastModified() > maxAgeMillis) {
            file.delete()
            return@runCatching null
        }
        val bytes = file.readBytes()
        file.setLastModified(now)
        bytes
    }.getOrNull()

    fun put(key: String, bytes: ByteArray) {
        runCatching {
            val target = fileFor(key) ?: return
            dir.mkdirs()
            // Write beside the target then rename over it, so a reader never sees a half-written
            // tile. renameTo is an atomic replace on the Android/POSIX target; the direct-write
            // fallback only runs where it isn't (e.g. a Windows dev JVM, which won't rename over an
            // existing file) and is safe because the caller's per-key in-flight guard means a tile is
            // never read while its own fetch is writing it.
            val temp = File.createTempFile("tile", TEMP_SUFFIX, dir)
            try {
                temp.writeBytes(bytes)
                if (!temp.renameTo(target)) target.writeBytes(bytes)
            } finally {
                temp.delete()
            }
            evict()
        }
    }

    // Runs on every put (i.e. once per network miss): an O(files) stat-scan + sort under the lock.
    // Fine at the current 64 MiB cap and fetch rate; revisit (size counter / high-water mark) if the
    // cap grows a lot.
    private fun evict() {
        synchronized(evictionLock) {
            val now = System.currentTimeMillis()
            val (expired, live) = dir.listFiles().orEmpty()
                .map { it to it.lastModified() }
                .partition { (_, modified) -> now - modified > maxAgeMillis }
            expired.forEach { (file, _) -> file.delete() }

            // Another thread's in-progress temp file is not ours to reclaim for space.
            val entries = live.filterNot { (file, _) -> file.name.endsWith(TEMP_SUFFIX) }
            var total = entries.sumOf { (file, _) -> file.length() }
            for ((file, _) in entries.sortedBy { (_, modified) -> modified }) {
                if (total <= maxBytes) break
                val length = file.length()
                if (file.delete()) total -= length
            }
        }
    }

    private fun fileFor(key: String): File? =
        if (key.isBlank()) null else File(dir, key.replace(UNSAFE_CHARS, "_") + ".png")

    private companion object {
        const val TEMP_SUFFIX = ".tmp"
        val UNSAFE_CHARS = Regex("[^0-9A-Za-z]")
    }
}
