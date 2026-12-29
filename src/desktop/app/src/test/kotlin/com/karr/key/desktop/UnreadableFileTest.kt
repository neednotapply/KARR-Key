package com.karr.key.desktop

import com.karr.key.core.UserRole
import com.karr.key.data.DeviceProfile
import com.karr.key.data.LocalMapObservation
import com.karr.key.data.MapCandidateTier
import com.karr.key.data.StringCipher
import com.karr.key.data.VehicleIdentity
import com.karr.key.desktop.data.DesktopDeviceProfileStore
import com.karr.key.desktop.data.DesktopDeviceReadStore
import com.karr.key.desktop.data.DesktopMapHistoryStore
import com.karr.key.desktop.data.DesktopOperationStore
import com.karr.key.desktop.data.DesktopVehicleIdentityStore
import com.karr.key.desktop.data.FileSecureValueStore
import com.karr.key.desktop.data.FileStringCipher
import com.karr.key.desktop.data.StorageProblems
import com.karr.key.desktop.data.saveInBackground
import com.karr.key.protocol.KarrVulnerabilityStatus
import com.sun.nio.file.ExtendedOpenOption
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.security.InvalidKeyException
import java.time.Instant
import org.json.JSONArray
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Saved data the app can't read must survive its next write. All data is made up. */
class UnreadableFileTest {
    private val tmp = Files.createTempDirectory("karr-unreadable-test")
    private val cipher = FileStringCipher(tmp.resolve("secret.key"))

    @Before
    fun forgetEarlierProblems() = StorageProblems.dismiss { true }

    @Test
    fun damagedHistoryIsKeptAndANewOneStarted() {
        val file = tmp.resolve("map_history.json")
        DesktopMapHistoryStore(cipher, file).add(sighting(1))
        // As an interrupted write used to leave it: cut short.
        val damaged = Files.readAllBytes(file).let { it.copyOf(it.size / 2) }
        Files.write(file, damaged)

        val store = DesktopMapHistoryStore(cipher, file)
        store.add(sighting(2))

        assertEquals(listOf(address(2)), store.all().map { it.deviceAddress })
        assertArrayEquals(damaged, Files.readAllBytes(aside(file).single()))
        assertTrue(problems().any { aside(file).single().fileName.toString() in it })
    }

    @Test
    fun historySavedUnderAnotherKeyCanBeRecoveredWithThatKey() {
        val file = tmp.resolve("map_history.json")
        DesktopMapHistoryStore(cipher, file).add(sighting(1))

        // As when the key file has gone missing and a new one was made.
        DesktopMapHistoryStore(FileStringCipher(tmp.resolve("new.key")), file).add(sighting(2))

        val kept = DesktopMapHistoryStore(cipher, aside(file).single())
        assertEquals(listOf(address(1)), kept.all().map { it.deviceAddress })
    }

    @Test
    fun everyStoreKeepsWhatItCannotRead() {
        val writes = mapOf<String, (Path) -> Unit>(
            "map.json" to { DesktopMapHistoryStore(cipher, it).add(sighting(1)) },
            "operations.json" to {
                DesktopOperationStore(cipher, it).enqueue(UserRole.CUSTOMER, "READ_STATE", "unit", "AA 00")
            },
            "profiles.json" to {
                DesktopDeviceProfileStore(cipher, it)
                    .record(address(1), unitModelCode = 4, KarrVulnerabilityStatus.UNKNOWN)
            },
            "reads.json" to {
                DesktopDeviceReadStore(cipher, it, DesktopVehicleIdentityStore(cipher, tmp.resolve("unused.json")))
                    .record(address(1), "READ_STATE", "State", listOf("line"), unitModel = null)
            },
            "identities.json" to {
                DesktopVehicleIdentityStore(cipher, it)
                    .put(VehicleIdentity("TESTVIN0000000001", null, null, null, null, null, Instant.EPOCH))
            },
            "secure.json" to { FileSecureValueStore(cipher, it).put("name", "value") },
        )

        writes.forEach { (name, write) ->
            val file = tmp.resolve(name)
            Files.writeString(file, "not what was saved")
            write(file)
            assertEquals(name, "not what was saved", Files.readString(aside(file).single()))
        }
    }

