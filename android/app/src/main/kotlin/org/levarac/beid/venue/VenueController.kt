package org.levarac.beid.venue

import androidx.annotation.StringRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.levarac.beid.R
import org.levarac.parallax.venue.venueRecheckWaitSeconds

internal enum class VenueNotice(@get:StringRes val text: Int) {
    CHECKED(R.string.venue_checked),
    LINK_UNREADABLE(R.string.venue_link_unreadable),
    ADDRESS_MISSING(R.string.venue_address_missing),
    ADDRESS_UNSUPPORTED(R.string.venue_address_unsupported),
    FETCH_FAILED(R.string.venue_fetch_failed),
    LINK_PACK_MISMATCH(R.string.venue_link_pack_mismatch),
    VERIFICATION_FAILED(R.string.venue_verification_failed),
    NOT_STARTED(R.string.venue_not_started),
    EXPIRED(R.string.venue_expired),
    NO_CURRENT_PERIOD(R.string.venue_no_current_period),
    PERIOD_REJECTED(R.string.venue_period_rejected),
    EVENT_UPDATED(R.string.venue_event_updated),
    CLOCK_UNAVAILABLE(R.string.venue_clock_unavailable),
    RECORD_UNAVAILABLE(R.string.venue_record_unavailable),
    CANNOT_BROADCAST(R.string.venue_cannot_broadcast),
    BLUETOOTH_PERMISSION(R.string.venue_bluetooth_permission),
    RADIO_FAILED(R.string.venue_radio_failed),
    STOPPED(R.string.venue_stopped),
}

internal data class VenueUiState(
    // While a radio request is active, this remains the pack installed in that request.
    val pack: VenuePack? = null,
    val pendingPack: VenuePack? = null,
    val linkEventIdHex: String? = null,
    val importStage: VenueImportStage = VenueImportStage.CHECKING,
    val isImporting: Boolean = false,
    val isStarting: Boolean = false,
    // Means Barnard accepted a request, not confirmation that it is on air.
    val isBroadcasting: Boolean = false,
    // The broadcast stopped at its pack's stop time, or because the system clock was changed or the
    // screen was hidden, and the controller resumes it by itself: a check runs, the next one is
    // planned, or the screen's return starts one.
    val isInterrupted: Boolean = false,
    val message: VenueNotice? = null,
)

