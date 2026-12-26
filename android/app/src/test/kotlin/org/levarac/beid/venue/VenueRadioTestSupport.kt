package org.levarac.beid.venue

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothAdapter
import kotlin.test.assertNotNull
import org.levarac.barnard.BarnardB005EnvelopeV2
import org.levarac.parallax.venue.decodeVenueBundle
import org.robolectric.Shadows.shadowOf

/** A real signed envelope of the full-schedule conformance bundle, as the importer hands it over. */
internal fun signedVenueContainer(index: Int): ByteArray {
    val hex = assertNotNull(VenueBroadcastStaleEventTest::class.java.getResourceAsStream("/full-schedule.venue-bundle.hex"))
        .use { it.readBytes().decodeToString().trim() }
    val bundle = assertNotNull(decodeVenueBundle(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()))
    return assertNotNull(
        BarnardB005EnvelopeV2.encodeContainer(0, assertNotNull(bundle.envelopeAt(index), "envelope $index")),
    )
}

/** Puts everything in place that Barnard checks before it advertises; a test then takes one thing away. */
internal fun allowVenueBroadcast(application: Application) {
    shadowOf(application).grantPermissions(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_ADVERTISE,
        Manifest.permission.BLUETOOTH_CONNECT,
    )
    shadowOf(BluetoothAdapter.getDefaultAdapter()).apply {
        setEnabled(true)
        setIsMultipleAdvertisementSupported(true)
    }
}

/** The radio and Barnard keep these private and production needs no accessor for them. */
@Suppress("UNCHECKED_CAST")
internal fun <T> Any.privateField(name: String): T? =
    javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this) as T?
