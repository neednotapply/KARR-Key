package com.karr.key.data

import android.content.Context

/** The single favorite unit, identified by its uppercased BLE address. */
class FavoriteDevicePreferences(context: Context) {
    private val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var favoriteAddress: String?
        get() = preferences.getString(KEY_ADDRESS, null)
        set(value) = put(KEY_ADDRESS, value?.uppercase())

    var favoriteName: String?
        get() = preferences.getString(KEY_NAME, null)
        set(value) = put(KEY_NAME, value)

    private fun put(key: String, value: String?) {
        val editor = preferences.edit()
        if (value == null) editor.remove(key) else editor.putString(key, value)
        editor.apply()
    }

    private companion object {
        const val PREFS_NAME = "karr_key_favorite_device"
        const val KEY_ADDRESS = "favorite_address"
        const val KEY_NAME = "favorite_name"
    }
}
