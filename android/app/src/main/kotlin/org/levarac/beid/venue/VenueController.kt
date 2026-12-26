package org.levarac.beid.venue

import java.net.URL
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class VenueUiState(
    val status: VenueServingStatus = VenueServingStatus.Idle,
    /** Null until the store has been read. Until then nothing is known about a saved pack. */
    val savedPack: SavedPackState? = null,
    val linkFailure: VenueLinkFailure? = null,
    /** Start was pressed, and the radio has neither accepted nor refused yet. */
    val isStarting: Boolean = false,
    /** The radio ended a broadcast that it had accepted. A start that failed is not this. */
    val wasInterrupted: Boolean = false,
) {
    val isServing: Boolean get() = status is VenueServingStatus.Serving

    val isChecking: Boolean
        get() = when (status) {
            VenueServingStatus.Acquiring, VenueServingStatus.Importing, VenueServingStatus.Evaluating -> true
            else -> false
        }
}

/**
 * Takes a pack from a link or from storage to a permit, and a permit to the radio. Only
 * [start] reaches the radio. Runs on the main thread, except for the work on the file.
 */
internal class VenueController(
    private val importer: VenuePackImporter,
    private val radio: VenueRadio,
    private val scope: CoroutineScope,
    /** Called once, on [fileWork]. */
    openStore: () -> VenuePublicArtifactStore,
    private val fileWork: CoroutineDispatcher = VenuePublicArtifactStore.fileWork,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val mutableState = MutableStateFlow(VenueUiState())
    val state: StateFlow<VenueUiState> = mutableState.asStateFlow()
    private val store by lazy(openStore)
    private var imported: VenueImportedPack? = null
    private var job: Job? = null
    private var operation = 0L
    private var disposed = false

    init {
        radio.onUpdate = ::handleRadioUpdate
        scope.launch { showSavedPack(withContext(fileWork) { store.savedPack }) }
    }

    /** A link that cannot be used changes only what is said about the link. Any other one replaces the pack. */
    fun useLink(link: String) {
        if (disposed) return
        val reading = importer.readLink(link.trim())
        mutableState.value = mutableState.value.copy(linkFailure = (reading as? VenueLinkReading.Refused)?.failure)
        if (reading !is VenueLinkReading.Readable) return
        val request = select(VenueServingStatus.Acquiring)
        job = scope.launch {
            val bundleBytes = importer.fetchBundle(reading.bundleUrl)
            if (!isCurrent(request)) return@launch
            if (bundleBytes == null) {
                show(VenueServingStatus.AcquisitionFailed)
                return@launch
            }
            val result = importAndEvaluate(bundleBytes, reading.handoffBytes, request) ?: return@launch
            // Saved whatever the result is: a later check can pass, for example once the event has started.
            save(
                VenuePublicArtifactRecord(
                    bundleBytes = bundleBytes,
                    handoffBytes = reading.handoffBytes,
                    // The host sent only the bundle. The handoff came with the link.
                    sourceDescription = URL(reading.bundleUrl).host,
                    storedAtEpochMillis = nowMillis(),
                    refreshSource = VenueRefreshSource(reading.bundleUrl, reading.handoffBytes),
                ),
            )
            if (isCurrent(request)) show(result)
        }
    }

    /** Checks the saved bytes like new ones. Does nothing during a broadcast, which it would end. */
    fun checkSavedPack() {
        if (disposed || mutableState.value.isServing || mutableState.value.isStarting) return
        mutableState.value = mutableState.value.copy(linkFailure = null)
        val request = select(VenueServingStatus.Importing)
        job = scope.launch {
            val record = withContext(fileWork) { store.record }
            if (!isCurrent(request)) return@launch
            val result = if (record == null) {
                VenueServingStatus.Idle
            } else {
                importAndEvaluate(record.bundleBytes, record.handoffBytes, request) ?: return@launch
            }
            show(result)
        }
    }

    /** Broadcasts the checked permit. If its time has passed, the pack is evaluated again first. */
    fun start() {
        val permit = (mutableState.value.status as? VenueServingStatus.Ready)?.permit ?: return
        val pack = imported ?: return
        if (disposed || mutableState.value.isStarting) return
        val request = nextOperation()
        mutableState.value = mutableState.value.copy(isStarting = true)
        radio.requestPermission { granted ->
            when {
                !isCurrent(request) -> Unit
                !granted -> show(VenueServingStatus.RadioRefused(VenueRadioFailure.PERMISSION_DENIED))
                // The dialog can stay open for long, so the time is read after it.
                permit.covers(nowSeconds()) -> broadcast(permit)
                else -> job = scope.launch {
                    val result = evaluate(pack, request) ?: return@launch
                    if (result is VenueServingStatus.Ready) broadcast(result.permit) else show(result)
                }
            }
        }
    }

    /** Back to the saved pack, which has to be checked again before the next start. */
    fun stop() {
        if (disposed) return
        mutableState.value = mutableState.value.copy(linkFailure = null)
        select(VenueServingStatus.Idle)
    }

    fun dispose() {
        if (disposed) return
        stop()
        disposed = true
        radio.dispose()
    }

    /** Null if a newer request took over. */
    private suspend fun importAndEvaluate(
        bundleBytes: ByteArray,
        handoffBytes: ByteArray,
        request: Long,
    ): VenueServingStatus? {
        progress(VenueServingStatus.Importing)
        val result = importer.importBundle(bundleBytes, handoffBytes)
        if (!isCurrent(request)) return null
        return when (result) {
            is VenueImportResult.Rejected -> VenueServingStatus.ImportRejected(result.failure)
            is VenueImportResult.Imported -> {
                imported = result.pack
                evaluate(result.pack, request)
            }
        }
    }

    /** Asks a second time if the permit ran out while it was being decided. Null if a newer request took over. */
    private suspend fun evaluate(pack: VenueImportedPack, request: Long): VenueServingStatus? {
        repeat(2) {
            progress(VenueServingStatus.Evaluating)
            val decision = importer.evaluate(pack, nowSeconds())
            if (!isCurrent(request)) return null
            when (decision) {
                is VenueServingDecision.Blocked -> return VenueServingStatus.Blocked(decision)
                is VenueServingDecision.Permitted ->
                    if (decision.permit.covers(nowSeconds())) return VenueServingStatus.Ready(decision.permit)
            }
        }
        return VenueServingStatus.Blocked(VenueServingDecision.Blocked(VenueServingBlock.EXPIRED))
    }

    /** If the radio refuses, [handleRadioUpdate] gets the cause and ends the start. */
    private fun broadcast(permit: VenueServePermit) {
        if (radio.start(permit.container)) show(VenueServingStatus.Serving(permit))
    }

    private fun handleRadioUpdate(update: VenueRadioUpdate) {
        val current = mutableState.value
        if (disposed || !(current.isServing || current.isStarting)) return
        when (update) {
            VenueRadioUpdate.WaitingForBluetooth, VenueRadioUpdate.AdvertisingRequested -> Unit
            VenueRadioUpdate.Stopped -> select(VenueServingStatus.Idle)
            is VenueRadioUpdate.Failed -> select(VenueServingStatus.RadioRefused(update.failure))
        }
        mutableState.value = mutableState.value.copy(
            wasInterrupted = current.isServing && !mutableState.value.isServing,
        )
    }

    /** Clears the radio before anything else, so the last pack never goes out under a new status. */
    private fun select(status: VenueServingStatus): Long {
        val request = nextOperation()
        radio.stop()
        imported = null
        show(status)
        return request
    }

    private fun show(status: VenueServingStatus) {
        mutableState.value = mutableState.value.copy(status = status, isStarting = false, wasInterrupted = false)
    }

    /** Unlike [show], keeps a start that is under way. */
    private fun progress(status: VenueServingStatus) {
        mutableState.value = mutableState.value.copy(status = status)
    }

    /** Completes even if Stop, a newer request or the end of the screen cancels the caller. */
    private suspend fun save(record: VenuePublicArtifactRecord) = withContext(NonCancellable) {
        showSavedPack(
            withContext(fileWork) {
                store.store(record)
                store.savedPack
            },
        )
    }

    private fun showSavedPack(savedPack: SavedPackState) {
        if (!disposed) mutableState.value = mutableState.value.copy(savedPack = savedPack)
    }

    private fun nextOperation(): Long {
        operation++
        job?.cancel()
        return operation
    }

    private fun isCurrent(request: Long): Boolean = !disposed && operation == request

    /** Rounded up: a permit's stop is exclusive, so its last moment must not count as a second before it. */
    private fun nowSeconds(): Long = Math.floorDiv(nowMillis() + 999, 1_000L)
}
