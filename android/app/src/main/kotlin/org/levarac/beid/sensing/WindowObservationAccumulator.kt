package org.levarac.beid.sensing

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import kotlin.math.roundToLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.levarac.beid.persistence.ClosedUnsignedWindowStore
import org.levarac.beid.persistence.DurableFiles
import org.levarac.beid.persistence.ReportProofLinkStore
import org.levarac.beid.persistence.SubmissionRecord
import org.levarac.beid.persistence.SubmissionRecordStore
import org.levarac.beid.persistence.UnsentWindowLedgerStore
import org.levarac.beid.persistence.WindowObservationDraftStore
import org.levarac.beid.persistence.WindowSaveStore
import org.levarac.beid.persistence.SessionCheckpointStore
import org.levarac.beid.persistence.StoreWriteSerialization
import org.levarac.beid.persistence.DirectStoreWrites
import org.levarac.beid.shared.event.EventJoinFailureReason
import org.levarac.beid.shared.event.eventJoinFailureReasonForRegistryErrorCode
import org.levarac.beid.shared.report.ClosedUnsignedWindow
import org.levarac.beid.shared.report.UnsentWindowLedger
import org.levarac.beid.shared.report.UnsentWindowLedgerTransition
import org.levarac.beid.shared.report.UnsentWindowSubmission
import org.levarac.beid.shared.report.WindowObservationDraft
import org.levarac.beid.shared.report.addPersistedUnsentWindowObservationForRecovery
import org.levarac.beid.shared.report.addWindowObservationDraftRpid
import org.levarac.beid.shared.report.closeUnsentWindow
import org.levarac.beid.shared.report.confirmUnsentWindowLedgerPersistence
import org.levarac.beid.shared.report.createClosedUnsignedWindow
import org.levarac.beid.shared.report.createUnsentWindowObservationRecoveryInput
import org.levarac.beid.shared.report.createUnsentWindowLedger
import org.levarac.beid.shared.report.createWindowObservationDraft
import org.levarac.beid.shared.report.finalClosedUnsignedWindow
import org.levarac.beid.shared.report.hasHeldUnsentWindows
import org.levarac.beid.shared.report.hasOlderWaitingReport
import org.levarac.beid.shared.report.isDefinitionQuestionDue
import org.levarac.beid.shared.report.isUnsentWindowSubmissionHeld
import org.levarac.beid.shared.report.knownDefinitionCoversWindow
import org.levarac.beid.shared.report.markUnsentWindowSubmissionRetryable
import org.levarac.beid.shared.report.markUnsentWindowSubmissionTerminal
import org.levarac.beid.shared.report.openUnsentWindow
import org.levarac.beid.shared.report.prepareNextUnsentWindowSubmission
import org.levarac.beid.shared.report.putBackUnsentWindowSubmission
import org.levarac.beid.shared.report.reconcileUnsentWindowLedgerAfterRelaunch
import org.levarac.beid.shared.report.recordUnsentWindowSubmissionAcceptance
import org.levarac.beid.shared.report.retryNotBeforeEpochMilliseconds as sharedRetryNotBeforeEpochMilliseconds
import org.levarac.beid.shared.report.resumeUnsentWindowSubmissionAfterRestore
import org.levarac.beid.shared.report.windowCloseWaitMillis
import org.levarac.beid.shared.report.windowDefinitionDecision
import org.levarac.beid.shared.report.sendingChoiceWhenReportWaits
import org.levarac.beid.shared.report.windowObservedAtEpochSeconds
import org.levarac.parallax.observation.InvalidObservationSignatureException
import org.levarac.parallax.observation.ObservationPreparationResult
import org.levarac.parallax.observation.PreparedObservationV1
import org.levarac.parallax.observation.SignedObservationV1
import org.levarac.parallax.observation.createMutualSensingWindowEvidence
import org.levarac.parallax.observation.prepareMutualSensingObservation
import org.levarac.parallax.submission.SubmissionOperatorConfiguration
import org.levarac.parallax.submission.restoreStoredObservation
import org.levarac.parallax.submission.storeSignedObservation
import org.levarac.beid.BuildConfig

/** Maps the registry's shared error classification into the drain's native effect result. */
internal fun submissionConfigurationResolutionForRegistryResult(
    configuration: SubmissionOperatorConfiguration?,
    errorCode: String?,
): SubmissionConfigurationResolution = when {
    configuration != null -> SubmissionConfigurationResolution.Resolved(configuration)
    eventJoinFailureReasonForRegistryErrorCode(errorCode) == EventJoinFailureReason.NETWORK_REQUIRED ->
        SubmissionConfigurationResolution.RetryableFailure(errorCode)
    else -> SubmissionConfigurationResolution.PermanentlyUnusable(errorCode)
}

/** One definition of an event, with everything a window needs from it (beid#1150). */
internal data class WindowDefinition(
    val digestHex: String,
    /** The first and the last second of its period; both belong to it. */
    val period: LongRange,
    /** `null` when only the period and the digest are known, because the server could not be learned at the join. */
    val configuration: SubmissionOperatorConfiguration?,
)

/** What [WindowObservationAccumulator.signClosedWindow] came to. */
internal sealed interface ClosedWindowStep {
    /** The window has its signature and is in the queue. */
    data object Signed : ClosedWindowStep

    /** No known definition covers its closing time. */
    data class NeedsDefinition(val question: WindowDefinitionQuestion) : ClosedWindowStep

    /**
     * Nothing changed now. The window is final, or its next question is not
     * due yet, or a key or the storage failed and the next occasion tries again.
     */
    data object Kept : ClosedWindowStep
}

internal data class WindowObservationContext(
    val eventCode: String,
    val eventIdHex: String,
    val eventDefinitionDigestHex: String,
    /**
     * The first and the last second of the period of
     * [eventDefinitionDigestHex]; both belong to it. The join verified it on
     * either path. A window that closes later needs another definition.
     */
    val definitionPeriod: LongRange,
    val participantCommitmentHex: String? = null,
    /**
     * Where and under which key an observation signed with
     * [eventDefinitionDigestHex] is sent (beid#525). `null` when the server
     * could not be learned at the join, which can happen after a nearby join.
     * The window is signed all the same, and the drain asks for the operator
     * of exactly that definition later. It is never sent under the
     * configuration of another event or of another definition.
     */
    val submissionConfiguration: SubmissionOperatorConfiguration? = null,
) {
    val definition: WindowDefinition
        get() = WindowDefinition(eventDefinitionDigestHex, definitionPeriod, submissionConfiguration)

    fun with(definition: WindowDefinition): WindowObservationContext = copy(
        eventDefinitionDigestHex = definition.digestHex,
        definitionPeriod = definition.period,
        submissionConfiguration = definition.configuration,
    )
}

/**
 * Distinguishes a submission emission this process can prove was never
 * POSTed from one it cannot.
 *
 * [FRESH] comes from [WindowObservationAccumulator.beginNextSubmissionAttempt]
 * emitting an attempt it just durably confirmed, in this exact call, on this
 * live process — nothing has had a chance to POST it yet. Every other
 * emission — after a relaunch
 * ([WindowObservationAccumulator.resumeSubmissionAfterRestore]), or the
 * writer's own ledger writes coincidentally surfacing one via
 * `confirmUnsentWindowLedgerPersistence`'s always-run emission check — cannot
 * make that claim, so they are [UNCONFIRMED]. beid#525's crash-safety
 * requirement ("on retry or after restore, look up before posting again")
 * is what this distinction exists to serve; see
 * [WindowObservationSubmissionDrain].
 */
internal enum class SubmissionEmissionOrigin { FRESH, UNCONFIRMED }

internal class WindowObservationContextState {
    var value: WindowObservationContext? = null
}

