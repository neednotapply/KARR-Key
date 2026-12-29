package com.karr.key.desktop.data

import com.karr.key.core.KarrTrace
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption
import java.security.InvalidKeyException
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Something that went wrong with [file], as [message] tells it. */
data class StorageProblem(val file: Path, val message: String)

/** Saved data that could not be read or saved, for the app to tell the user about. */
object StorageProblems {
    private val mutable = MutableStateFlow<List<StorageProblem>>(emptyList())
    val current: StateFlow<List<StorageProblem>> = mutable.asStateFlow()

    internal fun report(problem: StorageProblem) {
        KarrTrace.warn("KARR/Storage", problem.message)
        mutable.update { if (problem in it) it else it + problem }
    }

    fun dismiss(which: (StorageProblem) -> Boolean) = mutable.update { it.filterNot(which) }
}

/**
 * For a save that the app makes on its own, such as recording a unit it has just connected to: if
 * it fails, which [GuardedTextFile.save] reports, the app carries on.
 */
internal inline fun saveInBackground(save: () -> Unit) {
    try {
        save()
    } catch (_: IOException) {
        // Reported.
    }
}

/**
 * A text file whose contents are never replaced unless they have been read.
 *
 * A write goes to a temporary file that then takes this one's place, so an interrupted write leaves
 * the old contents. Contents that can't be understood are renamed aside before anything is written
 * in their place. A file that can't be opened, or decrypted for want of a usable key, is left where
 * it is and writing to it fails.
 */
class GuardedTextFile(private val file: Path) {
    private val lock = Any()
    private val name = file.fileName.toString()

    // Why the last load must not be followed by a write, if it mustn't.
    private var blocked: String? = null

    // What has been reported since the file was last read without trouble. Some screens read a file
    // again and again; once its problem is dismissed, those reads must not bring it back.
    private val reported = HashSet<String>()

    /**
     * The contents as [parse] understands them, or null if there is nothing to use. [parse] throws
     * if it can't understand them, and calls [keepCopy] if it can only understand some of them.
     */
    fun <T : Any> load(parse: (String) -> T): T? = synchronized(lock) {
        blocked = null
        // Not !exists(): a file whose presence can't be determined must not pass for no file.
        if (Files.notExists(file)) return null
        val text = try {
            // Decoded leniently, so that damaged bytes count as contents that can't be understood
            // rather than as a file that can't be opened.
            String(retrying { Files.readAllBytes(file) }, Charsets.UTF_8)
        } catch (_: IOException) {
            block("$name could not be opened")
            return null
        }
        try {
            parse(text).also { if (blocked == null) reported.clear() }
        } catch (_: InvalidKeyException) {
            block("$name could not be decrypted with this key file")
            null
        } catch (_: Exception) {
            setAside()
            null
        }
    }

    /**
     * Replaces the contents. If that isn't safe or doesn't work, reports it and throws
     * [IOException], and the file still holds what it did.
     */
    fun save(text: String) = synchronized(lock) {
        try {
            blocked?.let { throw IOException(it) }
            replaceAtomically(file, text.toByteArray(Charsets.UTF_8))
        } catch (cause: IOException) {
            val message = "The latest change to $name could not be saved. What it already held is " +
                "unchanged."
            report(message)
            throw IOException(message, cause)
        }
    }

    /** Keeps the file as it is now under another name, for when only part of it can be read. */
    fun keepCopy() = synchronized(lock) {
        try {
            val bytes = retrying { Files.readAllBytes(file) }
            val copy = asidePath(bytes)
            if (Files.notExists(copy)) {
                replaceAtomically(copy, bytes)
                report(
                    "Some entries in $name could not be read. The whole file was kept as " +
                        "${copy.fileName}.",
                )
            }
        } catch (_: IOException) {
            block("Some entries in $name could not be read, and it could not be copied")
        }
    }

    /**
     * Deletes the file and every copy of it: for when the user asks for the data to be gone. If any
     * of it can't be deleted, deletes the rest, reports it and throws [IOException].
     */
    fun erase() = synchronized(lock) {
        delete { it == name || isCopy(it) }
        blocked = null
    }

    /** Deletes the copies of the file, for when the user asks for something in it to be gone. */
    fun eraseCopies() = synchronized(lock) { delete(::isCopy) }

    private fun isCopy(other: String) = other.startsWith("$name$ASIDE") ||
        (other.startsWith("$name.") && other.endsWith(TEMPORARY))

    private fun delete(which: (String) -> Boolean) {
        val folder = file.toAbsolutePath().parent
        if (!Files.isDirectory(folder)) return
        val found = Files.newDirectoryStream(folder) { which(it.fileName.toString()) }.use { it.toList() }
        // One that is in use must not keep the others from being deleted.
        val failures = found.mapNotNull { path ->
            runCatching { retrying { Files.deleteIfExists(path) } }.exceptionOrNull()
        }
        if (failures.isNotEmpty()) {
            val message = "Not all of $name could be removed. Close any program that may be " +
                "using it, then try again."
            report(message)
            throw IOException(message, failures.first())
        }
        // What they say is no longer so.
        StorageProblems.dismiss { it.file == file }
        reported.clear()
    }

    private fun report(message: String) {
        if (reported.add(message)) StorageProblems.report(StorageProblem(file, message))
    }

    private fun setAside() {
        try {
            val kept = asidePath(retrying { Files.readAllBytes(file) })
            retrying { Files.move(file, kept, REPLACE_EXISTING) }
            report(
                "$name could not be read. It was kept as ${kept.fileName}, and a new one will " +
                    "be started.",
            )
        } catch (_: IOException) {
            block("$name could not be read or set aside")
        }
    }

    private fun block(reason: String) {
        blocked = reason
        report("$reason. Nothing will be saved to it until it can be.")
    }

    /** Named by content, so that the same contents are only ever kept once. */
    private fun asidePath(bytes: ByteArray): Path {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val hash = digest.take(HASH_BYTES).joinToString("") { "%02x".format(it) }
        return file.resolveSibling("$name$ASIDE$hash")
    }

    private companion object {
        const val ASIDE = ".unreadable-"
        const val HASH_BYTES = 6
    }
}

/** Replaces [file] with [bytes] in one step: a failure part way leaves what was there. */
internal fun replaceAtomically(file: Path, bytes: ByteArray) {
    val folder = file.toAbsolutePath().parent
    Files.createDirectories(folder)
    val temporary = Files.createTempFile(folder, "${file.fileName}.", TEMPORARY)
    try {
        FileChannel.open(temporary, StandardOpenOption.WRITE).use { channel ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) channel.write(buffer)
            // On disk before it takes the old file's place.
            channel.force(true)
        }
        retrying {
            try {
                Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, file, REPLACE_EXISTING)
            }
        }
    } finally {
        Files.deleteIfExists(temporary)
    }
}

private const val TEMPORARY = ".tmp"
private const val ATTEMPTS = 5
private const val RETRY_MILLIS = 40L

/** Virus scanners and backup tools hold files open for a moment, so try again before failing. */
private fun <T> retrying(action: () -> T): T {
    repeat(ATTEMPTS - 1) { attempt ->
        try {
            return action()
        } catch (_: IOException) {
            Thread.sleep(RETRY_MILLIS * (attempt + 1))
        }
    }
    return action()
}
