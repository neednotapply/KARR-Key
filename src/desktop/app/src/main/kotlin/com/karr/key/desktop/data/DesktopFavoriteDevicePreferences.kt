package com.karr.key.desktop.data

import java.nio.file.Files
import java.nio.file.Path
import org.json.JSONObject

/**
 * Desktop equivalent of the Android FavoriteDevicePreferences: the single favorite
 * unit, identified by its uppercased BLE address. Plaintext JSON.
 */
class DesktopFavoriteDevicePreferences(
    private val file: Path = AppPaths.file("favorite-device.json"),
) {
    private val lock = Any()

    var favoriteAddress: String?
        get() = read().optString(KEY_ADDRESS).ifBlank { null }
        set(value) = write {
            if (value == null) it.remove(KEY_ADDRESS) else it.put(KEY_ADDRESS, value.uppercase())
        }

    var favoriteName: String?
        get() = read().optString(KEY_NAME).ifBlank { null }
        set(value) = write { if (value == null) it.remove(KEY_NAME) else it.put(KEY_NAME, value) }

    /** Opt-in: auto-connect to the favorite the moment it appears in a scan, then stay connected.
     * Defaults off; mutually exclusive with the research auto-connect sweep (enforced by callers). */
    var favoriteAutoConnectEnabled: Boolean
        get() = read().optBoolean(KEY_AUTO_CONNECT_ENABLED, false)
        set(value) = write { it.put(KEY_AUTO_CONNECT_ENABLED, value) }

    private fun read(): JSONObject = synchronized(lock) {
        if (!Files.exists(file)) return JSONObject()
        runCatching { JSONObject(Files.readString(file)) }.getOrDefault(JSONObject())
    }

    private fun write(mutate: (JSONObject) -> Unit) {
        synchronized(lock) {
            val json = if (Files.exists(file)) {
                runCatching { JSONObject(Files.readString(file)) }.getOrDefault(JSONObject())
            } else {
                JSONObject()
            }
            mutate(json)
            Files.createDirectories(file.parent)
            Files.writeString(file, json.toString())
        }
    }

    private companion object {
        const val KEY_ADDRESS = "favorite_address"
        const val KEY_NAME = "favorite_name"
        const val KEY_AUTO_CONNECT_ENABLED = "favorite_auto_connect_enabled"
    }
}
