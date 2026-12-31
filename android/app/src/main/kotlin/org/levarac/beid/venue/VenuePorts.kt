package org.levarac.beid.venue

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.levarac.barnard.BarnardEngine
import org.levarac.barnard.BarnardOwnEnvelopeV2Exception
import org.levarac.barnard.BarnardPermissionResult
import org.levarac.beid.sensing.BluetoothStateMonitor
import org.levarac.beid.sensing.currentBluetoothPermissionState
import kotlin.math.abs

internal data class VenuePack(
    val eventIdHex: String,
    val displayName: String,
    val validFromUnixSeconds: Long,
    val validUntilUnixSeconds: Long,
    val container: ByteArray,
    /** The first second in which [container] may be broadcast. [stopAtUnixSeconds] is the first after it. */
    val startAtUnixSeconds: Long,
    val stopAtUnixSeconds: Long,
    /** What the link's server sent. A later check decides from it instead of downloading it again. */
    val bundle: ByteArray,
    val details: VenuePackDetails,
) {
    fun coversSecond(unixSeconds: Long): Boolean = unixSeconds in startAtUnixSeconds until stopAtUnixSeconds
}

/** What the screen shows about a checked pack beside its name and its permit. */
internal data class VenuePackDetails(
    val registrarHex: String,
    val bundleDigestHex: String,
    /** How many relays the announcement has passed through. */
    val relayHopCount: Int,
    /** The end of the signed schedule. No permit reaches beyond it, and most end long before. */
    val scheduleEndsAtUnixSeconds: Long,
)

internal sealed interface VenueImportOutcome {
    data class Ready(val pack: VenuePack) : VenueImportOutcome
    data object LinkUnreadable : VenueImportOutcome
    data object BundleAddressMissing : VenueImportOutcome
    data object BundleAddressUnsupported : VenueImportOutcome
    data object FetchFailed : VenueImportOutcome
    data object LinkPackMismatch : VenueImportOutcome

    /** [failure] says why, or is null for an answer that this version does not know. */
    data class VerificationFailed(val failure: VenueImportFailure?) : VenueImportOutcome

    /** [recheckAtUnixSeconds] is the time from which `notStarted` no longer applies. */
    data class NotReady(val reason: String, val recheckAtUnixSeconds: Long? = null) : VenueImportOutcome
}

/**
 * Why a pack was not verified. [sharedCode] is what shared calls it: the code that its identity check
 * gives, or for the two that this app finds out itself, the one that `venuePackSaveRule` names.
 */
internal enum class VenueImportFailure(val sharedCode: String) {
    MALFORMED_OR_OUT_OF_BOUNDS("malformed_or_out_of_bounds"),
    HANDOFF_MISMATCH("handoff_mismatch"),
    UNSUPPORTED_DEPLOYMENT("deployment_mismatch"),
    REGISTRY_UNAVAILABLE("registry_unavailable"),
    REGISTRY_SOURCE_MISMATCH("registry_source_mismatch"),
    ANCHORED_RECORD_MISSING("definition_not_registered"),
    DEFINITION_REJECTED("invalid_definition"),

    /** The event asks for a code to enter. This app does not broadcast such events. */
    GATED_EVENT_UNSUPPORTED("gated_event_unsupported"),
    ;

    companion object {
        fun ofSharedCode(code: String?): VenueImportFailure? = entries.firstOrNull { it.sharedCode == code }
    }
}

internal enum class VenueImportStage { GETTING, CHECKING }

/** Presentation progress only; the event named by a link is not a verified pack. */
internal data class VenueImportProgress(
    val eventIdHex: String,
    val stage: VenueImportStage,
    /** Set once a download has arrived. Its check comes after this and can still reject it. */
    val fetched: VenueFetchedBundle? = null,
)

/** The bytes that a link's server sent, and the [host] they came from. */
internal class VenueFetchedBundle(val bytes: ByteArray, val host: String)

internal fun interface VenuePackImporter {
    suspend fun import(link: String): VenueImportOutcome

    suspend fun import(link: String, onProgress: (VenueImportProgress) -> Unit): VenueImportOutcome = import(link)

    /**
     * Like [import], for a [bundle] that was downloaded from [link] and saved earlier. The production
     * importer trusts nothing about it, checks it in the same way and asks only the registry.
     */
    suspend fun importSaved(
        link: String,
        bundle: ByteArray,
        onProgress: (VenueImportProgress) -> Unit,
    ): VenueImportOutcome = import(link, onProgress)

    /**
     * Whether [pack], which came from [link], may be broadcast now, and with which envelope.
     *
     * The production importer decides from [VenuePack.bundle] and asks only the registry. The link names
     * the digest of its pack, so a new download could not bring a better one.
     */
    suspend fun recheck(link: String, pack: VenuePack): VenueImportOutcome = import(link)
}

