package org.levarac.beid.sensing

import android.Manifest
import android.app.Application
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import org.levarac.barnard.BarnardPermissionError
import org.levarac.barnard.BarnardPermissionResult
import org.levarac.barnard.BarnardPermissionStatus
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

private fun permissionStatus(canScan: Boolean, canAdvertise: Boolean): BarnardPermissionStatus =
    BarnardPermissionStatus(
        platform = "android",
        permissions = emptyMap(),
        requiredPermissions = emptyList(),
        missingPermissions = emptyList(),
        requestablePermissions = emptyList(),
        blockedPermissions = emptyList(),
        canScan = canScan,
        canAdvertise = canAdvertise,
    )

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BluetoothPermissionStateTest {
    @Test
    fun restoringBeforeAndroid12RequiresScanLocationPermission() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sdk = Build.VERSION.SDK_INT
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 30)
        try {
            shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
            assertEquals(BluetoothPermissionState.Denied, currentBluetoothPermissionState(app))
            shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
            assertEquals(BluetoothPermissionState.Granted, currentBluetoothPermissionState(app))
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)
        }
    }

    @Test
    fun deniedPermissionMapsToDenied() {
        val result = BarnardPermissionResult.Granted(
            permissionStatus(canScan = false, canAdvertise = false),
        )

        assertEquals(BluetoothPermissionState.Denied, mapOnboardingPermissionResult(result))
    }

    @Test
    fun grantedPermissionMapsToGranted() {
        val result = BarnardPermissionResult.Granted(
            permissionStatus(canScan = true, canAdvertise = true),
        )

        assertEquals(BluetoothPermissionState.Granted, mapOnboardingPermissionResult(result))
    }

    @Test
    fun permissionRequestFailureDoesNotAdvanceFromUndetermined() {
        val result = BarnardPermissionResult.Failed(
            BarnardPermissionError(
                code = "E_PERMISSION_REQUEST_IN_PROGRESS",
                message = "permission request unavailable",
                status = permissionStatus(canScan = false, canAdvertise = false),
            ),
        )

        assertEquals(BluetoothPermissionState.NotDetermined, mapOnboardingPermissionResult(result))
    }
}
