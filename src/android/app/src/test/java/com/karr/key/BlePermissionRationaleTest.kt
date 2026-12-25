package com.karr.key

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlePermissionRationaleTest {
    @Test
    fun showsOnlyWhenNotGrantedAndNotYetSeen() {
        assertTrue(shouldShowBlePermissionRationale(permissionsGranted = false, hasSeenRationale = false))
    }

    @Test
    fun hiddenWhenAlreadyGrantedOrAlreadySeen() {
        assertFalse(shouldShowBlePermissionRationale(permissionsGranted = true, hasSeenRationale = false))
        assertFalse(shouldShowBlePermissionRationale(permissionsGranted = false, hasSeenRationale = true))
        assertFalse(shouldShowBlePermissionRationale(permissionsGranted = true, hasSeenRationale = true))
    }
}