/**
 * The system clock, and whether someone changed it. Compared with the time since boot, which nobody can
 * set and which goes on while the phone sleeps, the system clock moves only when it is changed.
 *
 * `ACTION_TIME_CHANGED` is not used: Android also sends it when the user switches between the 12-hour
 * and the 24-hour format, and it can hold it back while the app is in the background.
 */
internal class VenueClock(
    private val wallMillis: () -> Long = System::currentTimeMillis,
    // Not System.nanoTime(), which stands still while the phone sleeps.
    private val sinceBootMillis: () -> Long = SystemClock::elapsedRealtime,
) {
    fun nowMillis(): Long = wallMillis()

    fun nowSeconds(): Long = nowMillis() / 1_000L

    /** Keep this and pass it to [changedSince] later. */
    fun offsetMillis(): Long = wallMillis() - sinceBootMillis()

    fun changedSince(offsetMillis: Long): Boolean = abs(offsetMillis() - offsetMillis) >= CHANGE_MILLIS

    private companion object {
        // Android ignores smaller corrections too before it reports a changed clock.
        const val CHANGE_MILLIS = 1_000L
    }
}

/** Why nothing is going out. Android's counterpart of iOS's `VenueRadioFailure`. */
internal enum class VenueRadioFailure {
    CONTAINER_REJECTED,
    BLUETOOTH_UNAVAILABLE,
    ADVERTISE_FAILED,

    /** Android only: the runtime permission for Bluetooth is missing. */
    PERMISSION_DENIED,
}

internal interface VenueRadio {
    /**
     * Called on the main thread when a broadcast that [start] accepted has ended without [stop]. The radio
     * is already cleared then. Never called during [start], or after [stop] or [dispose].
     */
    var onEnded: ((VenueRadioFailure) -> Unit)?

    /** Why the last [start] returned false. */
    val startFailure: VenueRadioFailure

    /** The activity that shows the permission dialog. Null while there is none. */
    fun setActivity(activity: Activity?)
    fun requestPermission(completion: (Boolean) -> Unit)
    fun start(container: ByteArray): Boolean
    fun stop()
    fun forwardPermissionResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray): Boolean
    fun dispose()
}

/**
 * Runs a task once at an absolute time, or as soon as the system clock is changed before that: the
 * time was chosen with the old clock. Tests inject one to reach a pack's stop time without waiting.
 */
internal interface VenueExpiryScheduler {
    /** Replaces the waiting task. A [stopAtUnixSeconds] that has already come runs [task] at once. */
    fun schedule(stopAtUnixSeconds: Long, task: () -> Unit)
    fun cancel()
}

/**
 * Reads the clock again every second instead of waiting once for the whole period: a delay
 * does not count the time that the phone sleeps and does not notice a changed system clock.
 * A change is therefore noticed within about a second while the phone is awake.
 */
internal class VenueExpiryTimer(
    private val scope: CoroutineScope,
    private val clock: VenueClock,
) : VenueExpiryScheduler {
    private var job: Job? = null

    override fun schedule(stopAtUnixSeconds: Long, task: () -> Unit) {
        cancel()
        val offset = clock.offsetMillis()
        // The task can run inside start() and schedule the next pack, so the job is stored first.
        val waiting = scope.launch(start = CoroutineStart.LAZY) {
            while (clock.nowSeconds() < stopAtUnixSeconds && !clock.changedSince(offset)) delay(CLOCK_CHECK_MILLIS)
            task()
        }
        job = waiting
        waiting.start()
    }

    override fun cancel() {
        job?.cancel()
        job = null
    }

    private companion object {
        const val CLOCK_CHECK_MILLIS = 1_000L
    }
}

/**
 * A venue-only engine. It is a separate instance from the participant engine, but
 * Barnard's preferences, including the last joined event code, are shared by both.
 */
internal class BarnardVenueRadio(context: Context) : VenueRadio {
    private val appContext = context.applicationContext
    private var activity: Activity? = null
    private var engine = newEngine()
    private val bluetooth = BluetoothStateMonitor(appContext) { currentBluetoothPermissionState(appContext) }
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    override var onEnded: ((VenueRadioFailure) -> Unit)? = null
    override var startFailure = VenueRadioFailure.ADVERTISE_FAILED
        private set

    /** True from a start that Barnard accepted until the broadcast ends, for whatever reason. */
    private var isAccepted = false

    /** True from any start until [clear]. An engine that does not advertise although it was started has failed. */
    private var wasStarted = false

