package com.karr.key.desktop.data

import com.karr.key.data.SecureValueStore
import com.karr.key.data.StringCipher
import java.nio.file.Path
import org.json.JSONObject

/**
 * Desktop [SecureValueStore]: a JSON map persisted to the per-user profile, with
 * each value encrypted by [cipher]. Mirrors the Android EncryptedLocalValueStore
 * (plaintext names, encrypted values), so [com.karr.key.data.EncryptedDeviceKeyStore]
 * layers on top of it unchanged. A file it can't read is not overwritten: see
 * [GuardedTextFile].
 */
class FileSecureValueStore(
    private val cipher: StringCipher = FileStringCipher(),
    private val file: Path = AppPaths.file("secure_values.json"),
) : SecureValueStore {
    private val lock = Any()
    private val guarded = GuardedTextFile(file)

    override fun put(name: String, value: String) = synchronized(lock) {
        val json = load()
        // Saved under another key file: keep it before it is replaced.
        if (json.has(name) && runCatching { cipher.decrypt(json.getString(name)) }.isFailure) {
            guarded.keepCopy()
        }
        json.put(name, cipher.encrypt(value))
        save(json)
    }

    override fun get(name: String): String? = synchronized(lock) {
        val json = load()
        if (!json.has(name)) return null
        runCatching { cipher.decrypt(json.getString(name)) }.getOrNull()
    }

    override fun remove(name: String) = synchronized(lock) {
        val json = load()
        // A copy may still hold the value.
        guarded.eraseCopies()
        json.remove(name)
        save(json)
    }

    override fun clear() = synchronized(lock) {
        guarded.erase()
    }

    private fun load(): JSONObject = guarded.load { JSONObject(it) } ?: JSONObject()

    private fun save(json: JSONObject) = guarded.save(json.toString())
}
