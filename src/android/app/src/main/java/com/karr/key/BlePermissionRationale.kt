package com.karr.key

/** Whether to explain the Bluetooth request before Android's own permission dialog appears. */
fun shouldShowBlePermissionRationale(permissionsGranted: Boolean, hasSeenRationale: Boolean): Boolean =
    !permissionsGranted && !hasSeenRationale
