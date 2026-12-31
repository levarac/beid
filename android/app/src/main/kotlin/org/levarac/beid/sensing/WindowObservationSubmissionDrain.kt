package org.levarac.beid.sensing

import android.util.Log
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import org.levarac.beid.persistence.SubmissionRecord
import org.levarac.beid.persistence.SubmissionRecordStore
import org.levarac.beid.shared.report.UnsentWindowSubmission
import org.levarac.parallax.submission.AcceptanceReceipt
import org.levarac.parallax.submission.FailedSubmissionDisposition
import org.levarac.parallax.submission.StoredObservationV1
import org.levarac.parallax.submission.SubmissionClient
import org.levarac.parallax.submission.SubmissionOperatorConfiguration
import org.levarac.parallax.submission.SubmissionResult
import org.levarac.parallax.submission.failedSubmissionDisposition
import org.levarac.parallax.submission.restoreStoredObservation
import org.levarac.parallax.submission.restoreSubmissionOperatorConfiguration
import org.levarac.parallax.submission.storedObservationDefinition
import org.levarac.parallax.submission.submissionEstablishesSendTime
import org.levarac.parallax.submission.savedSubmissionWaitEpochMilliseconds
import org.levarac.parallax.submission.submissionRetryAfterEpochMilliseconds
import org.levarac.parallax.submission.submissionRetryDelaySeconds
import org.levarac.parallax.submission.submissionRetryDeadlineMillis

/** Preserves whether a registry lookup produced usable evidence, failed transiently, or failed closed. */
internal sealed interface SubmissionConfigurationResolution {
    data class Resolved(val configuration: SubmissionOperatorConfiguration) : SubmissionConfigurationResolution

    data class RetryableFailure(val errorCode: String?) : SubmissionConfigurationResolution

    data class PermanentlyUnusable(val errorCode: String?) : SubmissionConfigurationResolution
}

/**
 * beid#525's drain: the missing half of Android's writer
 * (`WindowObservationAccumulator` → `UnsentWindowLedgerStore`). Signed,
 * durable observations accumulate on disk; this class is what actually POSTs
 * them.
 *
 * Owned one-per-process alongside [WindowObservationAccumulator], sharing its
 * ledger — [WindowObservationRuntimeOwner.acquire] constructs both together.
 * Every ledger-touching call this class makes (via [WindowObservationAccumulator.beginNextSubmissionAttempt],
 * [WindowObservationAccumulator.resumeSubmissionAfterRestore],
 * [WindowObservationAccumulator.completeSubmissionAcceptance],
 * [WindowObservationAccumulator.completeSubmissionRetryable]) is
 * `@Synchronized` on that same accumulator instance, so the ledger mutation
 * that decides "is a submission already in flight" is atomic with the
 * writer's own window open/close — the reducer's own IN_FLIGHT status is
 * what makes a duplicate trigger a safe no-op, not any lock this class holds
 * itself. The lock is never held across the network call below: each
 * `@Synchronized` accumulator method returns before [client] is ever touched,
 * and the completion callback re-enters a fresh `@Synchronized` call to apply
 * the result.
 */
