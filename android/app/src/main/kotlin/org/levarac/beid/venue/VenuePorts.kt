package org.levarac.beid.venue

import android.Manifest
import android.app.Activity
import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.levarac.barnard.BarnardEngine
import org.levarac.barnard.BarnardPermissionResult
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
) {
    fun coversSecond(unixSeconds: Long): Boolean = unixSeconds in startAtUnixSeconds until stopAtUnixSeconds
}

internal sealed interface VenueImportOutcome {
    data class Ready(val pack: VenuePack) : VenueImportOutcome
    data object LinkUnreadable : VenueImportOutcome
    data object BundleAddressMissing : VenueImportOutcome
    data object BundleAddressUnsupported : VenueImportOutcome
    data object FetchFailed : VenueImportOutcome
    data object LinkPackMismatch : VenueImportOutcome
    data object VerificationFailed : VenueImportOutcome
    /** [recheckAtUnixSeconds] is the time from which `notStarted` no longer applies. */
    data class NotReady(val reason: String, val recheckAtUnixSeconds: Long? = null) : VenueImportOutcome
}

internal enum class VenueImportStage { GETTING, CHECKING }

/** Presentation progress only; the event named by a link is not a verified pack. */
internal data class VenueImportProgress(val eventIdHex: String, val stage: VenueImportStage)

internal fun interface VenuePackImporter {
    suspend fun import(link: String): VenueImportOutcome

    suspend fun import(link: String, onProgress: (VenueImportProgress) -> Unit): VenueImportOutcome = import(link)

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
    fun nowSeconds(): Long = wallMillis() / 1_000L

    /** Keep this and pass it to [changedSince] later. */
    fun offsetMillis(): Long = wallMillis() - sinceBootMillis()

    fun changedSince(offsetMillis: Long): Boolean = abs(offsetMillis() - offsetMillis) >= CHANGE_MILLIS

    private companion object {
        // Android ignores smaller corrections too before it reports a changed clock.
        const val CHANGE_MILLIS = 1_000L
    }
}

internal interface VenueRadio {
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
    private val engine = BarnardEngine(context.applicationContext)

    override fun setActivity(activity: Activity?) = engine.setActivity(activity)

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

    override fun start(container: ByteArray): Boolean = runCatching {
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
        engine.getState().isAdvertising
    }.getOrDefault(false)

    override fun stop() {
        engine.configureOwnEventInfoEnvelopeV2(null)
        engine.stopAdvertise()
    }

    override fun forwardPermissionResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ): Boolean = engine.onRequestPermissionsResult(requestCode, permissions, grantResults)

    override fun dispose() = engine.dispose()

    private companion object {
        val ADVERTISE_PERMISSIONS =
            setOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
    }
}