internal class WindowObservationRuntime internal constructor(
    val accumulator: WindowObservationAccumulator,
    val submissionDrain: WindowObservationSubmissionDrain,
    private val contextState: WindowObservationContextState,
    val reportSending: ReportSending,
) {
    // Reused across Activity owners. No join or new draft can overtake
    // relaunch recovery or a previous session's close.
    val transitions = SessionWorkQueue()

    @Volatile private var recoveryFinished = false
    @Volatile private var resumeOnForeground = false
    private var deferred: Job? = null
    private var recoveryDispatcher: CoroutineDispatcher = Dispatchers.IO

    fun startRecovery(dispatcher: CoroutineDispatcher) {
        if (recoveryFinished || deferred != null) return
        recoveryDispatcher = dispatcher
        deferred = transitions.submit(dispatcher) {
            try {
                recoverAfterRelaunch()
            } catch (error: Exception) {
                logWindowRecoveryFailure(error)
            }
        }
    }

    // Storage can open partway through a recording. Queue its first detections
    // behind recovery and ahead of any Stop, even across Activity replacement.
    fun afterRecovery(action: () -> Unit) {
        if (deferred?.isCompleted == false) {
            deferred = transitions.submit(recoveryDispatcher) { action() }
        } else {
            action()
        }
    }

    fun updateContext(context: WindowObservationContext?) {
        contextState.value = context
    }

    // Only the transition queue touches this. Even a rejoin of the same
    // event must not append to a window that failed to close.
    private var pendingClose: (() -> Boolean)? = null

    /** Capture the question policy before Idle ends this session's refusal.
     * Never restore an old choice or grant permission from a snapshot. */
    fun prepareClose(): () -> Unit {
        val time = accumulator.takeCloseTime()
        val mayAsk = sendingChoiceWhenReportWaits(reportSending.choice.value).isAsking
        return {
            pendingClose = { accumulator.close(time) { submissionDrain.start(mayAsk) } }
            finishPendingClose()
            Unit
        }
    }

    private fun finishPendingClose(): Boolean {
        if (pendingClose?.invoke() == false) return false
        pendingClose = null
        return true
    }

    /** Called once per join. A window this closes still belongs to the session before it. */
    fun beginEvent(eventCode: String): Boolean {
        if (!finishPendingClose()) return false
        return accumulator.beginEvent(eventCode).also { accumulator.beginWarningSession() }
    }

    /**
     * Runs the relaunch recovery this runtime's storage is owed. Callers must
     * invoke it off the main thread; see
     * [WindowObservationAccumulator.recoverAfterRelaunch].
     *
     * Resuming the submission drain runs strictly after reconciliation
     * finishes, never before: `reconcileDurableArtifactsAfterRelaunch`'s own
     * ledger write can itself durably confirm a report and — per
     * [SubmissionEmissionOrigin]'s doc — hand this same submission to the
     * drain first, via [WindowObservationAccumulator]'s emission callback.
     * [WindowObservationSubmissionDrain.resumeAfterRestore] only has
     * anything left to find when that did not already happen.
     */
    fun recoverAfterRelaunch() {
        try {
            accumulator.recoverAfterRelaunch()
            submissionDrain.resumeAfterRestore()
        } catch (error: IOException) {
            // A failed draft read can leave a durable in-flight report without
            // a callback. A normal drain waits for that callback indefinitely.
            resumeOnForeground = true
            throw error
        } finally {
            recoveryFinished = true
        }
    }

    /** The "on foreground resume" occasion; see [WindowObservationSubmissionDrain.start]. */
    fun drainPendingSubmissions() {
        if (resumeOnForeground) {
            resumeOnForeground = false
            submissionDrain.resumeAfterRestore()
        } else {
            submissionDrain.start()
        }
    }
}

/** Owns the Activity-independent open-window runtime for one Android process. */
internal class WindowObservationRuntimeOwner(
    private val newWindowId: () -> UUID = UUID::randomUUID,
    private val ledgerInstanceId: () -> String = { UUID.randomUUID().toHex() },
    private val checkpointRuntimeOwner: SessionCheckpointRuntimeOwner = SessionCheckpointRuntimeOwner(),
    /** The process-wide owner passes the main-thread one. JVM tests have no main thread and leave it out. */
    private val windowCloseScheduler: WindowCloseScheduler? = null,
    private val sendingEnabled: Boolean = BeidConfig.observationSendingEnabled,
) {
    private var activeRuntime: WindowObservationRuntime? = null
    private var activeFilesPath: String? = null

    @Synchronized
    fun acquire(
        filesDir: File,
        cryptography: SensingCryptography,
        nowEpochSeconds: () -> Double,
        submissionClient: org.levarac.parallax.submission.SubmissionClient =
            org.levarac.parallax.submission.createSubmissionClient(),
        /**
         * Answers which definition of an event is in force at a given time,
         * through the same registry seam [EventJoinCoordinator] already holds
         * for its own join gate. Two things need it: a signed window whose
         * operator is not known (beid#525), and a closed window that waits
         * for its definition (beid#1150). `null` means no such capability:
         * the first is held and the second stays stored.
         */
        eventJoinRegistry: EventJoinRegistry? = null,
    ): WindowObservationRuntime {
        val filesPath = filesDir.toPath().toAbsolutePath().normalize().toString()
        activeRuntime?.let { runtime ->
            check(activeFilesPath == filesPath) { "Window observation runtime cannot change storage roots" }
            return runtime
        }
        val contextState = WindowObservationContextState()
        val observationDirectory = File(filesDir, "canonical-observations-v1")
        val submissionRecordStore = checkpointRuntimeOwner.submissionStore(SubmissionRecordStore.defaultFile(filesDir))
        val definitionSource = eventJoinRegistry?.let(::registryDefinitionSource)
        val reportSending = ReportSending(ReportSending.defaultFile(filesDir), enabled = sendingEnabled)
        lateinit var drain: WindowObservationSubmissionDrain
        val accumulator = WindowObservationAccumulator(
            context = { contextState.value },
            cryptography = cryptography,
            ledgerStore = checkpointRuntimeOwner.ledgerStore(
                UnsentWindowLedgerStore.defaultFile(filesDir),
            ),
            draftStore = checkpointRuntimeOwner.draftStore(
                WindowObservationDraftStore.defaultFile(filesDir),
            ),
            submissionRecordStore = submissionRecordStore,
            closedWindowStore = checkpointRuntimeOwner.closedWindowStore(
                ClosedUnsignedWindowStore.defaultDirectory(filesDir),
            ),
            observationDirectory = observationDirectory,
            nowEpochSeconds = nowEpochSeconds,
            newWindowId = newWindowId,
            ledgerInstanceId = ledgerInstanceId,
            // The writer's own ledger writes (open/close/relaunch reconcile)
            // can coincidentally durably-confirm a submission before the
            // drain ever asks for one — see [SubmissionEmissionOrigin]'s doc.
            // `drain` is assigned below, before this lambda can ever run.
            onSubmissionEmitted = { submission, origin -> drain.receiveEmittedSubmission(submission, origin) },
            onWindowClosed = { drain.start() },
            onDefinitionNeeded = { drain.requestDefinitions() },
            windowCloseScheduler = windowCloseScheduler,
            // A build that cannot send asks nobody, so its windows count as earlier ones later on.
            asksBeforeSending = sendingEnabled,
            mayStartEarlierWindows = { reportSending.isEarlierAllowed },
        )
        val definitionRequests = definitionSource?.let {
            WindowDefinitionRequests(accumulator, it, onSigned = { drain.drain() })
        }
        drain = WindowObservationSubmissionDrain(
            accumulator = accumulator,
            submissionRecordStore = submissionRecordStore,
            client = submissionClient,
            nowEpochMilliseconds = { (nowEpochSeconds() * 1_000.0).toLong() },
            configurationResolver = definitionSource?.let { source ->
                WindowObservationSubmissionDrain.SubmissionConfigurationResolver { eventIdHex, observedAt, completion ->
                    source.definitionAt(eventIdHex, observedAt) { configuration, errorCode ->
                        completion(submissionConfigurationResolutionForRegistryResult(configuration, errorCode))
                    }
                }
            },
            retryScheduler = DefaultSubmissionRetryScheduler(),
            askForDefinitions = { definitionRequests?.ask() },
            sending = reportSending,
        )
        return WindowObservationRuntime(
            accumulator = accumulator,
            submissionDrain = drain,
            contextState = contextState,
            reportSending = reportSending,
        ).also { runtime ->
            reportSending.onAllowed = { runtime.afterRecovery { drain.start() } }
            activeFilesPath = filesPath
            activeRuntime = runtime
        }
    }

    private fun registryDefinitionSource(registry: EventJoinRegistry) =
        WindowDefinitionRequests.DefinitionSource { eventIdHex, observedAt, completion ->
            registry.resolveEventDefinition(eventIdHex, observedAt) { resolution, errorCode ->
                completion(
                    resolution?.context?.let {
                        org.levarac.parallax.submission.createSubmissionOperatorConfigurationFromEventDefinition(it)
                    },
                    errorCode,
                )
            }
        }
}