internal class WindowObservationSubmissionDrain(
    private val accumulator: WindowObservationAccumulator,
    private val submissionRecordStore: SubmissionRecordStore,
    private val client: SubmissionClient,
    private val nowEpochMilliseconds: () -> Long,
    private val allowInsecureLoopbackForTests: Boolean = false,
    /**
     * Test-only crash boundary: returning `false` abandons processing right
     * after a verified operator acceptance, before anything about it is
     * persisted — exactly like a process death between the POST completing
     * and the receipt being written. Mirrors iOS's
     * `ReportSubmissionRuntime.receiptPersistenceGate`.
     */
    private val receiptPersistenceGate: () -> Boolean = { true },
    /** Without its permission no operator is contacted (beid#951). */
    private val sending: ReportSending,
    /**
     * A fresh, independent way to resolve a configuration by event id when
     * the window's own persisted record has none — beid#525's nearby-join
     * gap. A missing resolver means "no such capability". A present resolver
     * must keep a transient registry outage separate from permanently
     * unusable evidence so the durable report is not held forever.
     *
     * Shaped around [SubmissionOperatorConfiguration] rather than the
     * shared module's `EventDefinitionContext`/`EventDefinitionResolution`
     * on purpose: both of those have `internal` constructors in `:shared`
     * and cannot be faked from `:app` tests, exactly the constraint that
     * shaped iOS's own `EventDefinitionContextProvider` /
     * `VerifiedSubmissionDefinition` seam
     * (`ios/Beid/Sensing/ReportSubmissionRuntime.swift`). Production wires
     * this to a real registry read (`WindowObservationRuntimeOwner.acquire`);
     * a test can inject a fake that returns a configuration built with the
     * public `createSubmissionOperatorConfiguration(...)` factory.
     */
    private val configurationResolver: SubmissionConfigurationResolver? = null,
    private val retryScheduler: RetryScheduler? = null,
    /** See [start]. Returns at once; the question runs on a thread of its own. */
    private val askForDefinitions: () -> Unit = {},
) {
    @Volatile private var closed = false

    // A held window no longer sets a ledger timer, but its operator's wait
    // still applies to any other window allowed to send to that origin.
    // Check each saved time against the clock at send time before taking the maximum.
    private val operatorDeadlines = mutableMapOf<String, MutableList<Long>>().apply {
        for (record in submissionRecordStore.records) {
            val deadline = record.retryAfterEpochMilliseconds ?: continue
            val origin = record.submissionEndpoint?.let(::submissionOperatorOrigin) ?: continue
            getOrPut(origin) { mutableListOf() }.add(deadline)
        }
    }

    /** The one timer, for the earliest retry of all operators. Guarded by [accumulator]'s monitor. */
    private var scheduledRetry: RetryHandle? = null

    /** See [WindowObservationSubmissionDrain]'s `configurationResolver` doc. */
    fun interface SubmissionConfigurationResolver {
        /** Asks for the definition in force at [observedAtEpochSeconds], the time in the signed observation. */
        fun resolve(
            eventIdHex: String,
            observedAtEpochSeconds: Long,
            completion: (SubmissionConfigurationResolution) -> Unit,
        )
    }

    fun interface RetryHandle { fun cancel() }

    fun interface RetryScheduler {
        fun schedule(delayMillis: Long, task: () -> Unit): RetryHandle

        fun close() = Unit
    }

    /** Ask about unsigned windows without starting a report when the ledger is full. */
    fun requestDefinitions() {
        if (!closed) askForDefinitions()
    }

    /**
     * A window with a ledger row has closed, the
     * app comes to the foreground or has started. On these occasions, and
     * when [drain] sends a report again, closed windows without a signature
     * ask for their definition (beid#1150). The question comes first here
     * because it does not depend on a report that can be sent.
     */
    fun start(mayAsk: Boolean = true) {
        if (closed) return
        askForDefinitions()
        startNextReport(hasAsked = true, mayAsk = mayAsk)
    }

    /**
     * Starts the next report that is due, or plans the timer.
     *
     * Every result of a report also ends here, whether it was accepted,
     * stopped or has to wait, so a report that waits for one operator is not
     * forgotten while others are sent (beid#1118). A result by itself is no
     * occasion to ask the registry for definitions. A report that is sent
     * again is one, whether the timer or a result started it.
     */
    fun drain() = startNextReport(hasAsked = false)

    /** [hasAsked] keeps one occasion from asking twice. */
    private fun startNextReport(hasAsked: Boolean, mayAsk: Boolean = true) {
        if (closed) return
        synchronized(accumulator) { sending.earlierObservationsExist(accumulator.hasEarlierReports()) }
        val now = nowEpochMilliseconds()
        if (!sending.isAllowed) {
            if (accumulator.hasReportToStart(now)) {
                // A delayed close respects the answer given for its recording.
                // reportWaits also checks the current session's choice.
                if (mayAsk) sending.reportWaits()
            } else planRetry(now)
            return
        }
        val submission = accumulator.beginNextSubmissionAttempt(now)
        if (submission != null) {
            if (!hasAsked && submission.attempt > 1) askForDefinitions()
            handle(submission, SubmissionEmissionOrigin.FRESH)
        } else {
            planRetry(now)
        }
    }

    fun close() {
        synchronized(accumulator) {
            closed = true
            scheduledRetry?.cancel()
            scheduledRetry = null
        }
        retryScheduler?.close()
    }

    /**
     * beid#525's "after startup reconciliation completes" trigger. Must run
     * after [WindowObservationAccumulator.recoverAfterRelaunch], never
     * before — see that method's doc.
     */
    fun resumeAfterRestore() {
        accumulator.resumeSubmissionAfterRestore()?.let { handle(it, SubmissionEmissionOrigin.UNCONFIRMED) }
        // Independent of whatever the line above found: relaunch
        // reconciliation may have made windows durable that were never
        // selected into a report at all before the crash, and those are
        // ordinary fresh work, not a resume. This also restores the timer
        // from the stored retry times.
        start()
    }

    /**
     * Replaces the timer with one for the earliest stored retry time, after
     * [drain] found nothing to start at [now].
     *
     * While a report is in flight there is no time to wait for: its result
     * calls [drain] again. The ledger is read and the timer replaced under
     * one lock, so the last call always plans from the latest state.
     */
    private fun planRetry(now: Long) {
        synchronized(accumulator) {
            scheduledRetry?.cancel()
            scheduledRetry = null
            if (closed) return
            val deadline = accumulator.retryNotBeforeEpochMilliseconds(now)
            val delay = when {
                // Also without a waiting report: nothing else may start the queue again.
                accumulator.hasUnsavedSubmissionStep() -> RETRY_BACKOFF_MILLIS
                deadline == null -> return
                deadline > now -> deadline - now
                // It became due after [now]. Do not try again at once.
                else -> RETRY_BACKOFF_MILLIS
            }
            scheduledRetry = retryScheduler?.schedule(delay) { drain() }
        }
    }

    /** [WindowObservationAccumulator]'s sink for a submission its own writer-side ledger writes coincidentally surfaced. */
    fun receiveEmittedSubmission(submission: UnsentWindowSubmission, origin: SubmissionEmissionOrigin) {
        if (closed) return
        handle(submission, origin)
    }

    private fun handle(submission: UnsentWindowSubmission, origin: SubmissionEmissionOrigin) {
        val windowId = checkNotNull(submission.windowIdAt(0)) {
            "A submission with maximumWindowCount=1 must name its one window"
        }
        val digestHex = checkNotNull(submission.observationReferenceAt(0)) {
            "A submission with maximumWindowCount=1 must name its one observation reference"
        }
        // Every report passes here, also one that an earlier build left in
        // flight. A held one asks neither the registry nor the operator.
        if (accumulator.putBackHeldReport(submission.submissionKey, nowEpochMilliseconds())) {
            drain()
            return
        }
        if (!persistSubmissionRecord(submission.submissionKey, windowId, "observation_digest") {
                submissionRecordStore.recordObservationDigest(windowId, digestHex)
            }) return

        val record = submissionRecordStore.recordFor(windowId)
        val configuration = record?.let(::restoreConfiguration)
        if (configuration != null) {
            // The last process may have ended after it stored a configuration
            // from the registry and before it put the report back. The stored
            // state does not show whether anything was sent.
            if (origin == SubmissionEmissionOrigin.UNCONFIRMED &&
                putBackBehindOlderReport(submission, mayHaveBeenSent = true)
            ) return
            val stored = storedObservationOrHold(submission, windowId, digestHex) ?: return
            proceedWithConfiguration(submission, origin, windowId, stored, configuration)
            return
        }

        val eventIdHex = record?.eventIdHex
        val resolver = configurationResolver
        if (eventIdHex == null || resolver == null) {
            hold(submission.submissionKey, windowId, record?.unresolvedReason ?: "no submission record for window $windowId")
            return
        }
        // The window was signed without knowing its operator, because the
        // server could not be learned at the join. Only the definition that
        // the signed observation names may tell where to send it (beid#525,
        // beid#1150), so the question is for the time in those bytes and not
        // for the current time.
        val stored = storedObservationOrHold(submission, windowId, digestHex) ?: return
        val signed = storedObservationDefinition(stored)
        if (signed == null) {
            hold(submission.submissionKey, windowId, "stored observation bytes for window $windowId name no Event Definition")
            return
        }
        resolver.resolve(eventIdHex, signed.observedAtEpochSeconds) { resolution ->
            when (resolution) {
                is SubmissionConfigurationResolution.RetryableFailure -> {
                    logSubmissionOutcome("registry retry needed for window $windowId: ${resolution.errorCode}")
                    waitAndContinue(submission.submissionKey)
                }

                is SubmissionConfigurationResolution.PermanentlyUnusable -> {
                    hold(
                        submission.submissionKey,
                        windowId,
                        "registry lookup for event $eventIdHex produced no usable Event Definition: ${resolution.errorCode}",
                    )
                }

                is SubmissionConfigurationResolution.Resolved -> {
                    val resolved = resolution.configuration
                    // A window is signed with the definition in force at its
                    // own time, and an event has one definition for a time.
                    // Another digest therefore means an observation of an app
                    // version before beid#1150, which signed with the
                    // definition of the join also after its period. It
                    // must not go to the operator of another definition, and
                    // it is never signed again.
                    if (resolved.eventDefinitionDigest?.toByteArray()?.toLowercaseHex() != signed.eventDefinitionDigestHex) {
                        hold(
                            submission.submissionKey,
                            windowId,
                            "the definition in force at the time of window $windowId is not the one it was signed with",
                        )
                        return@resolve
                    }
                    if (!persistSubmissionRecord(submission.submissionKey, windowId, "configuration") {
                        submissionRecordStore.recordResolvedConfiguration(
                            windowId = windowId,
                            submissionEndpoint = resolved.submissionEndpoint,
                            receiptPublicKeyHex = resolved.receiptPublicKey.toByteArray().toLowercaseHex(),
                            operatorIdHex = resolved.operatorId.toByteArray().toLowercaseHex(),
                            eventDefinitionDigestHex = resolved.eventDefinitionDigest?.toByteArray()?.toLowercaseHex(),
                            validFrom = resolved.validFrom,
                            validUntil = resolved.validUntil,
                        )
                    }) return@resolve
                    // Only now is the operator known. An older report may
                    // already wait for it (beid#1118). Nothing was sent for
                    // this one: a POST needs the configuration just stored.
                    if (putBackBehindOlderReport(submission, mayHaveBeenSent = false)) return@resolve
                    proceedWithConfiguration(submission, origin, windowId, stored, resolved)
                }
            }
        }
    }

    /** `true` when an older report of the same operator waits. This one is then not sent, and the drain goes on. */
    private fun putBackBehindOlderReport(submission: UnsentWindowSubmission, mayHaveBeenSent: Boolean): Boolean {
        val isPutBack = accumulator.putBackBehindOlderReport(
            submission.submissionKey,
            mayHaveBeenSent,
            nowEpochMilliseconds(),
        )
        if (isPutBack) drain()
        return isPutBack
    }

    private fun storedObservationOrHold(
        submission: UnsentWindowSubmission,
        windowId: String,
        digestHex: String,
    ): StoredObservationV1? {
        val storedBytes = try {
            accumulator.loadStoredObservationBytes(windowId, digestHex)
        } catch (_: IOException) {
            // Keep the first 30 s wait. The shared curve starts at 2 s, so its
            // sixth step (32–64 s) is the first wholly beyond that wait.
            val delay = if (submission.attempt == 1) RETRY_BACKOFF_MILLIS else {
                val step = submission.attempt.coerceAtMost(5) + 4
                (submissionRetryDelaySeconds(step, kotlin.random.Random.nextDouble()) * 1_000).toLong()
            }
            waitAndContinue(submission.submissionKey, delayMillis = delay)
            return null
        }
        if (storedBytes == null) {
            hold(submission.submissionKey, windowId, "missing durable observation bytes for window $windowId")
            return null
        }
        // Never re-signed, never re-derived — beid#525 part 3. This is the
        // exact bytes `closeCurrentWindow` wrote, reloaded and re-verified
        // against the digest the ledger already committed to.
        val restored = restoreStoredObservation(storedBytes.toLowercaseHex())
        if (restored == null || restored.observationDigest.toByteArray().toLowercaseHex() != digestHex) {
            hold(submission.submissionKey, windowId, "stored observation bytes for window $windowId failed digest verification")
            return null
        }
        return restored
    }

    private fun proceedWithConfiguration(
        submission: UnsentWindowSubmission,
        origin: SubmissionEmissionOrigin,
        windowId: String,
        stored: StoredObservationV1,
        configuration: SubmissionOperatorConfiguration,
    ) {
        val now = nowEpochMilliseconds()
        val deadline = submissionOperatorOrigin(configuration.submissionEndpoint)?.let(operatorDeadlines::get)
            ?.maxOfOrNull { savedSubmissionWaitEpochMilliseconds(it, now) }
        if (deadline != null && now < deadline) {
            accumulator.completeSubmissionRetryable(submission.submissionKey, deadline)
            drain()
            return
        }
        // beid#525 part 4: attempt 1 fresh off `beginNextSubmissionAttempt`
        // has never had a chance to reach the operator in this or any other
        // process. Anything else — a resumed/coincidental emission, or a
        // retry attempt this same process minted after a prior failure —
        // must look up before posting again.
        val lookupFirst = origin == SubmissionEmissionOrigin.UNCONFIRMED || submission.attempt > 1
        val hasStarted = sending.whileAllowed(isFromEarlierBuild(windowId)) {
            if (lookupFirst) {
                client.lookupReceipt(stored, configuration) { result ->
                    onLookupResult(result, submission, windowId, stored, configuration)
                }
            } else {
                post(stored, configuration, submission, windowId)
            }
        }
        if (!hasStarted) waitForPermission(submission.submissionKey)
    }

    private fun onLookupResult(
        result: SubmissionResult,
        submission: UnsentWindowSubmission,
        windowId: String,
        stored: StoredObservationV1,
        configuration: SubmissionOperatorConfiguration,
    ) {
        val receipt = result.receipt
        if (result.isSuccess && receipt != null) {
            // The receipt says nothing about when a POST delivered the report.
            acceptAndContinue(receipt, submission, windowId, sentAtEpochMilliseconds = null)
            return
        }
        if (result.errorCode == "receipt_not_found") {
            // The only condition that permits sending the same bytes again —
            // beid#525's crash-safety requirement.
            val hasStarted = sending.whileAllowed(isFromEarlierBuild(windowId)) {
                post(stored, configuration, submission, windowId)
            }
            // The permission has ended during the lookup.
            if (!hasStarted) waitForPermission(submission.submissionKey)
            return
        }
        dispatchFailure(result, submission, windowId)
    }

    private fun isFromEarlierBuild(windowId: String): Boolean =
        submissionRecordStore.recordFor(windowId)?.openedByAskingBuild != true

    /** Every POST starts here, so that each one has its own time, read just before it (beid#1138). */
    private fun post(
        stored: StoredObservationV1,
        configuration: SubmissionOperatorConfiguration,
        submission: UnsentWindowSubmission,
        windowId: String,
    ) {
        val postedAtEpochMilliseconds = nowEpochMilliseconds()
        client.submit(stored, configuration) { result ->
            onSubmitResult(result, submission, windowId, postedAtEpochMilliseconds)
        }
    }

    private fun onSubmitResult(
        result: SubmissionResult,
        submission: UnsentWindowSubmission,
        windowId: String,
        postedAtEpochMilliseconds: Long,
    ) {
        val receipt = result.receipt
        if (result.isSuccess && receipt != null) {
            if (!receiptPersistenceGate()) {
                // Simulated crash: the operator accepted it, but nothing
                // about that reaches disk from here. The ledger is left
                // exactly as durably IN_FLIGHT as it already was.
                return
            }
            acceptAndContinue(
                receipt,
                submission,
                windowId,
                sentAtEpochMilliseconds = postedAtEpochMilliseconds.takeIf { submissionEstablishesSendTime(result) },
            )
            return
        }
        dispatchFailure(result, submission, windowId)
    }

    /** Persists the receipt's exact bytes FIRST, then tells the ledger — beid#525's ordering requirement. */
    private fun acceptAndContinue(
        receipt: AcceptanceReceipt,
        submission: UnsentWindowSubmission,
        windowId: String,
        sentAtEpochMilliseconds: Long?,
    ) {
        if (!persistSubmissionRecord(submission.submissionKey, windowId, "acceptance") {
            submissionRecordStore.recordAcceptance(
                windowId,
                receipt.signedBytes.toByteArray().toLowercaseHex(),
                sentAtEpochMilliseconds,
            )
        }) return
        accumulator.completeSubmissionAcceptance(submission.submissionKey, acceptanceReceiptReference = windowId)
        drain()
    }

    private fun dispatchFailure(result: SubmissionResult, submission: UnsentWindowSubmission, windowId: String) {
        // Without an answer the operator has refused nothing, so the report
        // stays and waits (beid#783).
        val disposition = failedSubmissionDisposition(result.isRetryable, result.statusCode, result.errorCode)
        if (disposition == FailedSubmissionDisposition.RETRY) {
            logSubmissionOutcome("retry needed for window $windowId: ${result.errorCode}")
            val now = nowEpochMilliseconds()
            val deadline = submissionRetryAfterEpochMilliseconds(result, now)
            if (deadline > 0) {
                val endpoint = submissionRecordStore.recordFor(windowId)?.submissionEndpoint
                endpoint?.let(::submissionOperatorOrigin)?.let { operatorDeadlines[it] = mutableListOf(deadline) }
                val saved = try {
                    submissionRecordStore.recordRetryAfter(windowId, deadline)
                } catch (_: IOException) {
                    false
                }
                if (!saved) logSubmissionOutcome("unable to store operator wait for window $windowId")
            }
            waitAndContinue(submission.submissionKey, now, deadline)
        } else {
            if (!persistSubmissionRecord(submission.submissionKey, windowId, "terminal_failure") {
                submissionRecordStore.recordTerminalFailure(windowId, result.errorCode ?: "submission_failed")
            }) return
            accumulator.completeSubmissionTerminal(submission.submissionKey)
            logSubmissionOutcome("stopped automatic submission for window $windowId: ${result.errorCode}")
            // A stopped report holds nothing back; the next durable window is
            // ordinary fresh work (beid#607).
            drain()
        }
    }

    /** Save the wait for this operator and continue with the others. */
    private fun waitAndContinue(
        submissionKey: String,
        now: Long = nowEpochMilliseconds(),
        operatorDeadline: Long = 0L,
        delayMillis: Long = RETRY_BACKOFF_MILLIS,
    ) {
        val deadline = submissionRetryDeadlineMillis(now + delayMillis, operatorDeadline)
        accumulator.completeSubmissionRetryable(submissionKey, deadline)
        drain()
    }

    /**
     * Puts back a report that was already chosen when the permission was
     * missing: after a restart, or when it ended in between. The report is due
     * at once, and its next start looks up a receipt before a POST.
     */
    private fun waitForPermission(submissionKey: String) {
        accumulator.completeSubmissionRetryable(submissionKey, nowEpochMilliseconds())
        drain()
    }

    /** An artifact whose configuration or stored bytes cannot be trusted is held, never guessed at — beid#525 part 2. */
    private fun hold(submissionKey: String, windowId: String, reason: String) {
        if (!persistSubmissionRecord(submissionKey, windowId, "hold") {
            submissionRecordStore.recordTerminalFailure(windowId, "invalid_configuration")
        }) return
        accumulator.completeSubmissionTerminal(submissionKey)
        logSubmissionOutcome("held window $windowId: $reason")
        // Held means this window is never sent; it does not mean the windows
        // closed after it are never sent (beid#607).
        drain()
    }

    /** Missing/suspended records and disk failures cannot stand in for a durable write. */
    private fun persistSubmissionRecord(
        submissionKey: String,
        windowId: String,
        operation: String,
        write: () -> Boolean,
    ): Boolean {
        val persisted = try {
            write()
        } catch (_: IOException) {
            false
        }
        if (persisted) return true
        val detail = if (submissionRecordStore.recordFor(windowId) == null) {
            "record_missing"
        } else {
            "write_failed"
        }
        logSubmissionOutcome("record_persistence_failed operation=$operation detail=$detail window=$windowId")
        // Keep the report unacknowledged. A later attempt performs receipt
        // lookup before posting, including when the operator already accepted
        // the bytes whose receipt could not be saved locally.
        waitAndContinue(submissionKey)
        return false
    }

    private fun restoreConfiguration(record: SubmissionRecord): SubmissionOperatorConfiguration? {
        val endpoint = record.submissionEndpoint ?: return null
        val receiptPublicKeyHex = record.receiptPublicKeyHex ?: return null
        return restoreSubmissionOperatorConfiguration(
            endpoint = endpoint,
            receiptPublicKeyHex = receiptPublicKeyHex,
            operatorIdHex = record.operatorIdHex,
            eventIdHex = record.eventIdHex,
            eventDefinitionDigestHex = record.eventDefinitionDigestHex,
            validFrom = record.validFrom,
            validUntil = record.validUntil,
            allowInsecureLoopbackForTests = allowInsecureLoopbackForTests,
        )
    }

    private fun logSubmissionOutcome(message: String) {
        try {
            Log.w(TAG, message)
        } catch (_: RuntimeException) {
            // No logger available (plain JVM test) — nothing to report it to.
        }
    }

    private companion object {
        const val TAG = "BeidSubmissionDrain"

        /**
         * Fixed backoff for a retryable failure (TIMEOUT/RATE_LIMITED/
         * SERVER_ERROR). beid#525 does not specify a backoff policy beyond
         * "never retry forever" for terminal failures; a constant is the
         * simplest thing that satisfies "stop and surface the reason" for
         * the retryable case without inventing an untested exponential
         * schedule this issue does not ask for.
         */
        const val RETRY_BACKOFF_MILLIS = 30_000L
    }
}

/** Process-scoped timer used by the Android runtime; daemon thread avoids pinning test JVMs. */
internal class DefaultSubmissionRetryScheduler : WindowObservationSubmissionDrain.RetryScheduler {
    private val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "beid-submission-retry").apply { isDaemon = true }
    }

    override fun schedule(delayMillis: Long, task: () -> Unit): WindowObservationSubmissionDrain.RetryHandle {
        val future: ScheduledFuture<*> = executor.schedule(task, delayMillis, TimeUnit.MILLISECONDS)
        return WindowObservationSubmissionDrain.RetryHandle { future.cancel(false) }
    }

    override fun close() {
        executor.shutdownNow()
    }
}
