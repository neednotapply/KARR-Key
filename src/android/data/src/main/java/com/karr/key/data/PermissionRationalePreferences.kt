package com.karr.key.data

import android.content.Context

class PermissionRationalePreferences(context: Context) {
    private val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var hasSeenBleRationale: Boolean
        get() = preferences.getBoolean(KEY_BLE_RATIONALE_SEEN, false)
        set(value) = preferences.edit().putBoolean(KEY_BLE_RATIONALE_SEEN, value).apply()

    private companion object {
        const val PREFS_NAME = "karr_key_app_preferences"
        const val KEY_BLE_RATIONALE_SEEN = "ble_permission_rationale_seen"
    }
}