/** Keeps input and import failures independent from the active radio request. */
internal class VenueController(
    private val importer: VenuePackImporter,
    private val radio: VenueRadio,
    private val scope: CoroutineScope,
    private val clock: VenueClock = VenueClock(),
    private val expiry: VenueExpiryScheduler = VenueExpiryTimer(scope, clock),
) {
    private val mutableState = MutableStateFlow(VenueUiState())
    val state: StateFlow<VenueUiState> = mutableState.asStateFlow()
    private var importJob: Job? = null
    // The link the operator entered while its pack is fetched and checked.
    private var importingLink: String? = null
    // The link whose import a check cut off. It is imported again after the check.
    private var interruptedImport: String? = null
    private var selectedLink: String? = null
    // The link whose pack the active radio request carries.
    private var broadcastLink: String? = null
    // What the last check of broadcastLink answered. It decides when the next one is.
    private var lastCheck: VenueImportOutcome = VenueImportOutcome.FetchFailed
    // Nothing may start the radio or plan a check while this is true.
    private var isHidden = false
    // Hiding the screen cut off the first Start. Its return does that Start again.
    private var startIsHeld = false
    // Who gets the operator's answer to the permission request. Null while none is open.
    private var permissionAnswer: ((Boolean) -> Unit)? = null
    private var operation = 0L
    private var disposed = false

    fun useLink(link: String) = importLink(link, keptNotice = null)

    /** Shows [keptNotice], when there is one, during the import and in place of its outcome. */
    private fun importLink(link: String, keptNotice: VenueNotice?) {
        if (disposed) return
        val request = nextOperation()
        val input = link.trim()
        mutableState.value = mutableState.value.copy(
            isImporting = true, isStarting = false, linkEventIdHex = null, message = keptNotice,
            importStage = VenueImportStage.CHECKING,
        )
        // A check would cut this import off. The next one is planned when the import has ended.
        if (mutableState.value.isInterrupted) expiry.cancel()
        importingLink = input
        importJob = scope.launch {
            val result = import(input, request)
            if (!isCurrent(request)) return@launch
            importingLink = null
            mutableState.value = when (result) {
                is VenueImportOutcome.Ready -> {
                    selectedLink = input
                    val current = mutableState.value
                    val keepsPack = current.isBroadcasting || current.isInterrupted
                    current.copy(
                        pack = if (keepsPack) current.pack else result.pack,
                        pendingPack = if (keepsPack) result.pack else null,
                        isImporting = false, message = keptNotice ?: VenueNotice.CHECKED,
                    )
                }
                else -> mutableState.value.copy(isImporting = false, message = keptNotice ?: result.notice())
            }
            if (mutableState.value.isInterrupted) planNextCheck()
        }
    }

    fun start() {
        if (disposed || mutableState.value.isImporting || mutableState.value.isStarting) return
        val link = selectedLink ?: return
        if (mutableState.value.isInterrupted) {
            // Without a pending pack this asks for what the next check would do, so it is that check.
            if (mutableState.value.pendingPack == null) return checkAgain()
            expiry.cancel()
        }
        val request = nextOperation()
        mutableState.value = mutableState.value.copy(isImporting = true, isStarting = true, message = null)
        importJob = scope.launch {
            // Use precisely the same import verification again: a previously checked lease can expire.
            val result = import(link, request)
            if (!isCurrent(request)) return@launch
            mutableState.value = mutableState.value.copy(isImporting = false)
            if (result !is VenueImportOutcome.Ready) {
                val current = mutableState.value
                // A rejected re-import is never promoted: drop the pending pack and
                // select the link of the pack that is on the radio, or was until its stop time, again.
                if (current.pendingPack != null) selectedLink = broadcastLink
                mutableState.value = current.copy(pendingPack = null, isStarting = false, message = result.notice())
                if (current.isInterrupted) planNextCheck()
                return@launch
            }
            requestPermission { granted ->
                if (!isCurrent(request) || !mutableState.value.isStarting) return@requestPermission
                when {
                    !granted -> mutableState.value = mutableState.value.copy(
                        isStarting = false, isInterrupted = false, message = VenueNotice.BLUETOOTH_PERMISSION,
                    )
                    // The clock was changed, or the time passed, since the check.
                    !result.pack.coversSecond(clock.nowSeconds()) -> {
                        broadcastLink = link
                        mutableState.value = mutableState.value.copy(pack = result.pack, pendingPack = null)
                        interruptAndCheck()
                    }
                    radio.start(result.pack.container) -> {
                        broadcastLink = link
                        broadcasting(result.pack, pendingPack = null)
                    }
                    else -> {
                        // A failed Refresh can leave the earlier request advertising
                        // with its container cleared; stop it so the radio matches the screen.
                        expiry.cancel()
                        radio.stop()
                        mutableState.value = stoppedState(VenueNotice.RADIO_FAILED)
                    }
                }
            }
        }
    }

    private fun broadcasting(pack: VenuePack, pendingPack: VenuePack?) {
        mutableState.value = mutableState.value.copy(
            pack = pack, pendingPack = pendingPack, isStarting = false,
            isBroadcasting = true, isInterrupted = false, message = null,
        )
        // Last, because a stop time that has already come runs the task inside this call.
        expiry.schedule(pack.stopAtUnixSeconds, ::interruptAndCheck)
    }

    /** Stops first, whatever else is under way, and only then asks for a pack that is valid now. */
    private fun interruptAndCheck() {
        radio.stop()
        mutableState.value = mutableState.value.copy(isBroadcasting = false, isInterrupted = true)
        checkAgain()
    }

    /**
     * Decides from the pack that was broadcasting, without downloading it, and resumes only if it is
     * valid now. A pending pack stays pending: only the operator's Start puts it on the radio.
     *
     * An answer for another time than now is not used. The check is then repeated once at once, and
     * after that it counts as one that got no answer.
     */
    private fun checkAgain(isRepeated: Boolean = false) {
        val link = broadcastLink ?: return
        val pack = mutableState.value.pack ?: return
        val request = cutOffForACheck()
        expiry.cancel()
        val offset = clock.offsetMillis()
        // Another link can cut this check off. It then got no answer, like a fetch that failed.
        lastCheck = VenueImportOutcome.FetchFailed
        // The screen's link event belongs to the link the operator chose last, so it stays.
        mutableState.value = mutableState.value.copy(
            isImporting = true, isStarting = true, message = periodNotice(),
            importStage = VenueImportStage.CHECKING,
        )
        importJob = scope.launch {
            val result = importer.recheck(link, pack)
            if (!isCurrent(request)) return@launch
            if (clock.changedSince(offset)) return@launch dropAnswer(isRepeated)
            mutableState.value = mutableState.value.copy(isImporting = false)
            if (result !is VenueImportOutcome.Ready) {
                lastCheck = result
                mutableState.value = mutableState.value.copy(message = periodNotice() ?: result.notice())
                planNextCheck()
                interruptedImport?.let(::useLink)
                return@launch
            }
            requestPermission { granted ->
                if (!isCurrent(request) || !mutableState.value.isStarting) return@requestPermission
                when {
                    !granted -> endChecks(VenueNotice.BLUETOOTH_PERMISSION)
                    clock.changedSince(offset) || !result.pack.coversSecond(clock.nowSeconds()) ->
                        return@requestPermission dropAnswer(isRepeated)
                    radio.start(result.pack.container) ->
                        broadcasting(result.pack, pendingPack = mutableState.value.pendingPack)
                    else -> {
                        radio.stop()
                        endChecks(VenueNotice.RADIO_FAILED)
                    }
                }
                // A missing permission or a failed radio would stop the other link's pack too.
                val deviceNotice = mutableState.value.message.takeIf { it != VenueNotice.EXPIRED }
                interruptedImport?.let { importLink(it, keptNotice = deviceNotice) }
            }
        }
    }

    private fun dropAnswer(isRepeated: Boolean) {
        if (!isRepeated) return checkAgain(isRepeated = true)
        mutableState.value = mutableState.value.copy(
            isImporting = false, message = periodNotice() ?: VenueNotice.RECORD_UNAVAILABLE,
        )
        planNextCheck()
        interruptedImport?.let(::useLink)
    }

    /** A broadcast can also stop inside its pack's period, and then this has nothing to say. */
    private fun periodNotice(): VenueNotice? =
        VenueNotice.EXPIRED.takeUnless { mutableState.value.pack?.coversSecond(clock.nowSeconds()) == true }

    /** Plans one check, or ends the checks. [venueRecheckWaitSeconds] decides which, and when it is. */
    private fun planNextCheck() {
        // shown() starts one at once.
        if (isHidden) return
        val now = clock.nowSeconds()
        val wait = venueRecheckWaitSeconds(
            blockCode = lastCheck.blockCode(),
            recheckAtUnixSeconds = (lastCheck as? VenueImportOutcome.NotReady)?.recheckAtUnixSeconds,
            // Stop and a refusal both end the interruption, and only an interrupted broadcast gets here.
            broadcastWasStarted = true,
            packWasRefused = false,
            // The event still runs in the second that validUntil names.
            endsAtUnixSeconds = mutableState.value.pack?.let { it.validUntilUnixSeconds + 1 },
            nowUnixSeconds = now,
        ) ?: return endChecks(mutableState.value.message)
        mutableState.value = mutableState.value.copy(isStarting = false)
        expiry.schedule(now + wait) { checkAgain() }
    }

    private fun endChecks(message: VenueNotice?) {
        expiry.cancel()
        mutableState.value = mutableState.value.copy(isStarting = false, isInterrupted = false, message = message)
    }

    /**
     * Stops the radio, because Android can hold the app back while its screen is hidden, and with it
     * the timer that ends the broadcast. Loading a link goes on: it never starts the radio.
     */
    fun hidden() {
        if (disposed || isHidden) return
        isHidden = true
        val current = mutableState.value
        val wasOnAir = current.isBroadcasting || current.isInterrupted
        if (!wasOnAir && !current.isStarting) return
        radio.stop()
        expiry.cancel()
        // A Start or a check under way could still start the radio.
        if (current.isStarting) cutOffForACheck()
        startIsHeld = !wasOnAir
        mutableState.value = current.copy(
            isImporting = current.isImporting && !current.isStarting, isStarting = false,
            isBroadcasting = false, isInterrupted = wasOnAir,
        )
    }

    /** Checks at once what [hidden] stopped. After Stop, or before any Start, there is nothing to check. */
    fun shown() {
        if (disposed || !isHidden) return
        isHidden = false
        if (mutableState.value.isInterrupted) checkAgain() else if (startIsHeld) start()
    }

    fun stop() {
        if (disposed) return
        nextOperation()
        expiry.cancel()
        radio.stop()
        mutableState.value = stoppedState(VenueNotice.STOPPED)
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        nextOperation()
        expiry.cancel()
        radio.stop()
        radio.dispose()
        mutableState.value = stoppedState(VenueNotice.STOPPED)
    }

    private fun stoppedState(message: VenueNotice): VenueUiState {
        val current = mutableState.value
        // Only a verified import sets pendingPack and selectedLink. Once stopped,
        // show that selection as ready for the next start's verification and radio request.
        val readyPack = current.pendingPack ?: current.pack
        return current.copy(
            pack = readyPack, pendingPack = null, linkEventIdHex = readyPack?.eventIdHex,
            isImporting = false, isStarting = false, isBroadcasting = false, isInterrupted = false,
            message = message,
        )
    }

    private fun nextOperation(): Long {
        operation++
        importJob?.cancel()
        importingLink = null
        interruptedImport = null
        startIsHeld = false
        return operation
    }

    /** Like [nextOperation], but remembers the link whose import this cuts off. */
    private fun cutOffForACheck(): Long {
        val link = importingLink ?: interruptedImport
        return nextOperation().also { interruptedImport = link }
    }

    /**
     * Barnard refuses a second request while the operator has not answered the first, so a later
     * Start or check only takes over the answer.
     */
    private fun requestPermission(completion: (Boolean) -> Unit) {
        val isAsked = permissionAnswer != null
        permissionAnswer = completion
        if (isAsked) return
        radio.requestPermission { granted ->
            val answer = permissionAnswer
            permissionAnswer = null
            answer?.invoke(granted)
        }
    }

    private fun isCurrent(request: Long): Boolean = !disposed && operation == request

    private suspend fun import(link: String, request: Long): VenueImportOutcome = importer.import(link) { progress ->
        if (isCurrent(request)) mutableState.value = mutableState.value.copy(
            linkEventIdHex = progress.eventIdHex, importStage = progress.stage,
        )
    }
}

