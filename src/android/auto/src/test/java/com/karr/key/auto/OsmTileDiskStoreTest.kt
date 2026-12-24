package com.karr.key.auto

import com.karr.key.auto.map.OsmTileDiskStore
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OsmTileDiskStoreTest {

    private val dir: File = Files.createTempDirectory("osm-tiles").toFile()

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun putThenGetRoundTripsAndAbsentKeyIsNull() {
        val store = OsmTileDiskStore(dir, maxBytes = 1_000, maxAgeMillis = MAX_AGE)
        val bytes = byteArrayOf(1, 2, 3, 4)

        store.put("1/2/3", bytes)

        assertArrayEquals(bytes, store.get("1/2/3"))
        assertNull(store.get("9/9/9"))
    }

    @Test
    fun evictsOldestFirstToStayWithinMaxBytes() {
        val store = OsmTileDiskStore(dir, maxBytes = 250, maxAgeMillis = MAX_AGE)
        val now = System.currentTimeMillis()

        store.put("a", ByteArray(100))
        assertTrue(File(dir, "a.png").setLastModified(now - 20_000))
        store.put("b", ByteArray(100))
        assertTrue(File(dir, "b.png").setLastModified(now - 30_000)) // older than a
        store.put("c", ByteArray(100))

        assertFalse(File(dir, "b.png").exists())
        assertTrue(File(dir, "a.png").exists())
        assertTrue(File(dir, "c.png").exists())

        assertTrue(File(dir, "c.png").setLastModified(now - 10_000))
        store.put("d", ByteArray(100))

        assertFalse(File(dir, "a.png").exists())
        assertTrue(File(dir, "c.png").exists())
        assertTrue(File(dir, "d.png").exists())
        assertTrue(dir.listFiles()!!.sumOf { it.length() } <= 250)
    }

    @Test
    fun expiredEntryReadsAsNullAndIsDeleted() {
        val store = OsmTileDiskStore(dir, maxBytes = 1_000, maxAgeMillis = MAX_AGE)
        store.put("old", byteArrayOf(7))
        val file = File(dir, "old.png")
        assertTrue(file.setLastModified(System.currentTimeMillis() - MAX_AGE - 60_000))

        assertNull(store.get("old"))
        assertFalse(file.exists())
    }

    @Test
    fun slashedKeyBecomesOneFlatFile() {
        val store = OsmTileDiskStore(dir, maxBytes = 1_000, maxAgeMillis = MAX_AGE)
        val bytes = byteArrayOf(5, 6)

        store.put("3/4/5", bytes)

        val files = dir.listFiles()!!
        assertEquals(listOf("3_4_5.png"), files.map { it.name })
        assertTrue(files.single().isFile)
        assertArrayEquals(bytes, store.get("3/4/5"))
    }

    @Test
    fun overwriteReplacesBytesAndKeepsOneFile() {
        val store = OsmTileDiskStore(dir, maxBytes = 1_000, maxAgeMillis = MAX_AGE)

        store.put("2/2/2", byteArrayOf(1, 1))
        store.put("2/2/2", byteArrayOf(2, 2, 2)) // re-put takes put()'s rename-or-fallback overwrite path

        assertArrayEquals(byteArrayOf(2, 2, 2), store.get("2/2/2"))
        assertEquals(listOf("2_2_2.png"), dir.listFiles()!!.map { it.name })
    }

    @Test
    fun evictReclaimsExpiredFilesButLeavesAFreshInProgressTemp() {
        val store = OsmTileDiskStore(dir, maxBytes = 1_000, maxAgeMillis = MAX_AGE)
        val stale = File(dir, "stale.png").apply { writeBytes(ByteArray(10)) }
        assertTrue(stale.setLastModified(System.currentTimeMillis() - MAX_AGE - 60_000))
        val freshTemp = File(dir, "tile_inflight.tmp").apply { writeBytes(ByteArray(10)) }

        store.put("1/1/1", byteArrayOf(9)) // triggers evict()

        assertFalse(stale.exists())    // expired: reclaimed by the age sweep
        assertTrue(freshTemp.exists()) // another thread's in-progress write: left alone
    }

    @Test
    fun doesNotEvictWhenTotalExactlyEqualsMaxBytes() {
        val store = OsmTileDiskStore(dir, maxBytes = 200, maxAgeMillis = MAX_AGE)

        store.put("x", ByteArray(100))
        store.put("y", ByteArray(100)) // total == 200 == maxBytes: the inclusive bound must not evict

        assertTrue(File(dir, "x.png").exists())
        assertTrue(File(dir, "y.png").exists())
    }

    private companion object {
        const val MAX_AGE = 60L * 60 * 1000
    }
}
