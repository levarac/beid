package org.levarac.beid.venue

import android.Manifest
import android.app.Activity
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattServer
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.levarac.barnard.BarnardB005EnvelopeV2
import org.levarac.barnard.BarnardEngine
import org.levarac.parallax.venue.decodeVenueBundle
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBluetoothGattServer

/**
 * Barnard 0.9.2 keeps the last joined event code in the `barnard` preferences
 * and every new [BarnardEngine] reads it at init. A venue broadcast started on
 * a phone that joined an event as a participant must not serve that event's
 * B002, B003 and B004 values (#1143; iOS: `VenueBroadcastStaleEventTests`).
 *
 * Drives the real [BarnardVenueRadio] and the real engine. Only the Android
 * Bluetooth stack is a shadow, and reads go through the engine's own GATT
 * server callback, so the B00x checks see the bytes a peer would receive.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [RecordingGattServerShadow::class])
class VenueBroadcastStaleEventTest {
    /** Reports every failed check of a case, not only the first. */
    @get:Rule val checks = ErrorCollector()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val barnardPrefs = application.getSharedPreferences("barnard", Context.MODE_PRIVATE)
    private lateinit var participant: BarnardEngine
    private lateinit var radio: BarnardVenueRadio

    @BeforeTest
    fun setUp() {
        shadowOf(application).grantPermissions(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
        shadowOf(application.packageManager).setSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE, true)
        shadowOf(BluetoothAdapter.getDefaultAdapter()).apply {
            setEnabled(true)
            setIsMultipleAdvertisementSupported(true)
        }

        storeStaleEvent()
        // Shares the device secret with the radio, so its values are exactly
        // those of the stale event. It also proves the seeded key is the one
        // Barnard reads; with a wrong key the cases below would pass vacuously.
        participant = BarnardEngine(application)
        assertEquals(STALE_EVENT_CODE, participant.getCurrentEventCode(), "precondition: Barnard restores the seed")

        radio = BarnardVenueRadio(Robolectric.buildActivity(Activity::class.java).get())
    }

    @AfterTest
    fun tearDown() {
        if (::radio.isInitialized) radio.dispose()
        if (::participant.isInitialized) participant.dispose()
    }

    @Test
    fun startLeavesTheStoredEventAndServesOnlyTheContainer() {
        val container = signedContainer(0)

        assertStarts(container)

        checkServesOnly(container)
    }

    @Test
    fun refreshLeavesAnEventStoredAfterTheFirstStart() {
        assertStarts(signedContainer(0))
        storeStaleEvent()
        val refreshed = signedContainer(1)

        assertStarts(refreshed)

        checkServesOnly(refreshed)
    }

    private fun storeStaleEvent() {
        assertTrue(barnardPrefs.edit().putString("eventCode", STALE_EVENT_CODE).commit())
    }

    private fun assertStarts(container: ByteArray) {
        assertTrue(radio.start(container), "precondition: the container is accepted")
        // Barnard reports a missing permission or adapter as an event, not as
        // an exception, so a true result alone does not mean it is on the air.
        assertTrue(engine().getState().isAdvertising, "precondition: the engine advertises")
    }

    private fun checkServesOnly(container: ByteArray) {
        check { assertNull(barnardPrefs.getString("eventCode", null), "stored event code") }
        check { assertNull(engine().getCurrentEventCode(), "engine event code") }
        check { assertEquals(container.toHex(), engine().ownEventInfoEnvelopeV2?.toHex(), "engine container") }

        // Sampled on both sides of the read in case an ENIN boundary falls in between.
        val staleBefore = participant.getCurrentRpi()
        val rpid = readAsPeer("B002")
        val staleAfter = participant.getCurrentRpi()
        check {
            assertEquals(BluetoothGatt.GATT_SUCCESS, rpid.status, "B002 status")
            assertEquals(17, rpid.value?.size, "B002 length")
            val served = rpid.value?.drop(1)?.toByteArray()?.toHex()
            assertTrue(
                served != staleBefore && served != staleAfter,
                "B002 serves the stale event's RPID: stale <$staleBefore>, served <$served>",
            )
        }
        check {
            assertEquals(GattResponse(BluetoothGatt.GATT_READ_NOT_PERMITTED, null), readAsPeer("B003"), "B003 display ID")
        }
        check {
            assertEquals(GattResponse(BluetoothGatt.GATT_SUCCESS, byteArrayOf()), readAsPeer("B004"), "B004 event code hash")
        }
        check {
            assertEquals(GattResponse(BluetoothGatt.GATT_SUCCESS, container), readAsPeer("B005"), "B005 event info")
        }
    }

    private fun check(assertion: () -> Unit) {
        checks.checkSucceeds { assertion() }
    }

    private fun readAsPeer(characteristic: String): GattResponse {
        val server = assertNotNull(engine().privateField<BluetoothGattServer>("gattServer"), "GATT server")
        val shadow = Shadow.extract<RecordingGattServerShadow>(server)
        val target = assertNotNull(
            server.getService(bluetoothUuid("B001"))?.getCharacteristic(bluetoothUuid(characteristic)),
            "characteristic $characteristic",
        )
        val peer = BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:55")
        shadow.recorded.clear()
        shadow.gattServerCallback.onCharacteristicReadRequest(peer, 1, 0, target)
        return shadow.recorded.single()
    }

    /** The radio keeps its engine private and production needs no accessor for it. */
    private fun engine(): BarnardEngine = assertNotNull(radio.privateField<BarnardEngine>("engine"))

    @Suppress("UNCHECKED_CAST")
    private fun <T> Any.privateField(name: String): T? =
        javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this) as T?

    private fun signedContainer(index: Int): ByteArray {
        val hex = assertNotNull(javaClass.getResourceAsStream("/full-schedule.venue-bundle.hex"))
            .use { it.readBytes().decodeToString().trim() }
        val bundle = assertNotNull(decodeVenueBundle(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()))
        return assertNotNull(
            BarnardB005EnvelopeV2.encodeContainer(0, assertNotNull(bundle.envelopeAt(index), "envelope $index")),
        )
    }

    private companion object {
        const val STALE_EVENT_CODE = "stale-participant-event"

        fun bluetoothUuid(short: String): UUID = UUID.fromString("0000$short-0000-1000-8000-00805F9B34FB")
    }
}

/** Robolectric's own shadow records response bytes but not the status, and a refusal is a status. */
@Implements(BluetoothGattServer::class)
class RecordingGattServerShadow : ShadowBluetoothGattServer() {
    internal val recorded = mutableListOf<GattResponse>()

    @Implementation
    override fun sendResponse(
        device: BluetoothDevice?,
        requestId: Int,
        status: Int,
        offset: Int,
        value: ByteArray?,
    ): Boolean {
        recorded += GattResponse(status, value)
        return super.sendResponse(device, requestId, status, offset, value)
    }
}

/** Compares and prints by content; [ByteArray] does neither. */
internal class GattResponse(val status: Int, val value: ByteArray?) {
    override fun equals(other: Any?) =
        other is GattResponse && status == other.status && value.contentEquals(other.value)

    override fun hashCode() = 31 * status + value.contentHashCode()

    override fun toString() = "status=$status value=${value?.toHex()}"
}

private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