/**
 * The code that shared uses for this answer to a check, or null when it has none. The importer reports
 * a registry that it could not read as VerificationFailed, and a pack that it could not fetch says as
 * little, so both count as no answer.
 */
private fun VenueImportOutcome.blockCode(): String? = when (this) {
    VenueImportOutcome.FetchFailed, VenueImportOutcome.VerificationFailed -> "registryUnavailable"
    is VenueImportOutcome.NotReady -> reason
    else -> null
}

private fun VenueImportOutcome.notice(): VenueNotice = when (this) {
    VenueImportOutcome.LinkUnreadable -> VenueNotice.LINK_UNREADABLE
    VenueImportOutcome.BundleAddressMissing -> VenueNotice.ADDRESS_MISSING
    VenueImportOutcome.BundleAddressUnsupported -> VenueNotice.ADDRESS_UNSUPPORTED
    VenueImportOutcome.FetchFailed -> VenueNotice.FETCH_FAILED
    VenueImportOutcome.LinkPackMismatch -> VenueNotice.LINK_PACK_MISMATCH
    VenueImportOutcome.VerificationFailed -> VenueNotice.VERIFICATION_FAILED
    is VenueImportOutcome.NotReady -> when (reason) {
        "notStarted" -> VenueNotice.NOT_STARTED
        "expired" -> VenueNotice.EXPIRED
        "noCurrentEnvelope" -> VenueNotice.NO_CURRENT_PERIOD
        "envelopeRejected" -> VenueNotice.PERIOD_REJECTED
        "staleDefinition" -> VenueNotice.EVENT_UPDATED
        "clockUnavailable" -> VenueNotice.CLOCK_UNAVAILABLE
        "registryUnavailable" -> VenueNotice.RECORD_UNAVAILABLE
        else -> VenueNotice.CANNOT_BROADCAST
    }
    is VenueImportOutcome.Ready -> VenueNotice.CHECKED
}