    @Test
    fun aHistoryWithOneUnreadableEntryIsCopiedBeforeThatEntryIsLeftOut() {
        val file = tmp.resolve("map_history.json")
        val store = DesktopMapHistoryStore(cipher, file)
        store.add(sighting(1))
        store.add(sighting(2))
        // Such as a value only a newer version of the app knows.
        val entries = JSONArray(cipher.decrypt(Files.readString(file)))
        entries.getJSONObject(0).put("classificationTier", "NOT_A_TIER")
        val stored = cipher.encrypt(entries.toString())
        Files.writeString(file, stored)

        repeat(3) { assertEquals(1, store.count()) }
        store.add(sighting(3))

        assertEquals(setOf(address(2), address(3)), store.all().map { it.deviceAddress }.toSet())
        assertEquals(stored, Files.readString(aside(file).single()))
    }

    @Test
    fun aFileThatCannotBeOpenedIsNotWrittenTo() {
        // A folder of that name: it is there, and it can't be opened as a file.
        val file = Files.createDirectory(tmp.resolve("map_history.json"))
        val store = DesktopMapHistoryStore(cipher, file)

        assertEquals(0, store.count())
        val failure = assertThrows(IOException::class.java) { store.add(sighting(1)) }

        // Refused, rather than tried and failed.
        assertEquals("map_history.json could not be opened", failure.cause?.message)
        assertTrue(Files.isDirectory(file))
        assertTrue(aside(file).isEmpty())
        assertThrows(IOException::class.java) { FileStringCipher(file) }
    }

    @Test
    fun aFileThatCannotBeDecryptedForNowIsLeftAsItIs() {
        val file = tmp.resolve("map_history.json")
        DesktopMapHistoryStore(cipher, file).add(sighting(1))
        val before = Files.readAllBytes(file)
        val unusableKey = object : StringCipher by cipher {
            override fun decrypt(cipherText: String): String = throw InvalidKeyException()
        }
        val store = DesktopMapHistoryStore(unusableKey, file)

        assertEquals(0, store.count())
        assertThrows(IOException::class.java) { store.add(sighting(2)) }

        assertArrayEquals(before, Files.readAllBytes(file))
        assertEquals(1, DesktopMapHistoryStore(cipher, file).count())
    }

    @Test
    fun aSaveThatFailsLeavesTheOldContentsAndIsReported() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val file = tmp.resolve("map_history.json")
        val store = DesktopMapHistoryStore(cipher, file)
        store.add(sighting(1))

        // Held open the way some backup tools do, so that it can be read but not replaced.
        FileChannel.open(file, READ, ExtendedOpenOption.NOSHARE_DELETE).use {
            assertThrows(IOException::class.java) { store.add(sighting(2)) }
            saveInBackground { store.add(sighting(3)) }
        }

