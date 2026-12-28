package org.levarac.beid.venue

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.levarac.parallax.venue.venueRecheckWaitSeconds

/** The last answer in short. The words on the screen come from the state beside it, which says more. */
internal enum class VenueNotice {
    CHECKED,
    LINK_UNREADABLE,
    ADDRESS_MISSING,
    ADDRESS_UNSUPPORTED,
    FETCH_FAILED,
    LINK_PACK_MISMATCH,
    VERIFICATION_FAILED,
    NOT_STARTED,
    EXPIRED,
    NO_CURRENT_PERIOD,
    PERIOD_REJECTED,
    EVENT_UPDATED,
    CLOCK_UNAVAILABLE,
    RECORD_UNAVAILABLE,
    CANNOT_BROADCAST,
    BLUETOOTH_PERMISSION,
    RADIO_FAILED,
    STOPPED,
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
    // Why a broadcast ended or a Start failed. It goes when the operator does something else.
    val radioProblem: VenueRadioProblem? = null,
    // The loaded pack passed its last check and has not been on the air since.
    val isChecked: Boolean = false,
    // Why the last check of the loaded pack did not allow a broadcast, or why there is no loaded pack.
    val refusal: VenueRefusal? = null,
    // Why another link, or the pending pack, did not replace the loaded pack. It says nothing about that one.
    val newPackRefusal: VenueRefusal? = null,
    // Null until the file has been read. Until then nothing is known about a saved pack.
    val savedPack: SavedPackState? = null,
    // Tells whether a refusal is about the saved pack.
    val savedPackLink: String? = null,
)

/** An answer to a check or to a link that is not Ready. */
internal data class VenueRefusal(
    val outcome: VenueImportOutcome,
    /** The link of the pack that was checked. */
    val link: String,
    /** This answer ended a broadcast, and nothing resumes it. */
    val endedBroadcast: Boolean = false,
)

/** [wasBroadcasting] tells a broadcast that was accepted and has now ended from a Start that failed. */
internal data class VenueRadioProblem(val failure: VenueRadioFailure, val wasBroadcasting: Boolean)

