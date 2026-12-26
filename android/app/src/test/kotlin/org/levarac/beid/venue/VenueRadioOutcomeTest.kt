package org.levarac.beid.venue

import android.Manifest
import android.app.Activity
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.AdvertiseCallback
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.levarac.barnard.BarnardEngine
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * What the Venue screen says must match what the radio did. Drives the real
 * controller, the real [BarnardVenueRadio] and the real Barnard engine; only
 * the Android Bluetooth stack is a shadow. Barnard posts its events to the main
 * looper, so each case drains that looper before it looks at the screen state.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VenueRadioOutcomeTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val adapter get() = shadowOf(BluetoothAdapter.getDefaultAdapter())
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private lateinit var activity: Activity
    private lateinit var radio: BarnardVenueRadio
    private lateinit var controller: VenueController
    private var container = signedVenueContainer(0)
    @get:Rule val folder = TemporaryFolder()

    @BeforeTest
    fun setUp() {
        allowVenueBroadcast(application)
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        radio = BarnardVenueRadio(activity)
        val importer = FakeVenueImporter()
        importer.decide = { VenueServingDecision.Permitted(venueTestPermit().copy(container = container)) }
        controller = venueTestController(importer, radio, scope, File(folder.root, "venue-public-artifact.json"))
        check()
    }

    @AfterTest
    fun tearDown() {
        controller.dispose()
        scope.cancel()
    }

    @Test
    fun anAcceptedStartBroadcasts() {
        start()

        assertBroadcasting()
        assertContentEquals(container, engine().ownEventInfoEnvelopeV2)
    }

    @Test
    fun bluetoothOffAtStartBlamesBluetoothAndNotThePermission() {
        adapter.setEnabled(false)

        start()

        assertStopped(VenueRadioFailure.BLUETOOTH_UNAVAILABLE)
    }

    @Test
    fun unsupportedAdvertisingBlamesBluetoothAndNotThePermission() {
        adapter.setIsMultipleAdvertisementSupported(false)

        start()

        assertStopped(VenueRadioFailure.BLUETOOTH_UNAVAILABLE)
    }

    @Test
    fun startFailsWhenTheEngineIsNotAdvertisingAfterwards() {
        adapter.setEnabled(false)

        assertFalse(radio.start(container))
    }

    @Test
    fun permissionDeniedAtTheDialogAsksForThePermission() {
        shadowOf(application).denyPermissions(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
        start()
        assertTrue(controller.state.value.isStarting, "precondition: the dialog is open")

        answerPermissionDialog()

        assertStopped(VenueRadioFailure.PERMISSION_DENIED)
    }

    @Test
    fun aMissingScanPermissionDoesNotBlockABroadcast() {
        shadowOf(application).denyPermissions(Manifest.permission.BLUETOOTH_SCAN)
        start()

        answerPermissionDialog()

        assertBroadcasting()
    }

    @Test
    fun aContainerTheRadioRefusesIsReportedAsRefused() {
        container = byteArrayOf(1)
        check()

        start()

        assertStopped(VenueRadioFailure.CONTAINER_REJECTED)
    }

    @Test
    fun anAdvertiseFailureAfterStartEndsTheBroadcast() {
        start()
        assertBroadcasting()
        val failed = engine()

        failed.failAdvertising()
        idle()

        assertStopped(VenueRadioFailure.ADVERTISE_FAILED)
        assertNull(failed.ownEventInfoEnvelopeV2, "container")
    }

    @Test
    fun anAdvertiseFailureClosesTheGattServer() {
        start()
        val failed = engine()
        assertNotNull(failed.privateField<Any>("gattServer"), "precondition: the server is open")

        failed.failAdvertising()
        idle()

        assertNull(failed.privateField<Any>("gattServer"), "GATT server")
    }

    @Test
    fun switchingBluetoothOffEndsTheBroadcast() {
        start()
        assertBroadcasting()
        val broadcasting = engine()

        switchBluetoothOff()

        assertStopped(VenueRadioFailure.BLUETOOTH_UNAVAILABLE)
        assertNull(broadcasting.ownEventInfoEnvelopeV2, "container")
        assertFalse(broadcasting.getState().isAdvertising, "isAdvertising")
    }

    @Test
    fun anotherPackThatFindsBluetoothOffLeavesNothingOfTheEarlierBroadcast() {
        start()
        val earlier = engine()
        adapter.setEnabled(false)

        check()
        start()

        assertStopped(VenueRadioFailure.BLUETOOTH_UNAVAILABLE)
        assertNull(earlier.ownEventInfoEnvelopeV2, "container")
        assertFalse(earlier.getState().isAdvertising, "isAdvertising")
    }

    @Test
    fun aFailedBroadcastCanBeStartedAgainAfterACheck() {
        start()
        switchBluetoothOff()
        assertStopped(VenueRadioFailure.BLUETOOTH_UNAVAILABLE)
        adapter.setEnabled(true)

        controller.checkSavedPack()
        idle()
        start()

        assertBroadcasting()
    }

    @Test
    fun eventsOfAReplacedBroadcastDoNotEndTheNewOne() {
        start()
        val earlier = engine()
        // One failure is already queued on the main looper when the new pack comes, one arrives later.
        earlier.failAdvertising()
        container = signedVenueContainer(1)

        // Not check(), which would drain the looper before the new broadcast exists.
        controller.useLink(VENUE_LINK)
        controller.start()
        idle()
        earlier.failAdvertising()
        idle()

        assertBroadcasting()
        assertContentEquals(container, engine().ownEventInfoEnvelopeV2)
    }

    private fun check() {
        controller.useLink(VENUE_LINK)
        idle()
        assertIs<VenueServingStatus.Ready>(controller.state.value.status, "precondition: the pack is checked")
    }

    private fun start() {
        controller.start()
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun answerPermissionDialog() {
        val request = assertNotNull(shadowOf(activity).lastRequestedPermission, "permission request")
        val results = request.requestedPermissions.map { application.checkSelfPermission(it) }.toIntArray()
        assertTrue(radio.forwardPermissionResult(request.requestCode, request.requestedPermissions, results))
        idle()
    }

    private fun switchBluetoothOff() {
        adapter.setEnabled(false)
        for (state in listOf(BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF)) {
            application.sendBroadcast(
                Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, state),
            )
        }
        idle()
    }

    private fun assertBroadcasting() {
        assertIs<VenueServingStatus.Serving>(controller.state.value.status)
        assertTrue(engine().getState().isAdvertising, "isAdvertising")
    }

    private fun assertStopped(failure: VenueRadioFailure) {
        assertEquals(VenueServingStatus.RadioRefused(failure), controller.state.value.status)
        assertFalse(controller.state.value.isStarting)
    }

    private fun engine(): BarnardEngine = assertNotNull(radio.privateField<BarnardEngine>("engine"))

    private fun BarnardEngine.failAdvertising() = assertNotNull(privateField<AdvertiseCallback>("advertiseCallback"))
        .onStartFailure(AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR)
}
