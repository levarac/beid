package org.levarac.beid.venue

import android.Manifest
import android.app.Activity
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.AdvertiseCallback
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.levarac.barnard.BarnardBeaconChain
import org.levarac.barnard.BarnardConstraintEvent
import org.levarac.barnard.BarnardEngine
import org.levarac.barnard.BarnardEninMode
import org.levarac.barnard.BarnardErrorEvent
import org.levarac.barnard.BarnardEvent
import org.levarac.barnard.BarnardPermissionError
import org.levarac.barnard.BarnardPermissionResult
import org.levarac.barnard.BarnardPermissionStatus
import org.levarac.barnard.BarnardState
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The meaning of each Barnard code, and what the real radio reports to its host. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VenueRadioUpdateTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val updates = mutableListOf<VenueRadioUpdate>()
    private lateinit var activity: Activity
    private lateinit var radio: BarnardVenueRadio

    @BeforeTest
    fun setUp() {
        allowVenueBroadcast(application)
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        radio = BarnardVenueRadio(activity).apply { onUpdate = { updates += it } }
    }

    @AfterTest
    fun tearDown() = radio.dispose()

    @Test
    fun constraintCodesNameTheirCause() {
        val expected = mapOf(
            "bluetooth_unavailable" to VenueRadioFailure.BLUETOOTH_UNAVAILABLE,
            "bluetooth_off" to VenueRadioFailure.BLUETOOTH_UNAVAILABLE,
            "advertise_unsupported" to VenueRadioFailure.BLUETOOTH_UNAVAILABLE,
            "permission_denied" to VenueRadioFailure.PERMISSION_DENIED,
        ).mapValues { VenueRadioUpdate.Failed(it.value) }

        assertEquals<Map<String, VenueRadioUpdate?>>(expected, expected.mapValues { venueRadioUpdate(constraint(it.key)) })
    }

    @Test
    fun advertiseFailureCountsOnlyAsAnError() {
        assertEquals(
            VenueRadioUpdate.Failed(VenueRadioFailure.ADVERTISE_FAILED), venueRadioUpdate(error("advertise_failed")),
        )
        assertEquals(null, venueRadioUpdate(state("advertise_failed")))
    }

    @Test
    fun advertiseStatesAreTransitions() {
        assertEquals(VenueRadioUpdate.AdvertisingRequested, venueRadioUpdate(state("advertise_start")))
        assertEquals(VenueRadioUpdate.Stopped, venueRadioUpdate(state("advertise_stop")))
    }

    @Test
    fun unrelatedCodesAreNoTransition() {
        val unrelated = listOf(
            state(null), state("leave_event"), state("join_event"), state("scan_start"), state("scan_stop"),
            state("bluetooth_off"), constraint("scan_failed"), constraint("advertise_failed"),
            error("scan_failed"), error("bluetooth_off"), error("advertise_start"),
        )

        assertEquals(unrelated.map { null }, unrelated.map(::venueRadioUpdate))
    }

    @Test
    fun onlyTheAdvertiseAndConnectPermissionsDecide() {
        assertTrue(allowsVenueBroadcast(answered()))
        assertTrue(allowsVenueBroadcast(answered(Manifest.permission.BLUETOOTH_SCAN)))
        assertTrue(allowsVenueBroadcast(answered(Manifest.permission.ACCESS_FINE_LOCATION)))
        assertFalse(allowsVenueBroadcast(answered(Manifest.permission.BLUETOOTH_ADVERTISE)))
        assertFalse(allowsVenueBroadcast(answered(Manifest.permission.BLUETOOTH_CONNECT)))
        val failed = BarnardPermissionError(code = "E_NO_ACTIVITY", message = "", status = answered().status)
        assertFalse(allowsVenueBroadcast(BarnardPermissionResult.Failed(failed)))
    }

    @Test
    fun oneAdvertiseFailureIsOneUpdate() {
        assertTrue(radio.start(signedVenueContainer(0)))
        idle()
        assertEquals(listOf<VenueRadioUpdate>(VenueRadioUpdate.AdvertisingRequested), updates)
        updates.clear()

        val engine = assertNotNull(radio.privateField<BarnardEngine>("engine"))
        assertNotNull(engine.privateField<AdvertiseCallback>("advertiseCallback"))
            .onStartFailure(AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR)
        idle()

        assertEquals(listOf<VenueRadioUpdate>(VenueRadioUpdate.Failed(VenueRadioFailure.ADVERTISE_FAILED)), updates)
    }

    @Test
    fun aFailedStartReportsItsCauseOnceAndNotDuringTheCall() {
        shadowOf(BluetoothAdapter.getDefaultAdapter()).setEnabled(false)

        assertFalse(radio.start(signedVenueContainer(0)))
        assertEquals(emptyList(), updates)
        idle()

        assertEquals(listOf<VenueRadioUpdate>(VenueRadioUpdate.Failed(VenueRadioFailure.BLUETOOTH_UNAVAILABLE)), updates)
    }

    /** The permission can be gone by the time the radio starts. */
    @Test
    fun aStartWithoutThePermissionReportsThePermission() {
        shadowOf(application).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)

        assertFalse(radio.start(signedVenueContainer(0)))
        idle()

        assertEquals(listOf<VenueRadioUpdate>(VenueRadioUpdate.Failed(VenueRadioFailure.PERMISSION_DENIED)), updates)
    }

    /** No Barnard event explains a refused container, so only the radio's own report can. */
    @Test
    fun aRefusedContainerAlsoEndsWithACause() {
        assertFalse(radio.start(byteArrayOf(1)))
        idle()

        assertEquals(listOf<VenueRadioUpdate>(VenueRadioUpdate.Failed(VenueRadioFailure.CONTAINER_REJECTED)), updates)
    }

    @Test
    fun stoppingAfterAFailedStartLeavesNothingToReport() {
        assertFalse(radio.start(byteArrayOf(1)))

        radio.stop()
        idle()

        assertEquals(emptyList(), updates)
    }

    @Test
    fun theRadioWaitsForBluetoothOnlyWhileThePermissionRequestIsOpen() {
        val answers = mutableListOf<Boolean>()
        radio.requestPermission { answers += it }
        assertEquals(listOf(true), answers)
        assertEquals(emptyList(), updates)

        shadowOf(application).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        radio.requestPermission { answers += it }

        assertEquals(listOf(true), answers)
        assertEquals(listOf<VenueRadioUpdate>(VenueRadioUpdate.WaitingForBluetooth), updates)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun constraint(code: String) =
        BarnardEvent.Constraint(BarnardConstraintEvent(code = code, message = null, requiredAction = null))

    private fun error(code: String) = BarnardEvent.Error(BarnardErrorEvent(code = code, message = "", recoverable = true))

    private fun state(reasonCode: String?) = BarnardEvent.State(
        BarnardState(
            isScanning = false, isAdvertising = false, eventCode = null, eninMode = BarnardEninMode.FIXED_LENGTH,
            eninSeconds = 300, beaconChain = BarnardBeaconChain.ethereumMainnet, reasonCode = reasonCode,
        ),
    )

    /** What Barnard answers with Bluetooth off: canAdvertise is false whatever the permissions are. */
    private fun answered(vararg missing: String) = BarnardPermissionResult.Granted(
        BarnardPermissionStatus(
            platform = "android", permissions = emptyMap(), requiredPermissions = emptyList(),
            missingPermissions = missing.toList(), requestablePermissions = emptyList(),
            blockedPermissions = emptyList(), canScan = false, canAdvertise = false,
        ),
    )
}
