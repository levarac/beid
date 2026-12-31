package org.levarac.beid.venue

import android.Manifest
import android.app.Activity
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.AdvertiseCallback
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.runner.RunWith
import org.levarac.barnard.BarnardB005EnvelopeV2
import org.levarac.barnard.BarnardEngine
import org.levarac.parallax.venue.decodeVenueBundle
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Barnard can accept a start and report later that Android refused it, and it does not notice that Bluetooth
 * went off. Drives the real controller, [BarnardVenueRadio] and engine. Only Android's Bluetooth is a shadow.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VenueRadioFailureTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val barnardPrefs = application.getSharedPreferences("barnard", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val expiry = VenueTestExpiry(now = 1_790_294_400)
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val radio = BarnardVenueRadio(application).apply { setActivity(activity) }
    private var pack = venueTestPack().copy(container = signedContainer(0))
    private val controller =
        VenueController({ VenueImportOutcome.Ready(pack) }, radio, scope, clock = expiry.clock, expiry = expiry)
    private val state get() = controller.state.value

    @BeforeTest
    fun allowBroadcasts() {
        shadowOf(application).grantPermissions(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
        shadowOf(BluetoothAdapter.getDefaultAdapter()).setIsMultipleAdvertisementSupported(true)
        setBluetooth(BluetoothAdapter.STATE_ON)
    }

    @AfterTest
    fun tearDown() {
        controller.dispose()
        scope.cancel()
    }

    @Test
    fun aFailureThatComesLaterEndsTheBroadcast() {
        broadcast()

        failAdvertising()
        idle()

        assertEnded(VenueRadioFailure.ADVERTISE_FAILED)
        controller.start()
        idle()
        assertBroadcast()
    }

    /** Barnard leaves it open after such a failure (levarac/barnard#255). */
    @Test
    fun aFailureThatComesLaterClosesTheGattServer() {
        broadcast()
        val failed = engine()
        failAdvertising()
        assertNotNull(gattServer(failed), "precondition: Barnard leaves it open")

        idle()

        assertNull(gattServer(failed))
        assertNull(failed.ownEventInfoEnvelopeV2, "container")
    }

    @Test
    fun theEndOfTheScreenClosesTheGattServerOfAFailedStart() {
        broadcast()
        val failed = engine()
        failAdvertising()

        radio.dispose()

        assertNull(gattServer(failed))
    }

    /** Android refuses a second start with the callback of a failed one, and Barnard always uses the same. */
    @Test
    fun everyStartAfterAFailureCanAskForThePermissionAndBroadcast() {
        // Without it Barnard does not ask for a permission a second time.
        shadowOf(application.packageManager)
            .setShouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT, true)
        broadcast()
        repeat(2) {
            failAdvertising()
            idle()
            assertEnded(VenueRadioFailure.ADVERTISE_FAILED)
            shadowOf(application).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
            controller.start()
            idle()
            val request = assertNotNull(shadowOf(activity).lastRequestedPermission, "the dialog")
            shadowOf(application).grantPermissions(*request.requestedPermissions)
            assertTrue(
                radio.forwardPermissionResult(
                    request.requestCode, request.requestedPermissions, IntArray(request.requestedPermissions.size),
                ),
                "the radio waits for this answer",
            )
            idle()
            assertBroadcast()
        }
    }

    @Test
    fun bluetoothThatGoesOffEndsTheBroadcastAndItDoesNotComeBackByItself() {
        broadcast()

        setBluetooth(BluetoothAdapter.STATE_TURNING_OFF)
        assertEnded(VenueRadioFailure.BLUETOOTH_UNAVAILABLE)
        assertNull(gattServer(engine()))
        setBluetooth(BluetoothAdapter.STATE_OFF)
        setBluetooth(BluetoothAdapter.STATE_ON)

        assertEnded(VenueRadioFailure.BLUETOOTH_UNAVAILABLE)
        assertEquals(0, advertisements())
        controller.start()
        idle()
        assertBroadcast()

        setBluetooth(BluetoothAdapter.STATE_OFF)
        assertEnded(VenueRadioFailure.BLUETOOTH_UNAVAILABLE)
    }

    /** Barnard posts its events. The failure of the first broadcast is still waiting when the second one starts. */
    @Test
    fun eventsOfAnEarlierBroadcastDoNotEndTheNewOne() {
        broadcast()
        failAdvertising()
        pack = pack.copy(container = signedContainer(1))

        assertTrue(radio.start(pack.container))
        idle()
        assertTrue(state.isBroadcasting)
        assertTrue(engine().getState().isAdvertising)
        assertContentEquals(pack.container, engine().ownEventInfoEnvelopeV2)

        // The restart inside a Refresh posts a stop and a start.
        controller.start()
        idle()
        assertBroadcast()
    }

    @Test
    fun nothingIsReportedAfterStopOrTheEndOfTheScreenOrWhileItIsHidden() {
        val ended = mutableListOf<VenueRadioFailure>()
        val report = assertNotNull(radio.onEnded, "precondition: the controller listens")
        radio.onEnded = { ended += it; report(it) }
        val silences = mapOf<String, () -> Unit>(
            "stop" to { controller.stop() },
            "hidden" to { controller.hidden() },
            "dispose" to { controller.dispose() },
        )
        for ((name, silence) in silences) {
            broadcast()
            failAdvertising()
            silence()
            val before = state

            idle()
            setBluetooth(BluetoothAdapter.STATE_OFF)

            assertEquals(before, state, name)
            assertEquals(emptyList(), ended, name)
            setBluetooth(BluetoothAdapter.STATE_ON)
            if (name == "hidden") controller.shown()
            idle()
        }
    }

    @Test
    fun aRefusedStartNamesItsCause() {
        shadowOf(BluetoothAdapter.getDefaultAdapter()).setIsMultipleAdvertisementSupported(false)
        assertRefused(VenueRadioFailure.BLUETOOTH_UNAVAILABLE)
        shadowOf(BluetoothAdapter.getDefaultAdapter()).setIsMultipleAdvertisementSupported(true)
        setBluetooth(BluetoothAdapter.STATE_OFF)
        assertRefused(VenueRadioFailure.BLUETOOTH_UNAVAILABLE)
        setBluetooth(BluetoothAdapter.STATE_ON)
        pack = pack.copy(container = byteArrayOf(1))
        assertRefused(VenueRadioFailure.CONTAINER_REJECTED)

        // The permission can be gone by the time the radio starts, and then no dialog has asked for it.
        for (permission in listOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)) {
            shadowOf(application).denyPermissions(permission)
            assertFalse(radio.start(signedContainer(0)))
            assertEquals(VenueRadioFailure.PERMISSION_DENIED, radio.startFailure)
            shadowOf(application).grantPermissions(permission)
        }
    }

    /** Closing the server means leaving the event, which also forgets the one that this phone joined. */
    @Test
    fun aScreenThatNeverBroadcastKeepsTheEventThatThisPhoneJoined() {
        assertTrue(barnardPrefs.edit().putString("eventCode", "joined-event").commit())

        controller.useLink("https://venue.example/#test")
        idle()
        controller.stop()
        controller.dispose()
        idle()

        assertEquals("joined-event", barnardPrefs.getString("eventCode", null))
    }

    private fun assertRefused(failure: VenueRadioFailure) {
        controller.useLink("https://venue.example/#test")
        idle()
        controller.start()
        idle()
        assertFalse(state.isBroadcasting)
        assertEquals(VenueNotice.RADIO_FAILED, state.message)
        assertEquals(VenueRadioProblem(failure, wasBroadcasting = false), state.radioProblem)
    }

    private fun broadcast() {
        controller.useLink("https://venue.example/#test")
        idle()
        controller.start()
        idle()
        assertBroadcast()
    }

    private fun assertBroadcast() {
        assertTrue(state.isBroadcasting, "the screen shows a broadcast")
        assertTrue(engine().getState().isAdvertising, "Barnard advertises")
        assertNull(state.radioProblem)
    }

    private fun assertEnded(failure: VenueRadioFailure) {
        assertFalse(state.isBroadcasting, "the screen shows a broadcast")
        assertFalse(state.isInterrupted, "the screen promises to resume")
        assertEquals(VenueNotice.RADIO_FAILED, state.message)
        assertEquals(VenueRadioProblem(failure, wasBroadcasting = true), state.radioProblem)
        assertEquals(pack, state.pack)
        assertNull(expiry.armedFor)
        assertFalse(engine().getState().isAdvertising, "Barnard advertises")
        assertNull(engine().ownEventInfoEnvelopeV2, "container")
    }

    /** As Android does, after it accepted the request. The events that Barnard makes of it still wait. */
    private fun failAdvertising() = assertNotNull(engine().privateField<AdvertiseCallback>("advertiseCallback"))
        .onStartFailure(AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR)

    private fun setBluetooth(to: Int) {
        shadowOf(BluetoothAdapter.getDefaultAdapter()).setEnabled(to == BluetoothAdapter.STATE_ON)
        application.sendBroadcast(
            Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, to),
        )
        idle()
    }

    private fun advertisements(): Int =
        shadowOf(BluetoothAdapter.getDefaultAdapter().bluetoothLeAdvertiser).advertisementRequestCount

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun gattServer(of: BarnardEngine): Any? = of.privateField("gattServer")

    /** The radio and Barnard keep these private and production needs no accessor for them. */
    private fun engine(): BarnardEngine = assertNotNull(radio.privateField<BarnardEngine>("engine"))

    @Suppress("UNCHECKED_CAST")
    private fun <T> Any.privateField(name: String): T? =
        javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this) as T?

    private fun signedContainer(index: Int): ByteArray {
        val hex = assertNotNull(javaClass.getResourceAsStream("/full-schedule.venue-bundle.hex"))
            .use { it.readBytes().decodeToString().trim() }
        val bundle = assertNotNull(decodeVenueBundle(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()))
        return assertNotNull(BarnardB005EnvelopeV2.encodeContainer(0, assertNotNull(bundle.envelopeAt(index))))
    }
}
