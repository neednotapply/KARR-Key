package com.karr.key.ui

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.core.content.ContextCompat

/** Snackbars for failures the user can fix outside the app, each with an action that gets them there. */

internal suspend fun SnackbarHostState.showPermissionDeniedSnackbar(
    context: Context,
    message: String,
) {
    showActionSnackbar(message, "Open settings") { context.openAppSettings() }
}

/**
 * Shows a BLE start/connect failure, offering to turn Bluetooth on when the adapter is off. The
 * trigger is the adapter's own state rather than the failure text.
 */
internal suspend fun SnackbarHostState.showBleFailureSnackbar(
    context: Context,
    message: String,
) {
    if (context.isBluetoothDisabled()) {
        showBluetoothOffSnackbar(context, message)
    } else {
        showSnackbar(message, duration = SnackbarDuration.Long)
    }
}

internal suspend fun SnackbarHostState.showBluetoothOffSnackbar(
    context: Context,
    message: String = "Bluetooth is turned off.",
) {
    showActionSnackbar(message, "Turn on") { context.requestBluetoothEnable() }
}

internal fun Context.isBluetoothDisabled(): Boolean = runCatching {
    getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == false
}.getOrDefault(false)

private suspend fun SnackbarHostState.showActionSnackbar(
    message: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    // Compose defaults actionable snackbars to Indefinite, which would hold up every later message.
    val result = showSnackbar(
        message = message,
        actionLabel = actionLabel,
        duration = SnackbarDuration.Long,
    )
    if (result == SnackbarResult.ActionPerformed) onAction()
}

private fun Context.openAppSettings() {
    runCatching {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            ),
        )
    }
}

private fun Context.requestBluetoothEnable() {
    // Android 12+ rejects the enable request without BLUETOOTH_CONNECT.
    if (
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) !=
        PackageManager.PERMISSION_GRANTED
    ) {
        openAppSettings()
        return
    }
    runCatching { startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
        .onFailure { openAppSettings() }
}