/** Keeps input and import failures independent from the active radio request. */
internal class VenueController(
    private val importer: VenuePackImporter,
    private val radio: VenueRadio,
    private val scope: CoroutineScope,
    val clock: VenueClock = VenueClock(),
    private val expiry: VenueExpiryScheduler = VenueExpiryTimer(scope, clock),
    /** Called once, on [fileWork]. Null only in tests that are not about the saved pack. */
    openStore: (() -> VenuePublicArtifactStore)? = null,
    private val fileWork: CoroutineDispatcher = VenuePublicArtifactStore.fileWork,
) {
    private val mutableState =
        MutableStateFlow(VenueUiState(savedPack = SavedPackState.None.takeIf { openStore == null }))
    val state: StateFlow<VenueUiState> = mutableState.asStateFlow()
    private var importJob: Job? = null
    // The link the operator entered while its pack is fetched and checked.
    private var importingLink: String? = null
    // The link whose import a check cut off. It is imported again after the check.
    private var interruptedImport: String? = null
    private var selectedPack: PackSource? = null
    // Where the pack that the active radio request carries came from.
    private var broadcastPack: PackSource? = null
    // What the last check of broadcastPack answered. It decides when the next one is.
    private var lastCheck: VenueImportOutcome = VenueImportOutcome.FetchFailed
    // Nothing may start the radio or plan a check while this is true.
    private var isHidden = false
    // Hiding the screen cut off the first Start. Its return does that Start again.
    private var startIsHeld = false
    // Who gets the operator's answer to the permission request. Null while none is open.
    private var permissionAnswer: ((Boolean) -> Unit)? = null
    private var operation = 0L
    private var disposed = false
    // Touched only on fileWork, which opens it on the first use.
    private val store by lazy { openStore?.invoke() }

    init {
        radio.onEnded = ::broadcastEnded
        if (openStore != null) scope.launch { withContext(fileWork) { store?.let(::SavedPackView) }?.let(::show) }
    }

    fun useLink(link: String) = importLink(link, keptNotice = null)

    /** Shows [keptNotice], when there is one, and its cause during the import and in place of its outcome. */
    private fun importLink(link: String, keptNotice: VenueNotice?) {
        if (disposed) return
        val request = nextOperation()
        val input = link.trim()
        mutableState.value = mutableState.value.copy(
            isImporting = true, isStarting = false, linkEventIdHex = null, message = keptNotice,
            radioProblem = mutableState.value.radioProblem.takeIf { keptNotice != null },
            refusal = mutableState.value.refusal.takeIf { mutableState.value.pack != null }, newPackRefusal = null,
            importStage = VenueImportStage.CHECKING,
        )
        // A check would cut this import off. The next one is planned when the import has ended.
        if (mutableState.value.isInterrupted) expiry.cancel()
        importingLink = input
        importJob = scope.launch {
            val source = PackSource(input)
            var fetched: VenueFetchedBundle? = null
            val result = import(source, request) { fetched = it }
            if (!isCurrent(request)) return@launch
            importingLink = null
            val keepsPack = mutableState.value.run { isBroadcasting || isInterrupted }
            mutableState.value = when (result) {
                is VenueImportOutcome.Ready -> {
                    selectedPack = source
                    val current = mutableState.value
                    current.copy(
                        pack = if (keepsPack) current.pack else result.pack,
                        pendingPack = if (keepsPack) result.pack else null,
                        isImporting = false, message = keptNotice ?: VenueNotice.CHECKED,
                        isChecked = !keepsPack, refusal = current.refusal.takeIf { keepsPack },
                    )
                }
                else -> {
                    val current = mutableState.value
                    val refusal = VenueRefusal(result, input)
                    current.copy(
                        isImporting = false, message = keptNotice ?: result.notice(),
                        refusal = if (current.pack == null) refusal else current.refusal,
                        newPackRefusal = refusal.takeIf { current.pack != null },
                    )
                }
            }
            if (mutableState.value.isInterrupted) planNextCheck()
            fetched?.let { save(input, it, result, keepsPack) }
        }
    }

    /**
     * Checks the saved pack again and loads it like one from a link, without a download and without the
     * radio. If it does not pass, nothing is loaded, also not a pack that was before.
     *
     * Does nothing while an import, a Start or a broadcast is under way, also an interrupted one or a
     * Start that waits for the screen: it would end them.
     */
    fun checkSavedPack() {
        val current = mutableState.value
        val isOnAir = current.isBroadcasting || current.isInterrupted
        if (disposed || current.isImporting || current.isStarting || startIsHeld || isOnAir) return
        val request = nextOperation()
        mutableState.value = current.copy(
            isImporting = true, linkEventIdHex = null, message = null, radioProblem = null,
            refusal = null, newPackRefusal = null, importStage = VenueImportStage.CHECKING,
        )
        importJob = scope.launch {
            // Asked in the file's queue, so a pack that is still being saved comes first.
            val record = withContext(fileWork) { store?.record }
            if (!isCurrent(request)) return@launch
            if (record == null) {
                mutableState.value = mutableState.value.copy(isImporting = false)
                return@launch
            }
            val source = PackSource(record.link, record.bundleBytes)
            val result = import(source, request)
            if (!isCurrent(request)) return@launch
            val pack = (result as? VenueImportOutcome.Ready)?.pack
            selectedPack = source.takeIf { pack != null }
            mutableState.value = mutableState.value.copy(
                pack = pack, isImporting = false, message = result.notice(), isChecked = pack != null,
                refusal = if (pack == null) VenueRefusal(result, record.link) else null,
            )
        }
    }

    fun start() {
        if (disposed || mutableState.value.isImporting || mutableState.value.isStarting) return
        val source = selectedPack ?: return
        if (mutableState.value.isInterrupted) {
            // Without a pending pack this asks for what the next check would do, so it is that check.
            if (mutableState.value.pendingPack == null) return checkAgain()
            expiry.cancel()
        }
        val request = nextOperation()
        mutableState.value = mutableState.value.copy(
            isImporting = true, isStarting = true, message = null, radioProblem = null, newPackRefusal = null,
            // With a pending pack this is still why the other one is interrupted.
            refusal = mutableState.value.refusal.takeIf { mutableState.value.pendingPack != null },
        )
        importJob = scope.launch {
            // Use precisely the same import verification again: a previously checked lease can expire.
            val result = import(source, request)
            if (!isCurrent(request)) return@launch
            mutableState.value = mutableState.value.copy(isImporting = false)
            if (result !is VenueImportOutcome.Ready) {
                val current = mutableState.value
                // A rejected re-import is never promoted: drop the pending pack and
                // select the source of the pack that is on the radio, or was until its stop time, again.
                if (current.pendingPack != null) selectedPack = broadcastPack
                val refusal = VenueRefusal(result, source.link)
                mutableState.value = current.copy(
                    pendingPack = null, isStarting = false, message = result.notice(), isChecked = false,
                    refusal = if (current.pendingPack == null) refusal else current.refusal,
                    newPackRefusal = refusal.takeIf { current.pendingPack != null },
                )
                if (current.isInterrupted) planNextCheck()
                return@launch
            }
            requestPermission { granted ->
                if (!isCurrent(request) || !mutableState.value.isStarting) return@requestPermission
                when {
                    !granted -> mutableState.value = mutableState.value.copy(
                        isStarting = false, isInterrupted = false, message = VenueNotice.BLUETOOTH_PERMISSION, isChecked = false,
                        // A broadcast that is still on the air has not ended.
                        radioProblem = VenueRadioProblem(
                            VenueRadioFailure.PERMISSION_DENIED, wasBroadcasting = mutableState.value.isInterrupted,
                        ),
                    )
                    // The clock was changed, or the time passed, since the check.
                    !result.pack.coversSecond(clock.nowSeconds()) -> {
                        broadcastPack = source
                        mutableState.value = mutableState.value.copy(pack = result.pack, pendingPack = null)
                        interruptAndCheck()
                    }
                    radio.start(result.pack.container) -> {
                        broadcastPack = source
                        broadcasting(result.pack, pendingPack = null)
                    }
                    else -> {
                        // A failed Refresh can leave the earlier request advertising
                        // with its container cleared; stop it so the radio matches the screen.
                        expiry.cancel()
                        radio.stop()
                        val wasBroadcasting = mutableState.value.run { isBroadcasting || isInterrupted }
                        mutableState.value = stoppedState(
                            VenueNotice.RADIO_FAILED, VenueRadioProblem(radio.startFailure, wasBroadcasting),
                        )
                    }
                }
            }
        }
    }

    private fun broadcasting(pack: VenuePack, pendingPack: VenuePack?) {
        mutableState.value = mutableState.value.copy(
            pack = pack, pendingPack = pendingPack, isStarting = false,
            isBroadcasting = true, isInterrupted = false, message = null, isChecked = false, refusal = null,
        )
        // Last, because a stop time that has already come runs the task inside this call.
        expiry.schedule(pack.stopAtUnixSeconds, ::interruptAndCheck)
    }

    /**
     * The radio reports that a broadcast ended without Stop, and has cleared itself. It ends like one
     * whose Refresh failed at the radio, and only the operator starts the next one.
     */
    private fun broadcastEnded(failure: VenueRadioFailure) {
        if (disposed || !mutableState.value.isBroadcasting) return
        val link = importingLink
        nextOperation()
        expiry.cancel()
        mutableState.value =
            stoppedState(VenueNotice.RADIO_FAILED, VenueRadioProblem(failure, wasBroadcasting = true))
        // As after a check that fails at the radio: the other link is imported again and the notice stays.
        link?.let { importLink(it, keptNotice = VenueNotice.RADIO_FAILED) }
    }

    /** Stops first, whatever else is under way, and only then asks for a pack that is valid now. */
    private fun interruptAndCheck() {
        radio.stop()
        mutableState.value = mutableState.value.copy(isBroadcasting = false, isInterrupted = true, isChecked = false)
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
        val link = broadcastPack?.link ?: return
        val pack = mutableState.value.pack ?: return
        val request = cutOffForACheck()
        expiry.cancel()
        val offset = clock.offsetMillis()
        // Another link can cut this check off. It then got no answer, like a fetch that failed.
        lastCheck = VenueImportOutcome.FetchFailed
        // The screen's link event belongs to the link the operator chose last, so it stays.
        mutableState.value = mutableState.value.copy(
            isImporting = true, isStarting = true, message = periodNotice(), radioProblem = null,
            importStage = VenueImportStage.CHECKING,
        )
        importJob = scope.launch {
            val result = importer.recheck(link, pack)
            if (!isCurrent(request)) return@launch
            if (clock.changedSince(offset)) return@launch dropAnswer(isRepeated)
            mutableState.value = mutableState.value.copy(isImporting = false)
            if (result !is VenueImportOutcome.Ready) {
                lastCheck = result
                mutableState.value = mutableState.value.copy(
                    message = periodNotice() ?: result.notice(), refusal = VenueRefusal(result, link),
                )
                planNextCheck()
                interruptedImport?.let(::useLink)
                return@launch
            }
            requestPermission { granted ->
                if (!isCurrent(request) || !mutableState.value.isStarting) return@requestPermission
                when {
                    !granted -> endChecks(VenueNotice.BLUETOOTH_PERMISSION, VenueRadioFailure.PERMISSION_DENIED)
                    clock.changedSince(offset) || !result.pack.coversSecond(clock.nowSeconds()) ->
                        return@requestPermission dropAnswer(isRepeated)
                    radio.start(result.pack.container) ->
                        broadcasting(result.pack, pendingPack = mutableState.value.pendingPack)
                    else -> {
                        radio.stop()
                        endChecks(VenueNotice.RADIO_FAILED, radio.startFailure)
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
            refusal = broadcastPack?.let { VenueRefusal(VenueImportOutcome.VerificationFailed(null), it.link) },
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

    private fun endChecks(message: VenueNotice?, failure: VenueRadioFailure? = null) {
        expiry.cancel()
        // Without an answer the checks end only because the event is over.
        val reason = if (lastCheck.blockCode() == "registryUnavailable") VenueImportOutcome.NotReady("expired") else lastCheck
        mutableState.value = mutableState.value.copy(
            isStarting = false, isInterrupted = false, message = message,
            radioProblem = failure?.let { VenueRadioProblem(it, wasBroadcasting = true) },
            refusal = broadcastPack?.takeIf { failure == null }?.let { VenueRefusal(reason, it.link, endedBroadcast = true) },
        )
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

    private fun stoppedState(message: VenueNotice, problem: VenueRadioProblem? = null): VenueUiState {
        val current = mutableState.value
        // Only a verified import sets pendingPack and selectedPack. Once stopped,
        // show that selection as ready for the next start's verification and radio request.
        val readyPack = current.pendingPack ?: current.pack
        return current.copy(
            pack = readyPack, pendingPack = null, linkEventIdHex = readyPack?.eventIdHex,
            isImporting = false, isStarting = false, isBroadcasting = false, isInterrupted = false,
            message = message, radioProblem = problem, isChecked = false, refusal = null,
            // Stop also clears the link, and then there is nothing left to explain.
            newPackRefusal = current.newPackRefusal.takeIf { problem != null },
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

    private suspend fun import(
        source: PackSource,
        request: Long,
        onFetched: (VenueFetchedBundle) -> Unit = {},
    ): VenueImportOutcome {
        val onProgress = { progress: VenueImportProgress ->
            if (isCurrent(request)) {
                mutableState.value = mutableState.value.copy(
                    linkEventIdHex = progress.eventIdHex, importStage = progress.stage,
                )
                progress.fetched?.let(onFetched)
            }
        }
        return if (source.savedBundle == null) {
            importer.import(source.link, onProgress)
        } else {
            importer.importSaved(source.link, source.savedBundle, onProgress)
        }
    }

    /**
     * Keeps [bundle] on this device if [result] allows it. During a broadcast, also an interrupted one,
     * only a pack that became the pending one may replace the saved copy of the pack on the air.
     *
     * Once begun it is completed, also after Stop, a newer link or the end of the screen.
     */
    private suspend fun save(link: String, bundle: VenueFetchedBundle, result: VenueImportOutcome, isOnAir: Boolean) {
        val rule = if (isOnAir && result !is VenueImportOutcome.Ready) VenueSaveRule.NEVER else result.saveRule()
        if (rule == VenueSaveRule.NEVER) return
        val record = VenuePublicArtifactRecord(bundle.bytes, link, bundle.host, clock.nowMillis())
        withContext(NonCancellable) {
            withContext(fileWork) {
                // One step in the file's queue: nothing is known about the file before it has been read.
                if (rule == VenueSaveRule.ALWAYS) store?.store(record) else store?.storeIfNone(record)
                store?.let(::SavedPackView)
            }?.let(::show)
        }
    }

    private class SavedPackView(store: VenuePublicArtifactStore) {
        val savedPack = store.savedPack
        val link = store.record?.link
    }

    private fun show(saved: SavedPackView) {
        if (!disposed) mutableState.value = mutableState.value.copy(savedPack = saved.savedPack, savedPackLink = saved.link)
    }

    /**
     * A link and, for a pack that came from storage, its [savedBundle]. Every Start checks the pack again:
     * a saved one from these bytes, because the link names the digest of its pack and a download could
     * not bring another one, and the pack's server may be out of reach. A pasted link is downloaded again.
     */
    private class PackSource(val link: String, val savedBundle: ByteArray? = null)
}

/** What happens to a fetched pack after its check. */
internal enum class VenueSaveRule { ALWAYS, IF_NONE_IS_SAVED, NEVER }

/**
 * A pack that passed its check replaces the saved one, also when its event has not started yet. A refused
 * one never does, so one bad link cannot cost the operator a good pack. A check that did not finish says
 * nothing about the pack, so it is kept only where it replaces nothing.
 */
internal fun VenueImportOutcome.saveRule(): VenueSaveRule = when (this) {
    is VenueImportOutcome.Ready -> VenueSaveRule.ALWAYS
    is VenueImportOutcome.NotReady -> when (reason) {
        "notStarted" -> VenueSaveRule.ALWAYS
        // Shared gives noCurrentEnvelope only from the last complete ENIN on, when no time is left.
        "expired", "noCurrentEnvelope", "envelopeRejected", "staleDefinition" -> VenueSaveRule.NEVER
        // clockUnavailable, registryUnavailable and what this version does not know.
        else -> VenueSaveRule.IF_NONE_IS_SAVED
    }
    is VenueImportOutcome.VerificationFailed -> when (failure) {
        VenueImportFailure.REGISTRY_UNAVAILABLE, null -> VenueSaveRule.IF_NONE_IS_SAVED
        VenueImportFailure.MALFORMED_OR_OUT_OF_BOUNDS,
        VenueImportFailure.HANDOFF_MISMATCH,
        VenueImportFailure.UNSUPPORTED_DEPLOYMENT,
        VenueImportFailure.REGISTRY_SOURCE_MISMATCH,
        VenueImportFailure.ANCHORED_RECORD_MISSING,
        VenueImportFailure.DEFINITION_REJECTED,
        VenueImportFailure.GATED_EVENT_UNSUPPORTED,
        -> VenueSaveRule.NEVER
    }
    VenueImportOutcome.LinkPackMismatch,
    // Nothing was downloaded.
    VenueImportOutcome.LinkUnreadable,
    VenueImportOutcome.BundleAddressMissing,
    VenueImportOutcome.BundleAddressUnsupported,
    VenueImportOutcome.FetchFailed,
    -> VenueSaveRule.NEVER
}

/**
 * The code that shared uses for this answer to a check, or null when it has none. The importer reports
 * a registry that it could not read as VerificationFailed, and a pack that it could not fetch says as
 * little, so both count as no answer.
 */
private fun VenueImportOutcome.blockCode(): String? = when (this) {
    VenueImportOutcome.FetchFailed, is VenueImportOutcome.VerificationFailed -> "registryUnavailable"
    is VenueImportOutcome.NotReady -> reason
    else -> null
}

private fun VenueImportOutcome.notice(): VenueNotice = when (this) {
    VenueImportOutcome.LinkUnreadable -> VenueNotice.LINK_UNREADABLE
    VenueImportOutcome.BundleAddressMissing -> VenueNotice.ADDRESS_MISSING
    VenueImportOutcome.BundleAddressUnsupported -> VenueNotice.ADDRESS_UNSUPPORTED
    VenueImportOutcome.FetchFailed -> VenueNotice.FETCH_FAILED
    VenueImportOutcome.LinkPackMismatch -> VenueNotice.LINK_PACK_MISMATCH
    is VenueImportOutcome.VerificationFailed -> VenueNotice.VERIFICATION_FAILED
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