/** Native ENIN-window/effect adapter; canonical Observation decisions stay in shared. */
internal class WindowObservationAccumulator(
    private val context: () -> WindowObservationContext?,
    private val cryptography: SensingCryptography,
    private val ledgerStore: UnsentWindowLedgerStore,
    private val draftStore: WindowObservationDraftStore,
    private val observationDirectory: File,
    private val nowEpochSeconds: () -> Double,
    private val artifactSerialization: StoreWriteSerialization = ObservationFileSerialization(),
    /**
     * Defaults to a sibling of [observationDirectory] so that every existing
     * test — one temp directory per test, ledger/draft/observations all
     * colocated inside it — gets an isolated submission-record store for
     * free. A test that cares about submission records passes its own.
     */
    private val submissionRecordStore: SubmissionRecordStore =
        SubmissionRecordStore(requireNotNull(observationDirectory.parentFile).resolve("submission-records-v1.json")),
    /** Closed windows waiting for a definition or a signature. A sibling directory by default, as above. */
    private val closedWindowStore: ClosedUnsignedWindowStore =
        ClosedUnsignedWindowStore(ClosedUnsignedWindowStore.defaultDirectory(requireNotNull(observationDirectory.parentFile))),
    private val newWindowId: () -> UUID = UUID::randomUUID,
    ledgerInstanceId: () -> String = { UUID.randomUUID().toHex() },
    /**
     * Sink for a submission that surfaces from a ledger write this class
     * made for an unrelated reason — see [SubmissionEmissionOrigin]'s doc.
     * [WindowObservationSubmissionDrain] wires this to itself; tests that do
     * not exercise the drain may leave it at the no-op default.
     */
    private val onSubmissionEmitted: (UnsentWindowSubmission, SubmissionEmissionOrigin) -> Unit = { _, _ -> },
    /** beid#525's "after a window's durable close" drain trigger — see [closeCurrentWindow]. */
    private val onWindowClosed: () -> Unit = {},
    /** Local display metadata only; never exposed to the submission drain. */
    private val reportProofLinkStore: ReportProofLinkStore? =
        ReportProofLinkStore(ReportProofLinkStore.defaultFile(requireNotNull(observationDirectory.parentFile))),
    /**
     * Closes a window whose five minutes are over although nothing more is
     * sensed (beid#1121). Its tasks must run on the thread that calls
     * [observe]. Without one, only a later window or [close] closes a window.
     */
    private val windowCloseScheduler: WindowCloseScheduler? = null,
    /** A window without a ledger row still needs a definition before it can be signed. */
    private val onDefinitionNeeded: () -> Unit = {},
    /** Whether this build asks for the permission to send. Written into the record of each window it opens (beid#951). */
    private val asksBeforeSending: Boolean = false,
    /** Whether the person has agreed to send the windows of earlier builds too. */
    private val mayStartEarlierWindows: () -> Boolean = { false },
) {
    private var ledger: UnsentWindowLedger = ledgerStore.load()?.ledger
        ?: requireNotNull(createUnsentWindowLedger(ledgerInstanceId()).ledger)
    private var enin: Long? = null
    private var rpids = linkedSetOf<String>()
    private var reporterRpid: String? = null
    private var openedWindowId: UUID? = null
    private var openedWithoutLedgerRow = false
    private var openedContext: WindowObservationContext? = null
    private var openedReporterRpid: String? = null

    /**
     * The key in use when the window was opened. The window is signed only
     * under it, and it is not read again while the window is open. The draft
     * names it, so a later launch can compare.
     */
    private var openedSigningPublicKeyHex: String? = null

    /**
     * The definitions this process has learned, by event ID: the one of each
     * join and each one the registry has answered. A definition does not
     * change, so an entry stays right for every time in its period.
     */
    private val knownDefinitions = mutableMapOf<String, List<WindowDefinition>>()

    /**
     * By window ID, when the last question ended, also one that failed. Only
     * for windows for which the registry has answered once that there is no
     * definition. A new process asks at once.
     */
    private val lastQuestionEndedAt = mutableMapOf<String, Long>()
    private var activeEventCode: String? = null
    private var recordingObserved = false
    private var recordingProofId: UUID? = null
    private var recovered = false

    /** Set when a write failed or the signature did not verify: nothing more of it is written (beid#1114). */
    private var windowGivenUp = false

    /**
     * Whether the draft file holds this window. There is one draft file: a
     * given-up window's draft is kept until the next window writes its own
     * draft over it. Only a launch before that can still sign it.
     */
    private var draftStored = false

    /** The timer of the window being collected; `null` once it has run or the window is cleared. */
    @Volatile private var closingTimer: ClosingTimer? = null

    /** What became of the last submission, while the ledger could not store it. See [applySubmissionResult]. */
    private var unsavedSubmissionResult: ((UnsentWindowLedger) -> UnsentWindowLedgerTransition)? = null

    /** The last [beginNextSubmissionAttempt] had a report to start and could not store that in the ledger. */
    private var submissionStartUnsaved = false
    private val writeWarnings = RecordWriteWarnings()
    internal val windowSaves = WindowSaveStore(
        WindowSaveStore.defaultDirectory(requireNotNull(observationDirectory.parentFile)),
    )

    private fun recordSave(windowId: UUID, saved: Boolean) {
        recordingProofId?.let { windowSaves.record(it, windowId, saved) }
    }

    /**
     * Reads storage left by a previous process and reconciles it. **Call this
     * off the main thread, and never from a constructor.**
     *
     * Recovery runs off the main thread. A failed key read or signing
     * attempt leaves a closed window for the next pass. A known mismatch
     * with the opening key still disqualifies the draft.
     *
     * Safe to call more than once; the work happens on the first call only.
     */
    @Synchronized
    fun recoverAfterRelaunch() {
        if (recovered) return
        recovered = true
        // Order matters. The draft is promoted to a durable `.cose` FIRST so
        // that the reconcile pass below sees it as an ordinary durable
        // artifact. Reversing these two discards the still-open ledger row
        // before its evidence exists, which is precisely the loss beid#372 is
        // about.
        restoreDurableDraftEvidence()
        val saved = removeClosedWindowsWithArtifact()
        try {
            reconcileDurableArtifactsAfterRelaunch(saved)
        } catch (error: LedgerFullException) {
            // Keep the last durable snapshot and every signed file for a later launch.
            writeWarnings.warn(RecordWriteKind.WINDOW_LEDGER, error)
        } finally {
            windowSaves.recover(saved, onLaunch = true)
        }
    }

    @Synchronized
    internal fun beginWarningSession() = writeWarnings.beginSession()

    @Synchronized
    fun beginEvent(eventCode: String): Boolean {
        val previousEventCode = activeEventCode ?: openedContext?.eventCode ?: context()?.eventCode
        if (previousEventCode != null && previousEventCode != eventCode && !close()) return false
        activeEventCode = eventCode
        return true
    }

    /**
     * ⚠️ `@Synchronized` does NOT cover this function's default argument.
     * `eventCode` defaults to `context()?.eventCode`, and a Kotlin default
     * argument is evaluated at the CALL SITE, before the monitor is acquired.
     *
     * Harmless today: that state is written only by `updateContext` on the
     * main thread, and relaunch recovery never calls `observe` — it builds its
     * own context from the draft. It stops being theoretical the moment
     * anything calls `observe` off the main thread, and the recovery this
     * class now schedules is the first genuine second thread it has ever had.
     * Noted rather than changed, because changing it means moving the default
     * inside the body and that is a signature change nothing yet needs.
     */
    @Synchronized
    fun observe(
        enin: Long,
        rpid: String,
        reporterRpid: String?,
        recording: Boolean,
        eventCode: String? = context()?.eventCode,
        proofId: UUID? = null,
    ) {
        if (eventCode != null && !beginEvent(eventCode)) return
        if (this.enin != null && this.enin != enin) {
            openCurrentWindowIfEligible()
            if (!closeCurrentWindow()) return
        }
        val startsWindow = this.enin == null
        if (startsWindow) this.enin = enin
        val alreadyOpen = openedWindowId != null
        val normalizedRpid = rpid.lowercase()
        val openedId = openedWindowId
        val acceptedRpid = if (openedId == null) {
            true
        } else {
            preparedObservation(
                id = openedId,
                observationContext = requireNotNull(openedContext),
                observationReporterRpid = requireNotNull(openedReporterRpid),
                observedRpids = rpids + normalizedRpid,
                observerHex = requireNotNull(openedSigningPublicKeyHex),
            ) != null
        }
        if (acceptedRpid) rpids += normalizedRpid
        if (this.reporterRpid == null) this.reporterRpid = reporterRpid?.lowercase()
        recordingObserved = recordingObserved || recording
        if (recording && recordingProofId == null) recordingProofId = proofId
        openCurrentWindowIfEligible()
        // A window that opened during this call already wrote its draft
        // inside `openCurrentWindowIfEligible`; this is the incremental write
        // for every later detection, without which the observation set would
        // only ever reach storage when the window closes.
        if (alreadyOpen && openedWindowId != null) persistDraft()
        val opensWindow = !alreadyOpen && openedWindowId != null
        if (startsWindow || opensWindow) armClosingTimer(enin)
    }

    /**
     * Starts the timer that closes the window of [enin] by itself.
     * [windowCloseWaitMillis] owns the closing time and how long one wait is.
     */
    private fun armClosingTimer(enin: Long) {
        val windowEndEpochMillis = (enin + 1) * BARNARD_ENGINE_ENIN_SECONDS * 1_000L
        scheduleClosing(windowEndEpochMillis, completedAtEpochMillis = nowEpochMillis())
    }

    private fun scheduleClosing(windowEndEpochMillis: Long, completedAtEpochMillis: Long) {
        cancelClosingTimer()
        val scheduler = windowCloseScheduler ?: return
        val timer = ClosingTimer(windowEndEpochMillis, completedAtEpochMillis)
        closingTimer = timer
        timer.cancel = scheduler.schedule(waitMillis(timer)) {
            // A stale main-thread callback must not wait for the signer.
            if (closingTimer === timer) onClosingTimer(timer)
        }
    }

    private fun waitMillis(timer: ClosingTimer): Long =
        windowCloseWaitMillis(timer.windowEndEpochMillis, timer.completedAtEpochMillis, nowEpochMillis())

    /** The clock counts whole milliseconds. Rounding gives back exactly the one it was read at. */
    private fun nowEpochMillis(): Long = (nowEpochSeconds() * 1_000.0).roundToLong()

    /** Called by the detection thread before handing this session to the close worker. */
    internal fun takeCloseTime(): Long {
        cancelClosingTimer()
        return windowObservedAtEpochSeconds(nowEpochSeconds())
    }

    private fun cancelClosingTimer() {
        closingTimer?.cancel?.invoke()
        closingTimer = null
    }

    /**
     * Waits on while the closing time has not come. Then it closes the window
     * as [close] does, with one exception. A window that still cannot be
     * opened, because this phone's own Bluetooth ID is missing for example, or
     * that was given up stays exactly as it is. A later detection of the same
     * ENIN can still complete the first kind.
     */
    @Synchronized
    private fun onClosingTimer(timer: ClosingTimer) {
        // A cancelled task can already be on its way. The window it was for is
        // gone, and the current one can even have the same ENIN.
        if (closingTimer !== timer) return
        closingTimer = null
        // One wait can be shorter than the rest, and the clock can be set back.
        if (waitMillis(timer) > 0L) {
            scheduleClosing(timer.windowEndEpochMillis, timer.completedAtEpochMillis)
            return
        }
        openCurrentWindowIfEligible()
        if (openedWindowId != null) closeCurrentWindow()
    }

    /**
     * Closes at an actual session boundary. Lifecycle cleanup must not call
     * this. A window also closes at the next ENIN and by [onClosingTimer].
     */
    @Synchronized
    fun close(observedAtEpochSeconds: Long? = null, onClosed: () -> Unit = onWindowClosed): Boolean {
        openCurrentWindowIfEligible()
        return closeCurrentWindow(observedAtEpochSeconds, onClosed).also { windowSaves.retryWrites() }
    }

    /**
     * Runs one write the current window depends on. A failed one gives the
     * window up: neither its draft, its ledger row nor its observation is
     * written again. An observation file already written stays, and the next
     * launch closes its row. The draft is kept until the next window writes
     * its own; without draft and observation, the next launch drops the row.
     */
    private inline fun writeForCurrentWindow(
        kind: RecordWriteKind,
        lostOnFailure: UUID? = openedWindowId,
        write: () -> Unit,
    ): Boolean = try {
        write()
        true
    } catch (error: IOException) {
        writeWarnings.warn(kind, error)
        lostOnFailure?.let { recordSave(it, saved = false) }
        giveUpCurrentWindow()
        false
    }

    private fun giveUpCurrentWindow() {
        windowGivenUp = true
        draftStored = false
        openedWindowId = null
        openedWithoutLedgerRow = false
        openedContext = null
        openedReporterRpid = null
        openedSigningPublicKeyHex = null
    }

    private fun openCurrentWindowIfEligible(): Boolean {
        if (windowGivenUp) return false
        if (openedWindowId != null) return true
        if (!recordingObserved) return false
        val joinContext = context() ?: return false
        if (activeEventCode != null && joinContext.eventCode != activeEventCode) return false
        remember(joinContext.eventIdHex, joinContext.definition)
        // A long session can outlive the definition of its join. The window
        // opens with the one in force now if it is known already, which saves
        // replacing the record at the closing.
        val openingContext = joinContext.with(
            knownDefinition(
                joinContext.eventIdHex,
                windowObservedAtEpochSeconds(nowEpochSeconds()),
                joinContext.eventDefinitionDigestHex,
            ) ?: joinContext.definition,
        )
        val openingReporter = reporterRpid ?: return false
        // As for the signing in [closeCurrentWindow], Barnard declares no
        // exception type. The window stays unopened with everything collected,
        // and the next detection tries again.
        val openingPublicKeyHex = try {
            cryptography.eventSigningPublicKey(openingContext.eventCode).toHex()
        } catch (_: Exception) {
            if (BuildConfig.DEBUG) logRuntimeDiagnostic("window_open outcome=failure_signing_key")
            return false
        }
        val id = newWindowId()
        val prepared = preparedObservation(id, openingContext, openingReporter, rpids, openingPublicKeyHex)
        if (prepared == null) return false
        // Keep the draft, submission metadata and signed file even when a row
        // cannot fit. Relaunch reconciliation already handles signed files
        // without a row. Never signal a durable close for such a file.
        recordingProofId?.let { windowSaves.begin(it, id) }
        val opening = openUnsentWindow(ledger, id.toString().lowercase())
        openedWithoutLedgerRow = opening.errorCode == LEDGER_FULL
        if (openedWithoutLedgerRow) {
            writeWarnings.warn(RecordWriteKind.WINDOW_LEDGER, LedgerFullException())
        } else if (!writeForCurrentWindow(RecordWriteKind.WINDOW_LEDGER, lostOnFailure = id) { apply(opening) }) {
            return false
        }
        openedWindowId = id
        openedContext = openingContext
        openedReporterRpid = openingReporter
        openedSigningPublicKeyHex = openingPublicKeyHex
        // Write once while the opening session is known. A retained window
        // never reaches this point again under a replacement coordinator, and
        // draft recovery has no live session from which to create a link.
        recordingProofId?.let { proofId ->
            try {
                reportProofLinkStore?.add(id, proofId)
            } catch (_: Exception) {
                // A display-only failure must never block signing, alter queue
                // state or leak identifiers through an exception's message.
                logRuntimeDiagnostic("Unable to persist a report-to-proof link; the report stays unlinked")
            }
        }
        persistDraft()
        // Signing a window without this record would leave the drain a report
        // it can neither send nor stop, ahead of every later window. A launch
        // that still finds the draft writes the record itself.
        return writeForCurrentWindow(RecordWriteKind.SUBMISSION_RECORD) {
            submissionRecordStore.add(
                submissionRecord(id.toString().lowercase(), openingContext.eventIdHex, openingContext.definition)
                    .copy(openedByAskingBuild = asksBeforeSending),
            )
        }
    }

    private fun remember(eventIdHex: String, definition: WindowDefinition) {
        val known = knownDefinitions[eventIdHex].orEmpty()
        val same = known.firstOrNull { it.digestHex == definition.digestHex }
        // A join that could not learn the server knows less about the same definition than an answer.
        if (same != null && (same.configuration != null || definition.configuration == null)) return
        knownDefinitions[eventIdHex] = known.filter { it !== same } + definition
    }

    /** The known definition that covers the time, or `null`. The one of the window's own join goes first. */
    private fun knownDefinition(
        eventIdHex: String,
        observedAtEpochSeconds: Long,
        ownDigestHex: String,
    ): WindowDefinition? {
        val inForce = knownDefinitions[eventIdHex].orEmpty().filter { it.covers(observedAtEpochSeconds) }
        return inForce.firstOrNull { it.digestHex == ownDigestHex } ?: inForce.firstOrNull()
    }

    private fun WindowDefinition.covers(observedAtEpochSeconds: Long): Boolean =
        knownDefinitionCoversWindow(observedAtEpochSeconds, period.first, period.last)

    /**
     * Durably records what this window's artifact may submit under, before
     * the window can ever close — beid#525.
     *
     * At open, not at close: a window recovered through
     * [restoreDurableDraftEvidence] after a crash never reaches
     * [closeCurrentWindow] in the process that eventually promotes it, so a
     * close-time write would leave a config-less record for every
     * crash-recovered artifact. The draft itself does not carry
     * [WindowObservationContext.submissionConfiguration], so this store is
     * the only durable copy. It is written while the context that produced it
     * is still the live one, and written again before the signature if
     * another definition is in force when the window closes (beid#1150).
     *
     * [definition] is `null` when a crash left a draft and no record. The
     * window can then be sent only after an answer of the registry.
     */
    private fun submissionRecord(windowId: String, eventIdHex: String, definition: WindowDefinition?): SubmissionRecord {
        val configuration = definition?.configuration
        return SubmissionRecord(
            windowId = windowId,
            eventIdHex = eventIdHex,
            submissionEndpoint = configuration?.submissionEndpoint,
            receiptPublicKeyHex = configuration?.receiptPublicKey?.toByteArray()?.toHex(),
            operatorIdHex = configuration?.operatorId?.toByteArray()?.toHex(),
            eventDefinitionDigestHex = definition?.digestHex,
            validFrom = definition?.period?.first,
            validUntil = definition?.period?.last,
            // The drain resolves this later through a registry lookup for the
            // time of the signed observation; see
            // WindowObservationSubmissionDrain.SubmissionConfigurationResolver.
            unresolvedReason = if (configuration == null) {
                "the operator of this window was not known when this record was written"
            } else {
                null
            },
        )
    }

    /** `false` when the record of the opening could not be replaced, so the window must not be signed with [definition] now. */
    private fun recordDefinitionForSigning(windowId: String, eventIdHex: String, definition: WindowDefinition): Boolean = try {
        submissionRecordStore.replaceBeforeSigning(submissionRecord(windowId, eventIdHex, definition))
    } catch (error: IOException) {
        writeWarnings.warn(RecordWriteKind.SUBMISSION_RECORD, error)
        false
    }

    private fun closeCurrentWindow(closeTime: Long? = null, onClosed: () -> Unit = onWindowClosed): Boolean {
        val id = openedWindowId
        val closingEnin = enin
        if (id == null || closingEnin == null) {
            if (BuildConfig.DEBUG) logRuntimeDiagnostic("window_close outcome=no_open_window")
            clearCurrentWindow()
            return true
        }
        val closingContext = openedContext ?: run {
            if (BuildConfig.DEBUG) logRuntimeDiagnostic("window_close outcome=failure_missing_context")
            return false
        }
        val closingReporter = openedReporterRpid ?: run {
            if (BuildConfig.DEBUG) logRuntimeDiagnostic("window_close outcome=failure_missing_reporter")
            return false
        }
        val closingPublicKeyHex = openedSigningPublicKeyHex ?: run {
            if (BuildConfig.DEBUG) logRuntimeDiagnostic("window_close outcome=failure_missing_signing_key")
            return false
        }
        // Read once. The window closed at this time, whenever it is signed,
        // and this time decides which definition signs it (beid#1150).
        val observedAt = closeTime ?: windowObservedAtEpochSeconds(nowEpochSeconds())
        val definition = knownDefinition(closingContext.eventIdHex, observedAt, closingContext.eventDefinitionDigestHex)
        val prepared = preparedObservation(
            id = id,
            observationContext = closingContext.with(definition ?: closingContext.definition),
            observationReporterRpid = closingReporter,
            observedRpids = rpids,
            observerHex = closingPublicKeyHex,
            observedAtEpochSeconds = observedAt,
        ) ?: run {
            if (BuildConfig.DEBUG) logRuntimeDiagnostic("window_close outcome=failure_not_preparable")
            return false
        }
        if (definition == null) return keepClosedWindowUnsigned(observedAt, onClosed)
        if (definition.digestHex != closingContext.eventDefinitionDigestHex &&
            !recordDefinitionForSigning(id.toString().lowercase(), closingContext.eventIdHex, definition)
        ) {
            // Signed now, it would be sent with the settings of another definition.
            return keepClosedWindowUnsigned(observedAt, onClosed)
        }
        // Barnard declares no exception type for a key it cannot use, so this
        // catch is wide in type and holds nothing but that call (beid#1115).
        val signature = try {
            cryptography.signWindowReport(
                closingContext.eventCode,
                prepared.signatureStructure.toByteArray(),
            )
        } catch (_: Exception) {
            return keepClosedWindowUnsigned(observedAt, onClosed)
        }
        // Shared's own type for a signature that does not verify, which is
        // also what a key that changed since the opening leads to. Anything
        // else it throws is a defect, not a failed signature, and goes on.
        val signed = try {
            prepared.signWithCompactSignatureHex(signature.r.toHex(), signature.s.toHex())
        } catch (_: InvalidObservationSignatureException) {
            recordSave(id, saved = false)
            return giveUpUnsignedWindow()
        }
        val stored = storeSignedObservation(signed)
        val digest = stored.observationDigest.toByteArray().toHex()
        val observationStored = writeForCurrentWindow(RecordWriteKind.SIGNED_OBSERVATION) {
            persistObservation(id.toString().lowercase(), digest, stored.signedBytes.toByteArray())
        }
        // The draft is dropped by `clearCurrentWindow` below, AFTER the ledger
        // write — deliberately not before it. Clearing earlier would shrink
        // the window in which the artifact and the draft both exist, but
        // `clear` can itself throw, and this gap, between the artifact
        // becoming durable and the ledger recording it, is precisely the one
        // whose interruption is expensive. Adding a throw site to it buys
        // nothing, because `restoreDurableDraftEvidence` already discards a
        // draft whose window has a durable artifact rather than signing it
        // again.
        if (observationStored) recordSave(id, saved = true)
        val rowClosed = observationStored && !openedWithoutLedgerRow &&
            writeForCurrentWindow(RecordWriteKind.WINDOW_LEDGER, lostOnFailure = null) {
                apply(closeUnsentWindow(ledger, id.toString().lowercase(), digest))
            }
        clearCurrentWindow()
        if (!rowClosed) return true
        // beid#525's "after a window's durable close" drain trigger. Safe to
        // call while still holding this instance's monitor: `@Synchronized`
        // is reentrant for the calling thread, and the drain's own
        // `beginNextSubmissionAttempt` call is itself `@Synchronized` on
        // this same accumulator. Only the synchronous, already-local
        // ledger-touching part runs on this thread; `SubmissionClient`
        // dispatches the actual HTTP call onto its own coroutine scope.
        onClosed()
        if (BuildConfig.DEBUG) logRuntimeDiagnostic("window_close outcome=signed_saved")
        return true
    }

    /**
     * Stores the window with its first closing time for the next signing
     * pass. Any existing ledger row stays open, so it is neither
     * sent nor counted as waiting. If the window cannot be stored, it is
     * given up as after any other failed write.
     */
    private fun keepClosedWindowUnsigned(observedAtEpochSeconds: Long, onClosed: () -> Unit): Boolean {
        val kept = writeForCurrentWindow(RecordWriteKind.CLOSED_WINDOW) {
            closedWindowStore.persist(
                checkNotNull(currentDraft()?.let { createClosedUnsignedWindow(it, observedAtEpochSeconds) }) {
                    "Shared rejected an open window as a closed one"
                },
            )
        }
        // The draft goes only after the closed window is on the disk.
        if (kept) openedWindowId?.let { recordSave(it, saved = true) }
        val missingRow = openedWithoutLedgerRow
        clearCurrentWindow()
        if (kept) {
            if (missingRow) onDefinitionNeeded() else onClosed()
        }
        if (BuildConfig.DEBUG) logRuntimeDiagnostic("window_close outcome=closed_unsigned stored=$kept")
        return true
    }

    /** As after a failed write, the draft is kept until the next window writes its own. */
    private fun giveUpUnsignedWindow(): Boolean {
        if (BuildConfig.DEBUG) logRuntimeDiagnostic("window_close outcome=failure_signing")
        giveUpCurrentWindow()
        clearCurrentWindow()
        return true
    }

    private fun preparedObservation(
        id: UUID,
        observationContext: WindowObservationContext,
        observationReporterRpid: String,
        observedRpids: Collection<String>,
        observerHex: String,
        observedAtEpochSeconds: Long = windowObservedAtEpochSeconds(nowEpochSeconds()),
        observationEnin: Long? = enin,
    ): PreparedObservationV1? {
        val closingEnin = observationEnin ?: return null
        val evidence = createMutualSensingWindowEvidence(
            idHex = id.toHex(),
            eventIdHex = observationContext.eventIdHex,
            eventDefinitionDigestHex = observationContext.eventDefinitionDigestHex,
            observerHex = observerHex,
            finalizedAt = observedAtEpochSeconds.toDouble(),
            reporterRpidHex = observationReporterRpid,
            enin = closingEnin,
            observedRpidHexes = observedRpids.toList(),
            participantCommitmentHex = observationContext.participantCommitmentHex,
        ) ?: return null
        return (prepareMutualSensingObservation(evidence) as? ObservationPreparationResult.Eligible)?.prepared
    }

    /** The same for a window read from storage, which names everything but its definition and its time. */
    private fun preparedObservation(
        draft: WindowObservationDraft,
        definitionDigestHex: String,
        observedAtEpochSeconds: Long,
        observerHex: String,
    ): PreparedObservationV1? {
        val id = try {
            UUID.fromString(draft.windowId)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val evidence = createMutualSensingWindowEvidence(
            idHex = id.toHex(),
            eventIdHex = draft.eventIdHex,
            eventDefinitionDigestHex = definitionDigestHex,
            observerHex = observerHex,
            finalizedAt = observedAtEpochSeconds.toDouble(),
            reporterRpidHex = draft.reporterRpidHex,
            enin = draft.enin,
            observedRpidHexes = List(draft.observedRpidCount) { requireNotNull(draft.observedRpidAt(it)) },
            participantCommitmentHex = draft.participantCommitmentHex,
        ) ?: return null
        return (prepareMutualSensingObservation(evidence) as? ObservationPreparationResult.Eligible)?.prepared
    }

    /** Stores the signed observation of a window read from storage and returns its digest. */
    private fun persistSigned(windowId: String, signed: SignedObservationV1): String {
        val stored = storeSignedObservation(signed)
        val digest = stored.observationDigest.toByteArray().toHex()
        persistObservation(windowId, digest, stored.signedBytes.toByteArray())
        return digest
    }

    private fun readableClosedWindows(): List<ClosedUnsignedWindow> =
        closedWindowStore.loadAll { error ->
            logRuntimeDiagnostic("closed_window outcome=read_deferred type=${error.javaClass.simpleName}")
        }

    /** The closed windows that can still be signed, the one that closed first at the front. */
    @Synchronized
    internal fun closedUnsignedWindowIds(): List<String> =
        readableClosedWindows().filter { it.finalReason == null }.map { it.draft.windowId }

    /**
     * Signs one stored window if a known definition covers its closing time.
     * The signature carries that time, not the current one, and is made only
     * with the key the window was opened with (beid#1117).
     *
     * The order of the writes is the point. The record comes first, because a
     * signed window without it can be sent to the wrong operator. The stored
     * window goes last, after its observation and its row are on the disk. A
     * crash or a failed write in between therefore leaves the window unsigned
     * or signed, and never both or neither. A window that has an observation
     * is not signed again.
     *
     * Called for one window at a time, so that a new detection never waits
     * for more than one signature.
     */
    @Synchronized
    internal fun signClosedWindow(windowId: String): ClosedWindowStep = try {
        val window = closedWindowStore.load(windowId)?.takeIf { it.finalReason == null }
        if (window == null) ClosedWindowStep.Kept else signStoredWindow(window)
    } catch (error: IOException) {
        writeWarnings.warn(RecordWriteKind.CLOSED_WINDOW, error)
        ClosedWindowStep.Kept
    }

    private fun signStoredWindow(window: ClosedUnsignedWindow): ClosedWindowStep {
        val draft = window.draft
        val observedAt = window.observedAtEpochSeconds
        val storedDigest = durableArtifactDigestFor(draft.windowId)
        if (storedDigest != null) return finishClosedWindow(draft.windowId, storedDigest)

        // A failed signature can leave the covering definition and its operator
        // on disk. A fresh process has no in-memory definitions yet.
        val recorded = recordedDefinition(draft.windowId)?.takeIf { it.covers(observedAt) }
        val definition = recorded ?: knownDefinition(draft.eventIdHex, observedAt, draft.eventDefinitionDigestHex)
        if (definition == null) {
            val now = windowObservedAtEpochSeconds(nowEpochSeconds())
            if (!isDefinitionQuestionDue(observedAt, lastQuestionEndedAt[draft.windowId], now)) {
                return ClosedWindowStep.Kept
            }
            return ClosedWindowStep.NeedsDefinition(
                WindowDefinitionQuestion(draft.windowId, draft.eventIdHex, observedAt),
            )
        }
        // The two catches hold nothing but the calls into Barnard, which
        // declares no exception type. A key that cannot be used now can be
        // usable later.
        val observerHex = try {
            cryptography.unchangedEventSigningPublicKeyHex(draft.eventCode, draft.eventSigningPublicKeyHex)
        } catch (_: Exception) {
            return ClosedWindowStep.Kept
        }
        if (observerHex == null) return neverSign(window, "signing_key_changed")
        val prepared = preparedObservation(draft, definition.digestHex, observedAt, observerHex)
            ?: return neverSign(window, "not_signable")
        // Before the signature, so that a failed write costs no second one.
        // A definition read from disk has no operator attached. Rewriting
        // its record would erase the operator already stored there.
        if (recorded == null && !recordDefinitionForSigning(draft.windowId, draft.eventIdHex, definition)) {
            return ClosedWindowStep.Kept
        }
        val signature = try {
            cryptography.signWindowReport(draft.eventCode, prepared.signatureStructure.toByteArray())
        } catch (_: Exception) {
            return ClosedWindowStep.Kept
        }
        val signed = try {
            prepared.signWithCompactSignatureHex(signature.r.toHex(), signature.s.toHex())
        } catch (_: InvalidObservationSignatureException) {
            // The key changed between the comparison and the signature.
            return neverSign(window, "signing_key_changed")
        }
        return finishClosedWindow(draft.windowId, persistSigned(draft.windowId, signed))
    }

    private fun finishClosedWindow(windowId: String, digest: String): ClosedWindowStep {
        windowSaves.recover(setOf(windowId))
        val closed = closeUnsentWindow(ledger, windowId, digest)
        if (closed.errorCode == "unknown_window_id") {
            // A start of the app in between has dropped the open row, because
            // the window had no observation then.
            apply(openUnsentWindow(ledger, windowId))
            apply(closeUnsentWindow(ledger, windowId, digest))
        } else {
            apply(closed)
        }
        removeFinishedWindow(windowId)
        return ClosedWindowStep.Signed
    }

    /**
     * The observation and the ledger row are what counts now. A stored window
     * that cannot be deleted therefore stops neither its sending nor the
     * recovery at the start. Finishing it again later changes nothing,
     * because its row is closed with the same observation already.
     */
    private fun removeFinishedWindow(windowId: String) {
        try {
            closedWindowStore.remove(windowId)
        } catch (error: IOException) {
            writeWarnings.warn(RecordWriteKind.CLOSED_WINDOW, error)
        }
    }

    private fun neverSign(window: ClosedUnsignedWindow, reason: String): ClosedWindowStep {
        closedWindowStore.persist(checkNotNull(finalClosedUnsignedWindow(window, reason)))
        if (BuildConfig.DEBUG) logRuntimeDiagnostic("window_definition outcome=never_signed reason=$reason")
        return ClosedWindowStep.Kept
    }

    /**
     * The clock for an answer of the registry, read where the answer arrives.
     * It takes no lock, because waiting for one could carry an answer over
     * the 24 hours after which "no definition" is final.
     */
    internal fun answerTime(): Long = windowObservedAtEpochSeconds(nowEpochSeconds())

    /**
     * Learns what the registry answered to [question]. The definition can sign
     * other windows too. The answer that there is none counts only for the
     * window whose time was asked. [answeredAt] is the time from [answerTime].
     */
    @Synchronized
    internal fun receiveDefinitionAnswer(
        question: WindowDefinitionQuestion,
        configuration: SubmissionOperatorConfiguration?,
        errorCode: String?,
        answeredAt: Long,
    ) {
        val validFrom = configuration?.validFrom
        val validUntil = configuration?.validUntil
        val digestHex = configuration?.eventDefinitionDigest?.toByteArray()?.toHex()
        val decision = windowDefinitionDecision(
            observedAt = question.observedAtEpochSeconds,
            answerValidFrom = validFrom,
            answerValidUntil = validUntil,
            errorCode = errorCode,
            answeredAt = answeredAt,
        )
        if (decision.canSign && validFrom != null && validUntil != null && digestHex != null) {
            remember(question.eventIdHex, WindowDefinition(digestHex, validFrom..validUntil, configuration))
        }
        if (decision.isFinal) {
            closedWindowStore.load(question.windowId)?.let { neverSign(it, "no_definition") }
        } else if (decision.hasNoDefinition || question.windowId in lastQuestionEndedAt) {
            lastQuestionEndedAt[question.windowId] = answeredAt
        }
    }

    private fun clearCurrentWindow() {
        cancelClosingTimer()
        if (draftStored) {
            try {
                draftStore.clear()
            } catch (error: IOException) {
                writeWarnings.warn(RecordWriteKind.WINDOW_DRAFT, error)
            }
        }
        draftStored = false
        windowGivenUp = false
        enin = null
        rpids.clear()
        reporterRpid = null
        openedWindowId = null
        openedWithoutLedgerRow = false
        openedContext = null
        openedReporterRpid = null
        openedSigningPublicKeyHex = null
        recordingObserved = false
        recordingProofId = null
    }

    /**
     * ⚠️ `confirmUnsentWindowLedgerPersistence` always re-checks for a durable
     * submission ready to emit, regardless of why it was called — every
     * caller here is a writer-side concern (open/close/relaunch-reconcile),
     * none of which "mean" to touch submission state, but the shared
     * reducer's `emitDurableSubmissionIfNeeded` runs anyway and — the
     * earlier form of this method — silently discarded it if it fired.
     * Beid#525's crash-safety property depends on that emission never being
     * lost, so it is routed to [onSubmissionEmitted] as [SubmissionEmissionOrigin.UNCONFIRMED]:
     * this method cannot prove the emission is a fresh, never-POSTed attempt
     * the way [beginNextSubmissionAttempt] can prove its own is.
     */
    private fun apply(transition: UnsentWindowLedgerTransition) {
        if (transition.errorCode == LEDGER_FULL) throw LedgerFullException()
        check(transition.isSuccess) { "Shared ledger rejected transition: ${transition.errorCode}" }
        if (!transition.changed) {
            ledger = transition.ledger
            return
        }
        val revision = ledgerStore.persist(transition)
        val confirmed = confirmUnsentWindowLedgerPersistence(transition.ledger, revision)
        ledger = confirmed.ledger
        confirmed.submission?.let { onSubmissionEmitted(it, SubmissionEmissionOrigin.UNCONFIRMED) }
    }

    /**
     * Begins the next submission attempt this ledger is willing to make right
     * now, or `null` if there is nothing to do — beid#525 part 1.
     *
     * Kept deliberately separate from [apply]: the brief's flow is
     * `prepareNextUnsentWindowSubmission` → persist → confirm → **consume the
     * returned `transition.submission`**, adopting the ledger even when
     * `changed == false`. Routing this through [apply] would re-lose exactly
     * the instruction [apply]'s own doc describes losing.
     *
     * The returned submission is safe to POST directly with no prior
     * `lookupReceipt`: it was durably confirmed IN_FLIGHT inside this exact
     * `@Synchronized` call, on this live process, so nothing has had a chance
     * to POST it yet — see [SubmissionEmissionOrigin.FRESH].
     *
     * A result the ledger could not store is stored first. While that still
     * fails, nothing is chosen and nothing is sent. When the ledger has no
     * room for the next report, nothing begins either, and its window stays
     * closed and unsent.
     */
    @Synchronized
    internal fun beginNextSubmissionAttempt(nowEpochMilliseconds: Long): UnsentWindowSubmission? {
        unsavedSubmissionResult?.let { if (!applySubmissionResult(it)) return null }
        submissionStartUnsaved = false
        val prepared = prepareNextSubmission(nowEpochMilliseconds)
        if (prepared.errorCode == LEDGER_FULL) {
            writeWarnings.warn(RecordWriteKind.WINDOW_LEDGER, LedgerFullException())
            submissionStartUnsaved = true
            return null
        }
        check(prepared.isSuccess) { "Shared ledger rejected submission preparation: ${prepared.errorCode}" }
        if (!prepared.changed) {
            // `changed == false` here is never itself a submission-bearing
            // transition (only `confirmUnsentWindowLedgerPersistence` and
            // `resumeUnsentWindowSubmissionAfterRestore` ever set `.submission`)
            // — adopting the ledger is the whole job.
            ledger = prepared.ledger
            return null
        }
        val revision = try {
            ledgerStore.persist(prepared)
        } catch (error: IOException) {
            // Nothing has begun. The next drain trigger prepares it again.
            writeWarnings.warn(RecordWriteKind.WINDOW_LEDGER, error)
            submissionStartUnsaved = true
            return null
        }
        val confirmed = confirmUnsentWindowLedgerPersistence(prepared.ledger, revision)
        ledger = confirmed.ledger
        return confirmed.submission
    }

    /**
     * Whether [beginNextSubmissionAttempt] would find a report. It begins none,
     * but it first stores a result that the ledger could not take before.
     */
    @Synchronized
    internal fun hasReportToStart(nowEpochMilliseconds: Long): Boolean {
        unsavedSubmissionResult?.let { if (!applySubmissionResult(it)) return false }
        val prepared = prepareNextSubmission(nowEpochMilliseconds)
        return prepared.errorCode == LEDGER_FULL || prepared.changed
    }

    private fun prepareNextSubmission(nowEpochMilliseconds: Long) = prepareNextUnsentWindowSubmission(
        ledger = ledger,
        maximumWindowCount = 1,
        nowEpochMilliseconds = nowEpochMilliseconds,
        operatorInput = operatorInput(),
    )

    /**
     * Applies what became of a submission; `false` when it could not be
     * stored. The closing of a window can reach this inside the Bluetooth
     * handler, so a failed write stops here (beid#1114), and so does a ledger
     * without room for the result (beid#1118).
     *
     * [result] is then kept, and [beginNextSubmissionAttempt] applies it to
     * the ledger of that moment, because windows may open and close in
     * between. Until it is stored the report stays in flight, which keeps the
     * ledger from choosing this report again or any other.
     *
     * The result is kept in memory only. If the process ends first, the next
     * launch finds the report in flight, as after a crash: it asks the
     * operator for the receipt, and posts the same stored bytes only when the
     * operator answers that it has none.
     */
    private fun applySubmissionResult(result: (UnsentWindowLedger) -> UnsentWindowLedgerTransition): Boolean {
        unsavedSubmissionResult = null
        return try {
            val transition = result(ledger)
            apply(transition)
            true
        } catch (error: IOException) {
            writeWarnings.warn(RecordWriteKind.WINDOW_LEDGER, error)
            unsavedSubmissionResult = result
            false
        }
    }

    /**
     * Re-announces a durable submission this ledger already knew about
     * before this process started, if any — beid#525's "after startup
     * reconciliation completes" trigger.
     *
     * The returned submission is never safe to POST directly: it existed
     * before this process did, so a now-dead process may already have
     * POSTed it. Callers must `lookupReceipt` first — see
     * [SubmissionEmissionOrigin.UNCONFIRMED].
     */
    @Synchronized
    internal fun resumeSubmissionAfterRestore(): UnsentWindowSubmission? {
        val resumed = resumeUnsentWindowSubmissionAfterRestore(ledger)
        check(resumed.isSuccess) { "Shared ledger rejected submission resume: ${resumed.errorCode}" }
        ledger = resumed.ledger
        return resumed.submission
    }

    /** The earliest time a waiting report can start, or `null` while a report is in flight or none waits. */
    @Synchronized
    internal fun retryNotBeforeEpochMilliseconds(nowEpochMilliseconds: Long = nowEpochMillis()): Long? =
        sharedRetryNotBeforeEpochMilliseconds(ledger, operatorInput(), nowEpochMilliseconds)

    /**
     * Puts [submissionKey] back when an older report of its operator waits;
     * `true` when it must not be sent now.
     *
     * A report of which nothing was sent becomes a closed window again, and its
     * next start counts as the first. One that [mayHaveBeenSent] keeps its
     * attempts and waits like after a failure, so that its next start asks for
     * a receipt before a POST.
     *
     * When the ledger cannot store this, the report stays in flight and
     * [beginNextSubmissionAttempt] tries again, as for any other result.
     */
    @Synchronized
    internal fun putBackBehindOlderReport(
        submissionKey: String,
        mayHaveBeenSent: Boolean,
        nowEpochMilliseconds: Long,
    ): Boolean {
        val operators = operatorInput()
        if (!hasOlderWaitingReport(ledger, submissionKey, operators, nowEpochMilliseconds)) return false
        applySubmissionResult {
            if (mayHaveBeenSent) {
                markUnsentWindowSubmissionRetryable(it, submissionKey, nowEpochMilliseconds)
            } else {
                putBackUnsentWindowSubmission(it, submissionKey, operators, nowEpochMilliseconds)
            }
        }
        return true
    }

    /**
     * Puts [submissionKey] back when it belongs to an earlier build and the
     * person has not agreed to send those; `true` when nothing may be sent or
     * asked for it now (beid#951).
     *
     * A process of an earlier build may have sent it, so it keeps its attempts,
     * and its next start asks for a receipt first. A failed write is handled as
     * in [putBackBehindOlderReport].
     */
    @Synchronized
    internal fun putBackHeldReport(submissionKey: String, nowEpochMilliseconds: Long): Boolean {
        if (!isUnsentWindowSubmissionHeld(ledger, submissionKey, operatorInput())) return false
        applySubmissionResult { markUnsentWindowSubmissionRetryable(it, submissionKey, nowEpochMilliseconds) }
        return true
    }

    /** Whether unfinished windows of earlier builds exist, with or without the agreement to send them. */
    @Synchronized
    internal fun hasEarlierReports(): Boolean =
        hasHeldUnsentWindows(ledger, submissionOperatorInput(submissionRecordStore.records, holdsEarlierWindows = true))

    // A local read failure says nothing about the availability of the operator.
    private val unreadableWindows = mutableSetOf<String>()

    private fun operatorInput() =
        submissionOperatorInput(submissionRecordStore.records, !mayStartEarlierWindows(), unreadableWindows)

    /** Whether the ledger could not take the last result or the start of the next report, so that a later try is needed. */
    @Synchronized
    internal fun hasUnsavedSubmissionStep(): Boolean = unsavedSubmissionResult != null || submissionStartUnsaved

    /**
     * Records a verified acceptance for [submissionKey], keyed by
     * [acceptanceReceiptReference] — the caller must have already persisted
     * the receipt's exact bytes under that same reference before calling
     * this, per beid#525's crash-safety ordering (receipt bytes durable
     * first, then the ledger is told about the acceptance).
     */
    @Synchronized
    internal fun completeSubmissionAcceptance(submissionKey: String, acceptanceReceiptReference: String) {
        applySubmissionResult { recordUnsentWindowSubmissionAcceptance(it, submissionKey, acceptanceReceiptReference) }
    }

    /** Schedules the next attempt for [submissionKey] at a finite deadline. */
    @Synchronized
    internal fun completeSubmissionRetryable(submissionKey: String, retryNotBeforeEpochMilliseconds: Long) {
        applySubmissionResult { markUnsentWindowSubmissionRetryable(it, submissionKey, retryNotBeforeEpochMilliseconds) }
    }

    /**
     * Stops automatic submission of [submissionKey] for good — beid#525's
     * terminal failure or unresolvable configuration — so that windows closed
     * after it still drain.
     *
     * Before beid#607 this was a retry deadline of [Long.MAX_VALUE], which
     * kept the stopped report at the head and blocked every later window.
     */
    @Synchronized
    internal fun completeSubmissionTerminal(submissionKey: String) {
        applySubmissionResult { markUnsentWindowSubmissionTerminal(it, submissionKey) }
    }

    /** Loads the exact durable bytes an already-selected submission must send — never re-signed, never re-derived. */
    internal fun loadStoredObservationBytes(windowId: String, expectedDigestHex: String): ByteArray? {
        val file = observationDirectory.resolve("$windowId--$expectedDigestHex.cose")
        val bytes = try {
            if (file.exists()) file.readBytes() else null
        } catch (error: IOException) {
            synchronized(this) { unreadableWindows.add(windowId) }
            throw error
        }
        synchronized(this) { unreadableWindows.remove(windowId) }
        return bytes
    }

    private fun persistObservation(windowIdHex: String, digest: String, bytes: ByteArray) = artifactSerialization.serialized {
        if (!observationDirectory.exists() && !observationDirectory.mkdirs()) {
            throw IOException("Unable to create the observation directory")
        }
        val destination = observationDirectory.resolve("$windowIdHex--$digest.cose")
        if (destination.exists()) check(destination.readBytes().contentEquals(bytes))
        // On the storage when this returns: the draft or the stored window,
        // which is the only other copy, is deleted afterwards.
        DurableFiles.replace(destination, bytes, temporaryPrefix = "observation-")
    }

    /**
     * Writes the open window's observation set and context durably, replacing
     * whatever was there before.
     *
     * Called once when the window opens and again after every accepted
     * detection, so what is on disk is never older than the last observation
     * this process accepted. Shared rejecting any of it is a programming
     * error, not a runtime condition: the same values have already satisfied
     * `preparedObservation`, which is strictly stricter.
     *
     * A failed write is ignored. The window is signed from memory, and every
     * later write replaces the whole draft.
     */
    private fun persistDraft() {
        val draft = currentDraft() ?: return
        try {
            draftStore.persist(draft)
            draftStored = true
        } catch (error: IOException) {
            writeWarnings.warn(RecordWriteKind.WINDOW_DRAFT, error)
        }
    }

    private fun currentDraft(): WindowObservationDraft? {
        val id = openedWindowId ?: return null
        val draftContext = openedContext ?: return null
        val draftReporter = openedReporterRpid ?: return null
        val draftPublicKeyHex = openedSigningPublicKeyHex ?: return null
        val draftEnin = enin ?: return null
        val created = createWindowObservationDraft(
            windowId = id.toString().lowercase(),
            enin = draftEnin,
            eventCode = draftContext.eventCode,
            eventIdHex = draftContext.eventIdHex,
            eventDefinitionDigestHex = draftContext.eventDefinitionDigestHex,
            participantCommitmentHex = draftContext.participantCommitmentHex,
            reporterRpidHex = draftReporter,
            eventSigningPublicKeyHex = draftPublicKeyHex,
        )
        var draft = checkNotNull(created.draft) {
            "Shared rejected an open window's draft: ${created.errorCode}"
        }
        rpids.forEach { observedRpid ->
            val appended = addWindowObservationDraftRpid(draft, observedRpid)
            draft = checkNotNull(appended.draft) {
                "Shared rejected an observed RPID for the draft: ${appended.errorCode}"
            }
        }
        return draft
    }

    /**
     * Promotes a durable draft left by a previous process into a signed
     * `.cose`, then drops it. If the definition for the present time is not
     * known, the draft becomes a closed window without a signature instead,
     * and asks for its definition like any other (beid#1150).
     *
     * Everything used here comes from storage. Nothing is read from the
     * ledger, and no ledger transition is applied: this produces an artifact
     * and stops. Closing the corresponding row is [reconcileDurableArtifactsAfterRelaunch]'s
     * job, and it reaches the same answer whether or not a matching row still
     * exists. Keeping the two one-directional is what makes "the session was
     * restored" and "the evidence was restored" impossible to substitute for
     * one another.
     *
     * `finalizedAt` is the one input that is deliberately not restored — it
     * is when the report was finalized, and finalizing after a relaunch
     * genuinely happens later. It is read once here and then stays with the
     * window. Every input that describes *what was observed* is restored
     * exactly.
     *
     * Ineligible evidence and a missing or mismatched opening key are
     * quarantined. A temporary failure to use the key preserves the same
     * evidence and closing time as a missing definition (beid#1208).
     */
    private fun restoreDurableDraftEvidence() {
        val draft = draftStore.load() ?: return
        if (draft.windowId == openedWindowId?.toString()) return
        // Runs before either exit below, not duplicated at each one: a
        // durable draft with no `SubmissionRecord` at all (not merely an
        // unresolved one) is possible at more than one point in this
        // function — the crash between `persistDraft()` and
        // the write of the record in `openCurrentWindowIfEligible` is
        // one; a second crash, after this function's own `persistObservation`
        // call below made the artifact durable but before it recorded that,
        // finds that artifact on the NEXT relaunch and
        // returns right here without ever touching `submissionRecordStore`.
        // Two copies of the same guard is how the second instance escaped
        // the first fix; hoisting it here instead covers every exit this
        // function has, including the quarantine path below, where it costs
        // nothing (an artifact that is never produced never becomes
        // eligible for a submission, so an unresolved record for it is
        // simply unused, not wrong). Without this, the drain would find no
        // record, be unable to recover `eventIdHex` from
        // `UnsentWindowSubmission` (which carries none), and `hold()` would
        // call `recordTerminalFailure` on a windowId
        // `JsonRecordFileStore.updateRecord` cannot find — a silent no-op —
        // permanently and invisibly stalling every window behind this one on
        // the device. `draft.eventIdHex` is the same field already used to
        // build the observation below; no new field, no new store method.
        // The registry-lookup fallback then resolves it exactly as it does
        // for the nearby-join path. Guarded on absence, not unconditional: a
        // crash after the original open-time write already succeeded must
        // not overwrite an already-resolved record with an unresolved one.
        if (submissionRecordStore.recordFor(draft.windowId) == null) {
            submissionRecordStore.add(submissionRecord(draft.windowId, draft.eventIdHex, definition = null))
        }
        closedWindowStore.load(draft.windowId)?.let { stored ->
            // The previous process died after storing the closed window and
            // before dropping the draft. The stored one has the closing time.
            // It is stored again, because that process may have ended before
            // the folder was written.
            closedWindowStore.persist(stored)
            draftStore.clear()
            return
        }
        if (durableArtifactDigestFor(draft.windowId) != null) {
            // The previous process died after writing the artifact and before
            // dropping the draft. Signing again would produce a second
            // artifact for one window — a different `finalizedAt` means a
            // different digest, so it would not even collide — and relaunch
            // reconciliation fails closed on exactly that conflict.
            draftStore.clear()
            return
        }
        val observedAt = windowObservedAtEpochSeconds(nowEpochSeconds())
        val definition = recordedDefinition(draft.windowId)?.takeIf { it.covers(observedAt) }
        val closed = createClosedUnsignedWindow(draft, observedAt) ?: return draftStore.quarantineUnusable()

        // Only a durable closed window may take the place of this draft.
        fun defer() {
            closedWindowStore.persist(closed)
            draftStore.clear()
        }

        // Barnard declares no specific exception for an unavailable key.
        // Keep storage writes outside these catches so an I/O failure leaves
        // the draft in place for the next launch.
        val observerHex = try {
            cryptography.unchangedEventSigningPublicKeyHex(draft.eventCode, draft.eventSigningPublicKeyHex)
        } catch (_: Exception) {
            return defer()
        } ?: return draftStore.quarantineUnusable()
        val prepared = preparedObservation(
            draft, definition?.digestHex ?: draft.eventDefinitionDigestHex, observedAt, observerHex,
        ) ?: return draftStore.quarantineUnusable()
        if (definition == null) return defer()

        val signature = try {
            cryptography.signWindowReport(draft.eventCode, prepared.signatureStructure.toByteArray())
        } catch (_: Exception) {
            return defer()
        }
        val signed = try {
            prepared.signWithCompactSignatureHex(signature.r.toHex(), signature.s.toHex())
        } catch (_: InvalidObservationSignatureException) {
            // The key may have changed between the comparison and signing.
            return draftStore.quarantineUnusable()
        }
        persistSigned(draft.windowId, signed)
        draftStore.clear()
    }

    /** The definition the window was opened with and its period, or `null` in a record of an app version before beid#1150 that lacks them. */
    private fun recordedDefinition(windowId: String): WindowDefinition? {
        val record = submissionRecordStore.recordFor(windowId) ?: return null
        val digestHex = record.eventDefinitionDigestHex ?: return null
        val validFrom = record.validFrom ?: return null
        val validUntil = record.validUntil ?: return null
        // The address stays in the record, which is not written again here.
        return WindowDefinition(digestHex, validFrom..validUntil, configuration = null)
    }

    // Only a missing directory proves that no previous write reached disk.
    private fun observationFiles(): Array<File> = observationDirectory.listFiles() ?: run {
        if (Files.notExists(observationDirectory.toPath())) emptyArray()
        else throw IOException("Unable to list stored observations")
    }

    /**
     * Writes the folder before it answers with a digest. The save of that file
     * may have failed or been interrupted after its rename, and the callers
     * delete the other copy of the window.
     */
    private fun durableArtifactDigestFor(windowId: String): String? =
        observationFiles()
            .firstOrNull { it.isFile && it.name.startsWith("$windowId--") && it.extension == "cose" }
            ?.also { DurableFiles.syncDirectory(observationDirectory) }
            ?.name?.removePrefix("$windowId--")?.removeSuffix(".cose")

    /**
     * The previous process died after signing a stored window and before
     * removing it. The observation is what counts now; its row is closed by
     * the reconcile pass that follows.
     */
    private fun removeClosedWindowsWithArtifact(): MutableSet<String> {
        val closed = try {
            readableClosedWindows()
        } catch (error: IOException) {
            logRuntimeDiagnostic("closed_window outcome=cleanup_deferred type=${error.javaClass.simpleName}")
            return mutableSetOf()
        }
        closed.filter { durableArtifactDigestFor(it.draft.windowId) != null }
            .forEach { removeFinishedWindow(it.draft.windowId) }
        return closed.mapTo(mutableSetOf()) { it.draft.windowId }
    }

    private fun reconcileDurableArtifactsAfterRelaunch(saved: MutableSet<String>) {
        val recoveryInput = createUnsentWindowObservationRecoveryInput()
        recoveryInput.liveWindowId = openedWindowId?.toString()
        var previousWindowId: String? = null
        observationFiles()
            .filter { it.isFile && it.extension == "cose" }
            .sortedBy { it.name }
            .forEach { artifact ->
                val match = ARTIFACT_FILE.matchEntire(artifact.name)
                    ?: error("Invalid durable observation artifact name: ${artifact.name}")
                val (windowId, expectedDigest) = match.destructured
                val restored = restoreStoredObservation(artifact.readBytes().toHex())
                    ?: error("Invalid durable observation artifact: ${artifact.name}")
                check(restored.observationDigest.toByteArray().toHex() == expectedDigest) {
                    "Durable observation digest mismatch: ${artifact.name}"
                }
                saved.add(windowId)
                if (!addPersistedUnsentWindowObservationForRecovery(recoveryInput, windowId, expectedDigest)) {
                    // Names are validated and sorted by UUID. A rejected new UUID
                    // means the recovery input itself is full. Never reconcile a prefix.
                    check(previousWindowId != windowId) {
                        "Conflicting durable observation recovery input: ${artifact.name}"
                    }
                    throw LedgerFullException()
                }
                previousWindowId = windowId
            }
        apply(reconcileUnsentWindowLedgerAfterRelaunch(ledger, recoveryInput))
    }

    /** Compared by identity: each arming is a timer of its own. */
    private class ClosingTimer(val windowEndEpochMillis: Long, val completedAtEpochMillis: Long) {
        var cancel: (() -> Unit)? = null
    }

    private companion object {
        /** The shared ledger's error code when a change does not fit into it. */
        const val LEDGER_FULL = "ledger_capacity_exceeded"

        val ARTIFACT_FILE = Regex("([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})--([0-9a-f]{64})\\.cose")
    }
}

private fun UUID.toHex(): String = "%016x%016x".format(mostSignificantBits, leastSignificantBits)

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }

/** A change of the ledger that does not fit into it is handled like one that cannot be written. */
private class LedgerFullException : IOException()

/** Canonical-file commits are independent of session artifacts. */
private class ObservationFileSerialization : StoreWriteSerialization {
    private val lock = Any()
    override fun <T> serialized(action: () -> T): T = synchronized(lock, action)
}
