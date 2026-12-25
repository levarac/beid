package org.levarac.beid.venue

import android.Manifest
import android.app.Activity
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.AdvertiseCallback
import android.content.pm.PackageManager
import android.os.Build
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.runner.RunWith
import org.levarac.barnard.BarnardB005EnvelopeV2
import org.levarac.barnard.BarnardEngine
import org.levarac.parallax.venue.decodeVenueBundle
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * The screen may show a broadcast only while Barnard advertises. Drives the real [BarnardVenueRadio] and
 * the real engine. Only the Android Bluetooth stack and the operator's answers are shadows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VenueBluetoothTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val expiry = VenueTestExpiry(now = 1_790_294_400)
    private val radio = BarnardVenueRadio(application).apply { setActivity(activity) }
    private var outcome = VenueImportOutcome.Ready(venueTestPack().copy(container = signedContainer()))
    private val controller = VenueController({ outcome }, radio, scope, clock = expiry.clock, expiry = expiry)

    @BeforeTest
    fun turnBluetoothOn() {
        shadowOf(application.packageManager).setSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE, true)
        setBluetooth(on = true)
        shadowOf(application).denyPermissions(*BLUETOOTH_PERMISSIONS)
    }

    @AfterTest
    fun tearDown() {
        controller.dispose()
        scope.cancel()
    }

    @Test
    fun deniedPermissionIsNamedAndShowsNoBroadcast() {
        start()
        answer(isGranted = false)
        assertNoBroadcast(VenueNotice.BLUETOOTH_PERMISSION)

        // Android shows no second dialog after a final denial, and Barnard answers at once.
        controller.start()
        idle()
        assertNoBroadcast(VenueNotice.BLUETOOTH_PERMISSION)
    }

    @Test
    fun grantedPermissionStartsTheBroadcast() {
        start()
        answer(isGranted = true)

        assertBroadcast()
    }

    @Test
    fun permissionGrantedAfterADenialStartsTheBroadcast() {
        start()
        answer(isGranted = false)
        for (permission in BLUETOOTH_PERMISSIONS) {
            shadowOf(application.packageManager).setShouldShowRequestPermissionRationale(permission, true)
        }

        controller.start()
        idle()
        answer(isGranted = true)

        assertBroadcast()
    }

    @Test
    fun bluetoothThatIsOffIsNotAMissingPermissionAndShowsNoBroadcast() {
        shadowOf(application).grantPermissions(*BLUETOOTH_PERMISSIONS)
        setBluetooth(on = false)
        start()
        assertNoBroadcast(VenueNotice.RADIO_FAILED)

        setBluetooth(on = true)
        controller.start()
        idle()
        assertBroadcast()
    }

    @Test
    fun refreshAfterBluetoothWasTurnedOffShowsNoBroadcast() {
        broadcast()
        setBluetooth(on = false)

        controller.start()
        idle()

        assertNoBroadcast(VenueNotice.RADIO_FAILED)
    }

    /** Android drops the advertising when Bluetooth goes off and does not tell Barnard, which keeps isAdvertising. */
    @Test
    fun refreshAfterBluetoothWentOffAndOnAdvertisesAgain() {
        broadcast()
        BluetoothAdapter.getDefaultAdapter().bluetoothLeAdvertiser.stopAdvertising(
            BarnardEngine::class.java.getDeclaredField("advertiseCallback").apply { isAccessible = true }
                .get(engine()) as AdvertiseCallback,
        )
        setBluetooth(on = false)
        setBluetooth(on = true)
        assertEquals(0, advertisements(), "precondition: nothing is on the air")

        controller.start()
        idle()

        assertBroadcast()
        assertEquals(1, advertisements())
    }

    /** The restart of the advertising happens inside one call, so the screen and the stop time do not see it. */
    @Test
    fun refreshOfARunningBroadcastNeverShowsItStopped() {
        broadcast()
        val shown = mutableListOf<VenueUiState>()
        scope.launch { controller.state.collect(shown::add) }

        controller.start()
        idle()

        assertTrue(shown.size > 1, "precondition: the refresh ran")
        assertTrue(shown.all { it.isBroadcasting }, "the screen shows a broadcast throughout")
        assertBroadcast()
        assertEquals(1, advertisements())
        assertEquals(1_790_294_700, expiry.armedFor)
    }

    @Test
    fun checkResumesTheBroadcastWithOneAdvertisementAndTheNextStopTime() {
        broadcast()

        passTheStopTime()

        assertBroadcast()
        assertEquals(1, advertisements())
        assertEquals(1_790_295_000, expiry.armedFor)
    }

    @Test
    fun checkDoesNotResumeWhileBluetoothIsOff() {
        broadcast()
        setBluetooth(on = false)

        passTheStopTime()

        assertNoBroadcast(VenueNotice.RADIO_FAILED)
        assertNull(expiry.armedFor)
    }

    @Test
    fun checkDoesNotResumeWithoutThePermission() {
        broadcast()
        shadowOf(application).denyPermissions(*BLUETOOTH_PERMISSIONS)

        passTheStopTime()
        answer(isGranted = false)

        assertNoBroadcast(VenueNotice.BLUETOOTH_PERMISSION)
        assertNull(expiry.armedFor)
    }

    /** Barnard asks for the location there, because it needs it to scan. A broadcast does not. */
    @Test
    fun deniedLocationOnAnOlderAndroidDoesNotStopABroadcast() {
        val sdk = Build.VERSION.SDK_INT
        // The build provides Robolectric's Android 14 only, and Barnard decides from this value.
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 30)
        try {
            start()
            val request = assertNotNull(shadowOf(activity).lastRequestedPermission, "precondition: Barnard asks")
            assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION), request.requestedPermissions.toList())
            answer(isGranted = false)

            assertBroadcast()
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)
        }
    }

    private fun start() {
        controller.useLink("https://venue.example/#test")
        idle()
        controller.start()
        idle()
    }

    private fun broadcast() {
        shadowOf(application).grantPermissions(*BLUETOOTH_PERMISSIONS)
        start()
        assertBroadcast()
    }

    private fun passTheStopTime() {
        outcome = VenueImportOutcome.Ready(
            outcome.pack.copy(startAtUnixSeconds = 1_790_294_700, stopAtUnixSeconds = 1_790_295_000),
        )
        expiry.advanceTo(1_790_294_700)
        idle()
    }

    private fun answer(isGranted: Boolean) {
        val request = assertNotNull(shadowOf(activity).lastRequestedPermission, "precondition: a request is open")
        if (isGranted) shadowOf(application).grantPermissions(*request.requestedPermissions)
        val result = if (isGranted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
        val isHandled = radio.forwardPermissionResult(
            request.requestCode, request.requestedPermissions, IntArray(request.requestedPermissions.size) { result },
        )
        assertTrue(isHandled, "precondition: Barnard waits for this answer")
        idle()
    }

    private fun assertBroadcast() {
        assertTrue(controller.state.value.isBroadcasting, "the screen shows a broadcast")
        assertTrue(engine().getState().isAdvertising, "Barnard advertises")
        assertNull(controller.state.value.message)
    }

    private fun assertNoBroadcast(notice: VenueNotice) {
        val state = controller.state.value
        assertFalse(state.isBroadcasting, "the screen shows a broadcast")
        assertFalse(state.isInterrupted, "the screen promises to resume")
        assertFalse(engine().getState().isAdvertising, "Barnard advertises")
        assertEquals(notice, state.message)
    }

    private fun setBluetooth(on: Boolean) {
        // A real adapter has no advertiser and supports no advertising while it is off.
        shadowOf(BluetoothAdapter.getDefaultAdapter()).apply {
            setEnabled(on)
            setIsMultipleAdvertisementSupported(on)
        }
    }

    private fun advertisements(): Int =
        shadowOf(BluetoothAdapter.getDefaultAdapter().bluetoothLeAdvertiser).advertisementRequestCount

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** The radio keeps its engine private and production needs no accessor for it. */
    private fun engine(): BarnardEngine =
        radio.javaClass.getDeclaredField("engine").apply { isAccessible = true }.get(radio) as BarnardEngine

    private fun signedContainer(): ByteArray {
        val hex = assertNotNull(javaClass.getResourceAsStream("/full-schedule.venue-bundle.hex"))
            .use { it.readBytes().decodeToString().trim() }
        val bundle = assertNotNull(decodeVenueBundle(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()))
        return assertNotNull(BarnardB005EnvelopeV2.encodeContainer(0, assertNotNull(bundle.envelopeAt(0))))
    }

    private companion object {
        val BLUETOOTH_PERMISSIONS = arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
    }
}
