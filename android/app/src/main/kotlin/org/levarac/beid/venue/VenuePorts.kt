package org.levarac.beid.venue

import android.Manifest
import android.app.Activity
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.levarac.barnard.BarnardEngine
import org.levarac.barnard.BarnardOwnEnvelopeV2Exception
import org.levarac.barnard.BarnardPermissionResult
import org.levarac.beid.sensing.BluetoothStateMonitor
import org.levarac.beid.sensing.currentBluetoothPermissionState

/**
 * The steps from a link to a permit. A saved pack goes through [importBundle] and [evaluate]
 * without [fetchBundle].
 */
internal interface VenuePackImporter {
    fun readLink(link: String): VenueLinkReading

    /** Null if the bundle could not be fetched. */
    suspend fun fetchBundle(bundleUrl: String): ByteArray?

    /** Verifies the identity and the whole signed schedule. Needs no clock and permits nothing. */
    suspend fun importBundle(bundleBytes: ByteArray, handoffBytes: ByteArray): VenueImportResult

    /** Reads the registry again, so a definition replaced since the import is noticed. */
    suspend fun evaluate(pack: VenueImportedPack, nowUnixSeconds: Long): VenueServingDecision
}

internal interface VenueRadio {
    /**
     * Receives updates on the main thread. [VenueRadioUpdate.Failed] and
     * [VenueRadioUpdate.Stopped] end the current broadcast, arrive at most once for it and
     * never during [start]. After [stop] or a new [start], nothing arrives for the earlier one.
     */
    var onUpdate: ((VenueRadioUpdate) -> Unit)?

    fun requestPermission(completion: (Boolean) -> Unit)

    /** True only if the engine is advertising. After false, one failure with the cause follows. */
    fun start(container: ByteArray): Boolean
    fun stop()
    fun forwardPermissionResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray): Boolean
    fun dispose()
}

/**
 * Broadcasts with a new engine per start, separate from the participant engine. Barnard
 * posts its events and reads `onEvent` only when the post runs, so an engine kept for the
 * next start would deliver the end of the earlier broadcast as the end of the new one.
 * Barnard's preferences, including the last joined event code, are shared by all engines.
 */
internal class BarnardVenueRadio(activity: Activity) : VenueRadio {
    override var onUpdate: ((VenueRadioUpdate) -> Unit)? = null

    private val appContext = activity.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.Main.immediate)

    /** Holds an open permission request, so it outlives the broadcasts. It never advertises. */
    private val permissionEngine = BarnardEngine(appContext).apply { setActivity(activity) }
    private val bluetooth = BluetoothStateMonitor(appContext) { currentBluetoothPermissionState(appContext) }
    private var engine: BarnardEngine? = null
    private var broadcast = 0L

    init {
        bluetooth.start()
        // Barnard does not notice that Bluetooth went off while it advertises.
        scope.launch {
            bluetooth.state.map { it.radioOn }.distinctUntilChanged().collect { radioOn ->
                if (!radioOn && engine != null) {
                    report(broadcast, VenueRadioUpdate.Failed(VenueRadioFailure.BLUETOOTH_UNAVAILABLE))
                }
            }
        }
    }

    override fun requestPermission(completion: (Boolean) -> Unit) {
        var answered = false
        permissionEngine.requestPermissions {
            answered = true
            completion(allowsVenueBroadcast(it))
        }
        if (!answered) onUpdate?.invoke(VenueRadioUpdate.WaitingForBluetooth)
    }

    override fun start(container: ByteArray): Boolean {
        retire()
        val started = broadcast
        val failure = try {
            val next = BarnardEngine(appContext)
            engine = next
            next.onEvent = { event -> venueRadioUpdate(event)?.let { report(started, it) } }
            // Barnard keeps the last joined event code in preferences and every new engine reads
            // it, so without this leave the broadcast serves that event's B002 to B004 values.
            // It must come before the install: leaveEvent also clears an installed container.
            next.leaveEvent()
            next.configureOwnEventInfoEnvelopeV2(container)
            next.startAdvertise()
            if (next.getState().isAdvertising) return true
            VenueRadioFailure.ADVERTISE_FAILED
        } catch (_: BarnardOwnEnvelopeV2Exception) {
            VenueRadioFailure.CONTAINER_REJECTED
        } catch (_: Exception) {
            VenueRadioFailure.ADVERTISE_FAILED
        }
        // Barnard has already posted the cause if it knows one. This runs behind it and
        // counts only if no cause came, so a failed start never ends without one.
        mainHandler.post { report(started, VenueRadioUpdate.Failed(failure)) }
        return false
    }

    override fun stop() = retire()

    override fun forwardPermissionResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ): Boolean = permissionEngine.onRequestPermissionsResult(requestCode, permissions, grantResults)

    override fun dispose() {
        retire()
        scope.cancel()
        bluetooth.stop()
        permissionEngine.dispose()
    }

    private fun report(from: Long, update: VenueRadioUpdate) {
        if (from != broadcast) return
        // Clear the radio before the screen stops saying that it broadcasts.
        if (update is VenueRadioUpdate.Failed || update == VenueRadioUpdate.Stopped) retire()
        onUpdate?.invoke(update)
    }

    /** Each step runs even if an earlier one throws, for example while Bluetooth is going down. */
    private fun retire() {
        broadcast++
        val retired = engine ?: return
        engine = null
        retired.onEvent = null
        runCatching { retired.configureOwnEventInfoEnvelopeV2(null) }
        runCatching {
            // After an advertise failure Barnard's stopAdvertise returns before it closes the
            // GATT server. leaveEvent closes it and opens no new one while not advertising.
            if (retired.getState().isAdvertising) retired.stopAdvertise() else retired.leaveEvent()
        }
        runCatching { retired.dispose() }
    }
}

/**
 * Barnard also answers Granted after a denial, so the missing permissions decide. canAdvertise
 * cannot: it is also false with Bluetooth off, and [VenueRadio.start] reports that cause.
 * A broadcast does not need the scan permission.
 */
internal fun allowsVenueBroadcast(result: BarnardPermissionResult): Boolean =
    result is BarnardPermissionResult.Granted &&
        Manifest.permission.BLUETOOTH_ADVERTISE !in result.status.missingPermissions &&
        Manifest.permission.BLUETOOTH_CONNECT !in result.status.missingPermissions