        assertEquals(listOf(address(1)), store.all().map { it.deviceAddress })
        assertEquals(1, problems().count { "latest change to map_history.json could not be saved" in it })
        assertEquals(listOf("map_history.json", "secret.key"), names())
        store.add(sighting(4))
        assertEquals(2, store.count())
    }

    @Test
    fun aKeySavedUnderAnotherKeyFileIsKeptWhenItIsReplaced() {
        val file = tmp.resolve("secure_values.json")
        FileSecureValueStore(cipher, file).put("name", "old")

        val store = FileSecureValueStore(FileStringCipher(tmp.resolve("new.key")), file)
        store.put("name", "new")
        store.put("name", "newer")

        assertEquals("newer", store.get("name"))
        assertEquals("old", FileSecureValueStore(cipher, aside(file).single()).get("name"))
    }

    @Test
    fun removingAKeyAlsoRemovesItsCopies() {
        val file = tmp.resolve("secure_values.json")
        val store = FileSecureValueStore(cipher, file)
        store.put("name", "value")
        Files.writeString(file, Files.readString(file).dropLast(1))
        store.put("name", "value")
        store.put("other", "stays")
        assertEquals(1, aside(file).size)

        store.remove("name")

        assertTrue(aside(file).isEmpty())
        assertTrue(problems().isEmpty())
        assertNull(store.get("name"))
        assertEquals("stays", store.get("other"))
    }

    @Test
    fun clearingRemovesEverythingItCanEvenIfOneFileFails() {
        val file = tmp.resolve("map_history.json")
        val store = DesktopMapHistoryStore(cipher, file)
        store.add(sighting(1))
        // A folder with something in it can't be deleted as a file.
        val stuck = Files.createDirectory(tmp.resolve("map_history.json.unreadable-0"))
        Files.writeString(stuck.resolve("inside"), "")
        Files.writeString(tmp.resolve("map_history.json.unreadable-1"), "")

        assertThrows(IOException::class.java) { store.clear() }

        assertEquals(listOf(stuck), aside(file))
        assertEquals(0, store.count())
        assertTrue(problems().single().startsWith("Not all of map_history.json could be removed"))

        // Once it is no longer in the way, clearing again finishes the job and the message goes.
        Files.delete(stuck.resolve("inside"))
        store.clear()
        assertEquals(listOf("secret.key"), names())
        assertTrue(problems().isEmpty())
    }

    @Test
    fun aDismissedProblemStaysDismissedUntilTheFileHasBeenReadAgain() {
        val file = Files.createDirectory(tmp.resolve("map_history.json"))
        val store = DesktopMapHistoryStore(cipher, file)
        store.count()
        assertEquals(1, problems().size)
        StorageProblems.dismiss { true }

        repeat(3) { store.count() }
        assertTrue(problems().isEmpty())

        Files.delete(file)
        store.add(sighting(1))
        assertEquals(1, store.count())
        Files.delete(file)
        Files.createDirectory(file)
        store.count()
        assertEquals(1, problems().size)
    }

    @Test
    fun severalProfilesAreMergedInOneSave() {
        var saves = 0
        val counting = object : StringCipher by cipher {
            override fun encrypt(plainText: String) = cipher.encrypt(plainText).also { saves++ }
        }
        val store = DesktopDeviceProfileStore(counting, tmp.resolve("device_profiles.json"))
        store.record(address(10), unitModelCode = 4, KarrVulnerabilityStatus.UNKNOWN)
        saves = 0

        store.recordAll(
            listOf(
                DeviceProfile(address(10).lowercase(), null, KarrVulnerabilityStatus.PATCHED, Instant.EPOCH),
                DeviceProfile(address(2), 5, KarrVulnerabilityStatus.VULNERABLE, Instant.EPOCH),
            ),
        )

        assertEquals(
            mapOf(
                address(10) to DeviceProfile(address(10), 4, KarrVulnerabilityStatus.PATCHED, Instant.EPOCH),
                address(2) to DeviceProfile(address(2), 5, KarrVulnerabilityStatus.VULNERABLE, Instant.EPOCH),
            ),
            store.all(),
        )
        assertEquals(1, saves)
    }

    @Test
    fun clearingHistoryAlsoRemovesWhatWasKept() {
        val file = tmp.resolve("map_history.json")
        Files.writeString(file, "not what was saved")
        val store = DesktopMapHistoryStore(cipher, file)
        store.add(sighting(1))
        assertEquals(1, aside(file).size)

        store.clear()

        assertEquals(0, store.count())
        assertEquals(listOf("secret.key"), names())
    }

    @Test
    fun savingLeavesNoTemporaryFiles() {
        val store = DesktopMapHistoryStore(cipher, tmp.resolve("map_history.json"))

        repeat(5) { store.add(sighting(it)) }

        assertEquals(listOf("map_history.json", "secret.key"), names())
    }

    private fun problems() = StorageProblems.current.value.map { it.message }

    private fun names() = Files.list(tmp).use { files -> files.map { it.fileName.toString() }.sorted().toList() }

    private fun aside(file: Path): List<Path> = Files.list(tmp).use { files ->
        files.filter { it.fileName.toString().startsWith("${file.fileName}.unreadable-") }.toList()
    }

    private fun address(i: Int) = "02:00:00:00:00:%02X".format(i)

    private fun sighting(i: Int) = LocalMapObservation(
        id = "id-$i",
        observedUtc = Instant.parse("2001-01-01T00:00:00Z").plusSeconds(i.toLong()),
        deviceAddress = address(i),
        deviceName = null,
        classificationTier = MapCandidateTier.CONFIRMED_FORMAT,
        classificationEvidence = "test",
        rssi = -60,
        phoneLatitude = 1.0 + i,
        phoneLongitude = -150.0,
        phoneAccuracyMeters = 5f,
        locationProvider = "gps",
        estimatedRangeMeters = 10.0,
        confidenceRadiusMeters = 15.0,
    )
}
