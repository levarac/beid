package org.levarac.beid.venue

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.content.pm.PackageManager
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import org.junit.Rule
import org.junit.runner.RunWith
import org.levarac.barnard.BarnardB005EnvelopeV2
import org.levarac.barnard.BarnardEngine
import org.levarac.parallax.venue.decodeVenueBundle
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Android creates [VenueActivity] again when the phone is rotated or changes to dark mode. Drives the real
 * activity, [BarnardVenueRadio] and engine. The pack's answers and the clock are fakes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h1000dp-port-notnight-mdpi")
class VenueRecreationTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val expiry = VenueTestExpiry(now = 1_790_294_400)
    private val radio = BarnardVenueRadio(application)
    private val firstPack = venueTestPack().copy(container = signedContainer())
    private val nextPack = firstPack.copy(startAtUnixSeconds = 1_790_294_700, stopAtUnixSeconds = 1_790_295_000)
    private var outcome: VenueImportOutcome = VenueImportOutcome.Ready(firstPack)
    private var wait: CompletableDeferred<Unit>? = null
    private var checks = 0
    private val controller = VenueController(
        VenuePackImporter { checks++; wait?.await(); outcome }, radio, scope, clock = expiry.clock, expiry = expiry,
    )
    private val host by lazy { Robolectric.buildActivity(VenueActivity::class.java).setup() }
    private val state get() = controller.state.value

    @BeforeTest
    fun setUp() {
        shadowOf(application).grantPermissions(*BLUETOOTH_PERMISSIONS)
        shadowOf(BluetoothAdapter.getDefaultAdapter()).apply {
            setEnabled(true)
            setIsMultipleAdvertisementSupported(true)
        }
        useVenueSession { VenueSession(scope, radio, controller, registryClient = null) }
        host
    }

    @AfterTest
    fun tearDown() {
        if (!host.get().isDestroyed) leave()
    }

    @Test
    fun rotationDuringABroadcastKeepsItOnTheAir() = changeDuringABroadcastKeepsItOnTheAir("+land")

    @Test
    fun darkModeDuringABroadcastKeepsItOnTheAir() = changeDuringABroadcastKeepsItOnTheAir("+night")

    private fun changeDuringABroadcastKeepsItOnTheAir(qualifiers: String) {
        broadcast()
        checks = 0

        change(qualifiers)

        assertOnAir(stopAt = 1_790_294_700)
        assertEquals(firstPack, state.pack)
        assertEquals(0, checks)
        assertEquals(1, advertiseRequests())
        assertTrue(host.get().keepsScreenOn())
    }

    @Test
    fun broadcastStopsWhenTheNewScreenIsHidden() {
        broadcast()
        change("+land")

        host.pause().stop()
        assertFalse(engine().getState().isAdvertising)

        host.start().resume()
        idle()
        assertOnAir(stopAt = 1_790_294_700)
    }

    /** The content is not drawn yet, so only the activity can say that the screen was hidden. */
    @Test
    fun broadcastStopsWhenTheNewScreenIsHiddenBeforeItIsDrawn() {
        broadcast()
        val first = host.get()
        RuntimeEnvironment.setQualifiers("+land")
        host.configurationChange(application.resources.configuration)
        assertNotSame(first, host.get(), "precondition: Android creates the activity again")
        assertTrue(engine().getState().isAdvertising, "precondition: still on the air")
        assertFalse(host.get().keepsScreenOn(), "precondition: the content is not drawn")

        host.pause().stop()

        assertFalse(state.isBroadcasting)
        assertFalse(engine().getState().isAdvertising)
    }

    @Test
    fun changeWhileTheScreenIsHiddenResumesOnceAtTheReturn() {
        broadcast()
        checks = 0
        host.pause().stop()

        // The phone changes to dark mode while another app is in front, and the operator returns.
        change("+night")

        assertOnAir(stopAt = 1_790_294_700)
        assertEquals(1, checks)
        assertEquals(1, advertiseRequests())
    }

    @Test
    fun plannedCheckStillRunsAfterTheRotation() {
        broadcast()
        outcome = VenueImportOutcome.VerificationFailed(null)
        passTo(1_790_294_700)
        assertEquals(1_790_294_730, expiry.armedFor)

        change("+land")
        assertTrue(state.isInterrupted)
        assertEquals(1_790_294_730, expiry.armedFor)

        outcome = VenueImportOutcome.Ready(nextPack)
        passTo(1_790_294_730)
        assertOnAir(stopAt = 1_790_295_000)
    }

    @Test
    fun answerToACheckFromBeforeTheRotationStartsOneRadio() {
        broadcast()
        outcome = VenueImportOutcome.Ready(nextPack)
        val check = CompletableDeferred<Unit>().also { wait = it }
        passTo(1_790_294_700)
        checks = 0

        change("+land")
        check.complete(Unit)
        idle()

        assertOnAir(stopAt = 1_790_295_000)
        assertEquals(0, checks)
        assertEquals(1, advertiseRequests())
    }

    @Test
    fun permissionAnsweredAfterTheRotationStartsTheBroadcast() {
        shadowOf(application).denyPermissions(*BLUETOOTH_PERMISSIONS)
        load()
        controller.start()
        idle()
        val request = assertNotNull(shadowOf(host.get()).lastRequestedPermission, "precondition: a request is open")

        change("+land")
        shadowOf(application).grantPermissions(*BLUETOOTH_PERMISSIONS)
        host.get().onRequestPermissionsResult(
            request.requestCode, request.requestedPermissions,
            IntArray(request.requestedPermissions.size) { PackageManager.PERMISSION_GRANTED },
        )
        idle()

        assertOnAir(stopAt = 1_790_294_700)
    }

    @Test
    fun permissionIsAskedForByTheNewScreen() {
        shadowOf(application).denyPermissions(*BLUETOOTH_PERMISSIONS)
        load()
        change("+land")

        controller.start()
        idle()

        assertNotNull(shadowOf(host.get()).lastRequestedPermission, "the new activity asks")
    }

    @Test
    fun rotationBeforeStartAndAfterStopKeepsThePackAndStartsNothing() {
        load()
        change("+land")
        assertEquals(firstPack, state.pack)
        assertEquals(0, advertiseRequests())

        controller.start()
        idle()
        controller.stop()
        change("+port")
        assertEquals(firstPack, state.pack)
        assertEquals(VenueNotice.STOPPED, state.message)
        assertFalse(state.isBroadcasting)
        assertFalse(engine().getState().isAdvertising)
    }

    @Test
    fun typedLinkSurvivesTheRotation() {
        compose.onNodeWithTag("venue-link").performTextInput(LINK)

        change("+land")

        assertEquals(LINK, linkText())
    }

    @Test
    fun leavingTheScreenStopsAndReleasesTheRadio() {
        broadcast()
        change("+land")

        leave()

        assertFalse(engine().getState().isAdvertising)
        assertNull(expiry.armedFor)
        assertFalse(scope.isActive)
        controller.start()
        idle()
        assertFalse(engine().getState().isAdvertising, "a session that has ended starts nothing")
    }

    private fun load() {
        controller.useLink(LINK)
        idle()
    }

    private fun broadcast() {
        load()
        controller.start()
        idle()
        assertOnAir(stopAt = 1_790_294_700)
    }

    private fun change(qualifiers: String) {
        val first = host.get()
        RuntimeEnvironment.setQualifiers(qualifiers)
        host.configurationChange(application.resources.configuration)
        assertNotSame(first, host.get(), "precondition: Android creates the activity again")
        assertTrue(first.isDestroyed)
        host.visible()
        idle()
        compose.waitForIdle()
    }

    private fun passTo(time: Long) {
        expiry.advanceTo(time)
        idle()
    }

    private fun leave() {
        host.get().finish()
        host.pause().stop().destroy()
    }

    private fun assertOnAir(stopAt: Long) {
        assertTrue(state.isBroadcasting, "the screen shows a broadcast")
        assertTrue(engine().getState().isAdvertising, "Barnard advertises")
        assertEquals(stopAt, expiry.armedFor, "stop time")
    }

    /** How many advertisements are on the air. */
    private fun advertiseRequests(): Int =
        shadowOf(BluetoothAdapter.getDefaultAdapter().bluetoothLeAdvertiser).advertisementRequestCount

    private fun linkText(): String? =
        compose.onNodeWithTag("venue-link").fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text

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
        const val LINK = "https://venue.example/#test"
        val BLUETOOTH_PERMISSIONS = arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
    }
}
