package com.karr.key.desktop.data

import com.karr.key.data.StringCipher
import java.io.IOException
import java.nio.file.Path
import java.security.GeneralSecurityException
import org.json.JSONArray
import org.json.JSONObject

/**
 * A single file whose entire contents are encrypted with [cipher]. The desktop
 * record stores serialize their state to JSON text and persist it through this,
 * so device addresses, payloads, coordinates, and decoded reads are encrypted at
 * rest — the desktop equivalent of the Android stores' per-column encryption.
 *
 * What it can't read it doesn't overwrite: see [GuardedTextFile].
 */
class EncryptedTextFile(
    file: Path,
    private val cipher: StringCipher,
) {
    private val guarded = GuardedTextFile(file)

    fun <T : Any> load(parse: (String) -> T): T? = guarded.load { parse(cipher.decrypt(it)) }

    fun save(text: String) = guarded.save(
        try {
            cipher.encrypt(text)
        } catch (cause: GeneralSecurityException) {
            throw IOException("This data could not be encrypted, so it was not saved.", cause)
        },
    )

    fun keepCopy() = guarded.keepCopy()

    fun erase() = guarded.erase()
}

/** The entries of a stored JSON array that [convert] accepts. A copy of the file is kept if any
 * are not accepted, since the next save leaves them out. */
internal fun <T> EncryptedTextFile.loadEntries(convert: (JSONObject) -> T): List<T> =
    load { text ->
        val array = JSONArray(text)
        val entries = (0 until array.length()).mapNotNull { index ->
            runCatching { convert(array.getJSONObject(index)) }.getOrNull()
        }
        if (entries.size < array.length()) keepCopy()
        entries
    }.orEmpty()
