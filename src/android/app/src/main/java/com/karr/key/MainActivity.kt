package com.karr.key

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.karr.key.ble.BlePermissions
import com.karr.key.data.LocalDeviceProfileStore
import com.karr.key.data.LocalDeviceReadStore
import com.karr.key.data.LocalKeyRepository
import com.karr.key.data.LocalMapHistoryStore
import com.karr.key.data.LocalOperationStore
import com.karr.key.data.MapHistoryCsv
import com.karr.key.data.MapHistoryImportSummary
import com.karr.key.data.PermissionRationalePreferences
import com.karr.key.ui.KarrKeyApp
import com.karr.key.ui.KarrKeyTheme
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private lateinit var operationStore: LocalOperationStore
    private lateinit var mapHistoryStore: LocalMapHistoryStore
    private lateinit var deviceReadStore: LocalDeviceReadStore
    private lateinit var deviceProfileStore: LocalDeviceProfileStore
    private val activityScope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var permissionResult: ((Boolean) -> Unit)? = null
    private var locationPermissionResult: ((Boolean) -> Unit)? = null
    private var mapExportResult: ((Result<Int>) -> Unit)? = null
    private var mapImportResult: ((Result<MapHistoryImportSummary>) -> Unit)? = null
    private var keyFileResult: ((Result<String>) -> Unit)? = null
    private val permissionRationalePreferences by lazy { PermissionRationalePreferences(this) }
    // Non-null while the Bluetooth rationale is on screen; holds the scan request waiting on it.
    private var rationalePendingResult by mutableStateOf<((Boolean) -> Unit)?>(null)

    private val mapExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        val callback = mapExportResult
        mapExportResult = null
        if (uri == null) return@registerForActivityResult
        activityScope.launch {
            callback?.invoke(
                runCatching {
                    withContext(Dispatchers.IO) {
                        val observations = mapHistoryStore.recent(limit = MAP_EXPORT_LIMIT)
                        val reads = deviceReadStore.allGroupedByAddress()
                        val profiles = deviceProfileStore.all()
                        val csv = MapHistoryCsv.encode(observations, reads, profiles)
                        contentResolver.openOutputStream(uri)?.use { stream ->
                            stream.write(csv.toByteArray(Charsets.UTF_8))
                        } ?: error("Unable to open the destination file.")
                        observations.size
                    }
                },
            )
        }
    }

    private val mapImportLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val callback = mapImportResult
        mapImportResult = null
        if (uri == null) return@registerForActivityResult
        activityScope.launch {
            callback?.invoke(
                runCatching {
                    withContext(Dispatchers.IO) {
                        // A real WiGLE export of a well-scanned area can be hundreds of
                        // thousands of lines; stream it instead of reading the whole file
                        // into one String, or large imports run the process out of heap.
                        val content = openCsvReader(uri).use { reader ->
                            MapHistoryCsv.decodeContent(reader.lineSequence())
                        }
                        deviceReadStore.upsertAll(content.readsByAddress)
                        content.profilesByAddress.forEach { (address, profile) ->
                            deviceProfileStore.record(address, profile.unitModelCode, profile.vulnerability)
                        }
                        mapHistoryStore.upsertAll(content.observations)
                    }
                },
            )
        }
    }

    private val keyFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val callback = keyFileResult
        keyFileResult = null
        if (uri == null) return@registerForActivityResult
        activityScope.launch {
            callback?.invoke(
                runCatching {
                    withContext(Dispatchers.IO) {
                        val bytes = contentResolver.openInputStream(uri)?.use { stream ->
                            // Bounded read (InputStream.readNBytes needs API 33; minSdk is 23).
                            val out = java.io.ByteArrayOutputStream()
                            val chunk = ByteArray(1024)
                            while (out.size() <= KEY_FILE_MAX_BYTES) {
                                val want = minOf(chunk.size, KEY_FILE_MAX_BYTES + 1 - out.size())
                                val read = stream.read(chunk, 0, want)
                                if (read < 0) break
                                out.write(chunk, 0, read)
                            }
                            out.toByteArray()
                        } ?: error("Unable to open the selected file.")
                        require(bytes.size <= KEY_FILE_MAX_BYTES) {
                            "That file is too large to be a key file."
                        }
                        String(bytes, Charsets.UTF_8)
                    }
                },
            )
        }
    }

    private val blePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val granted = results.isNotEmpty() && results.values.all { it }
        if (granted) {
            requestNotificationPermissionIfNeeded()
        } else {
            completePermissionRequest(false)
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        // Notification denial does not remove Bluetooth functionality. Android
        // still surfaces an active foreground service in the system task UI.
        completePermissionRequest(true)
    }

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        locationPermissionResult?.invoke(
            results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                results[Manifest.permission.ACCESS_COARSE_LOCATION] == true,
        )
        locationPermissionResult = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as KarrApplication
        val repository = LocalKeyRepository()
        operationStore = app.operationStore
        mapHistoryStore = LocalMapHistoryStore(this)
        deviceReadStore = LocalDeviceReadStore(this)
        deviceProfileStore = LocalDeviceProfileStore(this)

        // One-time, idempotent: moves pre-existing map rows to the fast data-key format so the
        // Map loads quickly. Best-effort; an interrupted run simply resumes on the next launch.
        activityScope.launch(Dispatchers.IO) {
            runCatching { mapHistoryStore.upgradeLegacyEncryption() }
        }

        setContent {
            KarrKeyTheme {
                KarrKeyApp(
                    repository = repository,
                    bleController = app.bleController,
                    deviceKeys = app.deviceKeys,
                    operationStore = operationStore,
                    mapHistoryStore = mapHistoryStore,
                    deviceReadStore = deviceReadStore,
                    deviceProfileStore = deviceProfileStore,
                    autoConnectReadPreferences = app.autoConnectReadPreferences,
                    favoriteDevicePreferences = app.favoriteDevicePreferences,
                    requestBlePermissions = ::requestBlePermissions,
                    requestMapLocationPermissions = ::requestMapLocationPermissions,
                    requestMapHistoryExport = ::requestMapHistoryExport,
                    requestMapHistoryImport = ::requestMapHistoryImport,
                    requestKeyFileImport = ::requestKeyFileImport,
                )
                rationalePendingResult?.let { pendingResult ->
                    BlePermissionRationaleDialog(
                        requiresLocation = Manifest.permission.ACCESS_FINE_LOCATION in
                            BlePermissions.scanAndConnect(),
                        onContinue = {
                            rationalePendingResult = null
                            permissionRationalePreferences.hasSeenBleRationale = true
                            launchBlePermissionRequest(pendingResult)
                        },
                        onDismiss = {
                            rationalePendingResult = null
                            // Shown once: a decline still counts as seen, so the next scan goes
                            // straight to the system prompt instead of re-showing the rationale.
                            permissionRationalePreferences.hasSeenBleRationale = true
                        },
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        activityScope.cancel()
        mapHistoryStore.close()
        deviceReadStore.close()
        deviceProfileStore.close()
        super.onDestroy()
    }

    private fun requestMapHistoryExport(onResult: (Result<Int>) -> Unit) {
        mapExportResult = onResult
        mapExportLauncher.launch(defaultMapExportFileName())
    }

    private fun requestMapHistoryImport(onResult: (Result<MapHistoryImportSummary>) -> Unit) {
        mapImportResult = onResult
        mapImportLauncher.launch(MAP_IMPORT_MIME_TYPES)
    }

    private fun requestKeyFileImport(onResult: (Result<String>) -> Unit) {
        keyFileResult = onResult
        keyFileLauncher.launch(KEY_FILE_MIME_TYPES)
    }

    private fun defaultMapExportFileName(): String {
        val timestamp = EXPORT_FILE_TIMESTAMP.format(Instant.now())
        return "karr-key-map-history-$timestamp.csv"
    }

    /**
     * WiGLE's own export is gzip-compressed (`.csv.gz`); detect that from the file's magic
     * bytes rather than its name or MIME type, since content providers don't reliably report
     * either. [GZIPInputStream]'s constructor validates the gzip header immediately, so a
     * non-gzip file fails fast here and a fresh plain-text stream is opened instead.
     */
    private fun openCsvReader(uri: Uri): BufferedReader {
        val stream: InputStream = runCatching {
            val candidate = contentResolver.openInputStream(uri)
                ?: error("Unable to open the selected file.")
            GZIPInputStream(candidate)
        }.getOrElse {
            contentResolver.openInputStream(uri) ?: error("Unable to open the selected file.")
        }
        return BufferedReader(InputStreamReader(stream, Charsets.UTF_8))
    }

    private fun requestBlePermissions(onResult: (Boolean) -> Unit) {
        val permissions = BlePermissions.scanAndConnect()
        if (permissions.all {
                ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
            }
        ) {
            permissionResult = onResult
            requestNotificationPermissionIfNeeded()
            return
        }
        if (
            shouldShowBlePermissionRationale(
                permissionsGranted = false,
                hasSeenRationale = permissionRationalePreferences.hasSeenBleRationale,
            )
        ) {
            rationalePendingResult = onResult
            return
        }
        launchBlePermissionRequest(onResult)
    }

    private fun launchBlePermissionRequest(onResult: (Boolean) -> Unit) {
        permissionResult = onResult
        blePermissionLauncher.launch(BlePermissions.scanAndConnect())
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            completePermissionRequest(true)
        }
    }

    private fun completePermissionRequest(granted: Boolean) {
        permissionResult?.invoke(granted)
        permissionResult = null
    }

    private fun requestMapLocationPermissions(onResult: (Boolean) -> Unit) {
        val permissions = arrayOf(
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_FINE_LOCATION,
        )
        if (permissions.any {
                ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
            }
        ) {
            onResult(true)
            return
        }
        locationPermissionResult = onResult
        locationPermissionLauncher.launch(permissions)
    }

    private companion object {
        const val MAP_EXPORT_LIMIT = 5_000
        const val KEY_FILE_MAX_BYTES = 16 * 1024
        val KEY_FILE_MIME_TYPES = arrayOf("application/json", "text/plain", "*/*")
        val MAP_IMPORT_MIME_TYPES = arrayOf(
            "text/csv",
            "text/comma-separated-values",
            "text/plain",
            "application/gzip",
            "application/x-gzip",
            "application/octet-stream",
            "*/*",
        )
        val EXPORT_FILE_TIMESTAMP: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HHmmss").withZone(ZoneOffset.UTC)
    }
}

@Composable
private fun BlePermissionRationaleDialog(
    requiresLocation: Boolean,
    onContinue: () -> Unit,
    onDismiss: () -> Unit,
) {
    val reason = "KARR Key uses Bluetooth to find and connect to your KARR unit nearby."
    val locationRequirement =
        "On Android 11 and older, Android also requires location permission to scan for " +
            "nearby Bluetooth devices."
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Allow Bluetooth access") },
        text = { Text(if (requiresLocation) "$reason\n\n$locationRequirement" else reason) },
        confirmButton = { TextButton(onClick = onContinue) { Text("Continue") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } },
    )
}