    init {
        // Barnard does not notice that Bluetooth went off and still takes itself for advertising.
        bluetooth.start()
        scope.launch { bluetooth.state.collect { if (!it.radioOn) end(VenueRadioFailure.BLUETOOTH_UNAVAILABLE) } }
    }

    private fun newEngine() = BarnardEngine(appContext).apply {
        setActivity(activity)
        // Barnard posts its events, so one of an earlier broadcast, such as the stop inside our own restart,
        // can arrive in a new one. An event is therefore only the occasion to ask what is true now.
        onEvent = { if (!getState().isAdvertising) end(VenueRadioFailure.ADVERTISE_FAILED) }
    }

    override fun setActivity(activity: Activity?) {
        this.activity = activity
        engine.setActivity(activity)
    }

    override fun requestPermission(completion: (Boolean) -> Unit) {
        // Granted only means that the dialog was answered. Its status has the answer. Up to Android 11 it
        // also names the location permission, which a broadcast does not need.
        engine.requestPermissions { result ->
            completion(
                result is BarnardPermissionResult.Granted &&
                    result.status.missingPermissions.none { it in ADVERTISE_PERMISSIONS },
            )
        }
    }

    override fun start(container: ByteArray): Boolean {
        isAccepted = false
        replaceFailedEngine()
        wasStarted = true
        val result = runCatching { advertise(container) }
        isAccepted = result.getOrDefault(false)
        if (!isAccepted) {
            startFailure = causeOf(result.exceptionOrNull())
            clear()
        }
        return isAccepted
    }

    private fun advertise(container: ByteArray): Boolean {
        // Barnard still takes itself for advertising after Bluetooth was turned off and on, and its start
        // then does nothing. Stopping first makes every start a real one, and isAdvertising its result.
        engine.stopAdvertise()
        // Barnard keeps the last joined event code in preferences and every new engine reads
        // it, so without this leave the broadcast serves that event's B002 to B004 values.
        // It must come before the install: leaveEvent also clears an installed container.
        engine.leaveEvent()
        // Clear first: Barnard deliberately retains an older value if replacement fails.
        engine.configureOwnEventInfoEnvelopeV2(null)
        engine.configureOwnEventInfoEnvelopeV2(container)
        engine.startAdvertise()
        // Barnard reports a missing permission, or Bluetooth that is off, as an event and not as an exception.
        return engine.getState().isAdvertising
    }

    /** Barnard posts its own reason, which would come too late, so this looks at what it looked at. */
    private fun causeOf(error: Throwable?): VenueRadioFailure {
        val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
        return when {
            error is BarnardOwnEnvelopeV2Exception -> VenueRadioFailure.CONTAINER_REJECTED
            adapter?.isEnabled != true -> VenueRadioFailure.BLUETOOTH_UNAVAILABLE
            engine.getPermissionStatus().missingPermissions.any { it in ADVERTISE_PERMISSIONS } ->
                VenueRadioFailure.PERMISSION_DENIED
            !adapter.isMultipleAdvertisementSupported -> VenueRadioFailure.BLUETOOTH_UNAVAILABLE
            else -> VenueRadioFailure.ADVERTISE_FAILED
        }
    }

    override fun stop() = clear()

    private fun end(failure: VenueRadioFailure) {
        if (!isAccepted) return
        clear()
        onEnded?.invoke(failure)
    }

    /** Each step runs even if an earlier one throws, as Android's can while Bluetooth is going off. */
    private fun clear() {
        isAccepted = false
        replaceFailedEngine()
        runCatching { engine.configureOwnEventInfoEnvelopeV2(null) }
        runCatching { engine.stopAdvertise() }
        wasStarted = false
    }

    /**
     * All starts share one engine until one fails. Barnard then skips Android's stopAdvertising, Android
     * keeps the callback of the failed start registered, and it refuses every later start with that callback.
     */
    private fun replaceFailedEngine() {
        if (!wasStarted || engine.getState().isAdvertising) return
        wasStarted = false
        val failed = engine
        // stopAdvertise and dispose also leave the GATT server open after a failure (levarac/barnard#255).
        // While not advertising, leaveEvent closes it and opens no new one. It also forgets the event that
        // this phone joined, so it runs only here, where start has already done that.
        runCatching { failed.leaveEvent() }
        engine = newEngine()
        runCatching { failed.dispose() }
    }

    override fun forwardPermissionResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ): Boolean = engine.onRequestPermissionsResult(requestCode, permissions, grantResults)

    override fun dispose() {
        clear()
        scope.cancel()
        bluetooth.stop()
        runCatching { engine.dispose() }
    }

    private companion object {
        val ADVERTISE_PERMISSIONS =
            setOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
    }
}
