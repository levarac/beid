package org.levarac.beid.shared.report

import org.levarac.parallax.submission.savedSubmissionWaitEpochMilliseconds
import org.levarac.parallax.submission.submissionRetryRound

/**
 * Opaque shared state for unsent observation windows.
 *
 * Native callers persist snapshots and perform I/O; all ledger decisions stay
 * behind the top-level reducer functions in this package.
 */
public class UnsentWindowLedger internal constructor(
    internal val state: LedgerState,
)

/**
 * A reducer result with only concrete Swift-exportable properties.
 *
 * `changed` means that native storage must persist `snapshotText`; it does
 * not mean that `ledger` is identical when false. Persistence confirmation
 * and one-shot submission emission intentionally return `changed == false`
 * while advancing in-memory `durableRevision` or
 * `lastEmittedReportRevision`. Every successful caller must therefore adopt
 * the returned `ledger`, including the no-write path.
 */
public class UnsentWindowLedgerTransition internal constructor(
    public val ledger: UnsentWindowLedger,
    public val isSuccess: Boolean,
    public val changed: Boolean,
    public val persistenceRevision: Long,
    public val snapshotText: String?,
    public val submission: UnsentWindowSubmission?,
    public val errorCode: String?,
)

/**
 * A durable submission instruction.
 *
 * Canonical report payload construction is deferred to its facilitator-spec
 * slice (beid#108); this ledger neither defines those bytes nor makes native
 * authoritative.
 */
public class UnsentWindowSubmission internal constructor(
    public val submissionKey: String,
    public val attempt: Int,
    internal val windowIds: List<String>,
    internal val observationReferences: List<String>,
) {
    public val windowCount: Int
        get() = windowIds.size

    public fun windowIdAt(index: Int): String? = windowIds.getOrNull(index)

    public fun observationReferenceAt(index: Int): String? =
        observationReferences.getOrNull(index)
}

/** Result wrapper used by creation and, later, snapshot decoding. */
public class UnsentWindowLedgerLoadResult internal constructor(
    public val ledger: UnsentWindowLedger?,
    public val isSuccess: Boolean,
    public val persistenceRevision: Long,
    public val errorCode: String?,
)

/** Swift-exportable builder for the complete durable observation set at relaunch. */
public class UnsentWindowObservationRecoveryInput internal constructor(
    internal val observations: MutableMap<String, String> = mutableMapOf(),
) {
    /** A window opened by this process before asynchronous recovery acquired the writer lock. */
    public var liveWindowId: String? = null

    public val observationCount: Int
        get() = observations.size
}

/**
 * Names the operator of each window for one selection, and which windows may
 * start at all. The ledger stores neither, so the caller builds this anew every
 * time.
 */
public class UnsentWindowOperatorInput internal constructor(
    internal val operatorKeys: MutableMap<String, String> = mutableMapOf(),
    internal var holdsByDefault: Boolean = false,
    internal val allowedWindowIds: MutableSet<String> = mutableSetOf(),
) {
    internal fun holds(windowId: String): Boolean = holdsByDefault && windowId !in allowedWindowIds

    /** A report goes out as a whole, so one held window holds all of it. */
    internal fun holds(report: LedgerReport): Boolean = report.windowIds.any(::holds)
}

internal data class LedgerState(
    val ledgerInstanceIdHex: String,
    val revision: Long = 0L,
    val durableRevision: Long = 0L,
    val nextWindowSequence: Long = 1L,
    val nextReportSequence: Long = 1L,
    val windows: List<LedgerWindow> = emptyList(),
    val reports: List<LedgerReport> = emptyList(),
    val lastEmittedReportRevision: Long? = null,
)

internal data class LedgerWindow(
    val windowId: String,
    val openedSequence: Long,
    val closedRevision: Long? = null,
    val observationReference: String? = null,
    val reportKey: String? = null,
)

internal data class LedgerReport(
    val submissionKey: String,
    val updatedRevision: Long,
    val attempt: Int,
    val windowIds: List<String>,
    val status: LedgerReportStatus = LedgerReportStatus.IN_FLIGHT,
    val retryNotBeforeEpochMilliseconds: Long? = null,
    val acceptanceReceiptReference: String? = null,
    val inclusionReceiptReference: String? = null,
)

internal enum class LedgerReportStatus {
    IN_FLIGHT,
    RETRYABLE_FAILED,
    ACKNOWLEDGED,

    /** Automatic submission stopped for good; the report holds nothing back (beid#607). */
    TERMINAL_FAILED,
}

/**
 * The deadline builds before beid#607 wrote for a stopped report. Such rows
 * are still on devices and still decode as RETRYABLE_FAILED; they mean the
 * same thing as [LedgerReportStatus.TERMINAL_FAILED] and are never retried.
 */
private const val LEGACY_STOPPED_RETRY_NOT_BEFORE = Long.MAX_VALUE

/** A report whose automatic submission will never be attempted again. */
internal val LedgerReport.isStopped: Boolean
    get() = status == LedgerReportStatus.TERMINAL_FAILED ||
        (status == LedgerReportStatus.RETRYABLE_FAILED &&
            retryNotBeforeEpochMilliseconds == LEGACY_STOPPED_RETRY_NOT_BEFORE)

/** A report that will be attempted again. */
internal val LedgerReport.isWaitingToRetry: Boolean
    get() = status == LedgerReportStatus.RETRYABLE_FAILED && !isStopped

private val LEDGER_INSTANCE_ID = Regex("[0-9a-f]{32}")

public fun createUnsentWindowLedger(
    ledgerInstanceIdHex: String,
): UnsentWindowLedgerLoadResult {
    if (!LEDGER_INSTANCE_ID.matches(ledgerInstanceIdHex)) {
        return UnsentWindowLedgerLoadResult(
            ledger = null,
            isSuccess = false,
            persistenceRevision = 0L,
            errorCode = "invalid_ledger_instance_id",
        )
    }

    return UnsentWindowLedgerLoadResult(
        ledger = UnsentWindowLedger(
            state = LedgerState(ledgerInstanceIdHex = ledgerInstanceIdHex),
        ),
        isSuccess = true,
        persistenceRevision = 0L,
        errorCode = null,
    )
}

public fun openUnsentWindow(
    ledger: UnsentWindowLedger,
    windowId: String,
): UnsentWindowLedgerTransition {
    if (!windowId.isValidLedgerTextField()) {
        return ledger.failure("invalid_window_id")
    }
    if (ledger.state.windows.size >= MAX_LEDGER_RECORD_COUNT) {
        return ledger.failure("ledger_capacity_exceeded")
    }
    if (ledger.state.windows.any { it.windowId == windowId }) {
        return ledger.failure("duplicate_window_id")
    }

    val revision = ledger.state.revision.incrementRevisionOrNull()
        ?: return ledger.failure("ledger_capacity_exceeded")
    val nextWindowSequence = ledger.state.nextWindowSequence.incrementOrNull()
        ?: return ledger.failure("ledger_capacity_exceeded")
    val updated = ledger.state.copy(
        revision = revision,
        nextWindowSequence = nextWindowSequence,
        windows = ledger.state.windows + LedgerWindow(
            windowId = windowId,
            openedSequence = ledger.state.nextWindowSequence,
        ),
    )
    return ledger.persistenceRequired(updated)
}

public fun closeUnsentWindow(
    ledger: UnsentWindowLedger,
    windowId: String,
    persistedObservationReference: String,
): UnsentWindowLedgerTransition {
    if (!persistedObservationReference.isValidLedgerTextField()) {
        return ledger.failure("invalid_observation_reference")
    }
    val window = ledger.state.windows.firstOrNull { it.windowId == windowId }
        ?: return ledger.failure("unknown_window_id")
    if (window.closedRevision != null) {
        return if (window.observationReference == persistedObservationReference) {
            ledger.unchanged()
        } else {
            ledger.failure("observation_reference_conflict")
        }
    }

    val revision = ledger.state.revision.incrementRevisionOrNull()
        ?: return ledger.failure("ledger_capacity_exceeded")
    val updated = ledger.state.copy(
        revision = revision,
        windows = ledger.state.windows.map {
            if (it.windowId == windowId) {
                it.copy(
                    closedRevision = revision,
                    observationReference = persistedObservationReference,
                )
            } else {
                it
            }
        },
    )
    return ledger.persistenceRequired(updated)
}

public fun createUnsentWindowObservationRecoveryInput():
    UnsentWindowObservationRecoveryInput = UnsentWindowObservationRecoveryInput()

/** Adds one native-proven durable artifact without exposing a public collection. */
public fun addPersistedUnsentWindowObservationForRecovery(
    recoveryInput: UnsentWindowObservationRecoveryInput,
    windowId: String,
    persistedObservationReference: String,
): Boolean {
    if (!windowId.isValidLedgerTextField() || !persistedObservationReference.isValidLedgerTextField()) {
        return false
    }
    val existing = recoveryInput.observations[windowId]
    if (existing != null) {
        return existing == persistedObservationReference
    }
    if (recoveryInput.observations.size >= MAX_LEDGER_RECORD_COUNT) {
        return false
    }
    recoveryInput.observations[windowId] = persistedObservationReference
    return true
}

/**
 * Atomically reconciles the complete durable artifact set after relaunch.
 * Matching open windows close, unmatched open windows are discarded because
 * their in-memory observations died with the process, artifacts with no
 * matching `LedgerWindow` at all are adopted as already-closed windows
 * instead of being ignored, and conflicts with already-closed windows fail
 * closed.
 */
public fun reconcileUnsentWindowLedgerAfterRelaunch(
    ledger: UnsentWindowLedger,
    recoveryInput: UnsentWindowObservationRecoveryInput,
): UnsentWindowLedgerTransition {
    val conflict = ledger.state.windows.firstOrNull { window ->
        val recoveredReference = recoveryInput.observations[window.windowId]
        window.closedRevision != null &&
            recoveredReference != null &&
            recoveredReference != window.observationReference
    }
    if (conflict != null) {
        return ledger.failure("observation_reference_conflict")
    }
    val existingIds = ledger.state.windows.map { it.windowId }.toHashSet()
    val orphanIds = recoveryInput.observations.keys.filter { it !in existingIds }.sorted()
    val liveId = recoveryInput.liveWindowId
    if (ledger.state.windows.none { it.closedRevision == null && it.windowId != liveId } && orphanIds.isEmpty()) {
        return ledger.unchanged()
    }
    if (ledger.state.nextWindowSequence > Long.MAX_VALUE - orphanIds.size) {
        return ledger.failure("ledger_capacity_exceeded")
    }
    val nextWindowSequence = ledger.state.nextWindowSequence + orphanIds.size
    // A single recovery can allocate several sequences. The snapshot revision
    // must cover the highest one, including sequences of discarded windows.
    val revision = ledger.state.revision.incrementRevisionOrNull()
        ?.coerceAtLeast(nextWindowSequence - 1L)
        ?: return ledger.failure("ledger_capacity_exceeded")

    val matchedWindows = ledger.state.windows.mapNotNull { window ->
        if (window.closedRevision != null || window.windowId == liveId) {
            window
        } else {
            recoveryInput.observations[window.windowId]?.let { reference ->
                window.copy(
                    closedRevision = revision,
                    observationReference = reference,
                )
            }
        }
    }
    if (matchedWindows.size + orphanIds.size > MAX_LEDGER_RECORD_COUNT) {
        return ledger.failure("ledger_capacity_exceeded")
    }
    val synthesizedWindows = orphanIds.mapIndexed { offset, windowId ->
        LedgerWindow(
            windowId = windowId,
            openedSequence = ledger.state.nextWindowSequence + offset,
            closedRevision = revision,
            observationReference = recoveryInput.observations.getValue(windowId),
        )
    }
    val mergedWindows = matchedWindows + synthesizedWindows
    if (mergedWindows.map { it.windowId }.toHashSet().size != mergedWindows.size) {
        // Unreachable given orphanIds is filtered against existingIds above,
        // which itself is built from every existing window (open and
        // closed); kept as an explicit failure rather than assuming the
        // reducer's own invariant holds, per the same discipline as
        // openUnsentWindow's duplicate_window_id check.
        return ledger.failure("duplicate_window_id")
    }
    if (!ledger.reconciledSnapshotFits(recoveryInput, revision, orphanIds)) {
        return ledger.failure("ledger_capacity_exceeded")
    }
    return ledger.persistenceRequired(
        ledger.state.copy(
            revision = revision,
            nextWindowSequence = nextWindowSequence,
            windows = mergedWindows,
        ),
    )
}

public fun createUnsentWindowOperatorInput(): UnsentWindowOperatorInput = UnsentWindowOperatorInput()

/**
 * Names the operator of one window. [operatorKey] is only compared with the
 * keys of other windows. `false` when a value is empty or too long, or when
 * the window already has another key, which then stays.
 */
public fun addUnsentWindowOperator(
    operatorInput: UnsentWindowOperatorInput,
    windowId: String,
    operatorKey: String,
): Boolean {
    if (!windowId.isValidLedgerTextField() || !operatorKey.isValidLedgerTextField()) {
        return false
    }
    val existing = operatorInput.operatorKeys[windowId]
    if (existing != null) {
        return existing == operatorKey
    }
    operatorInput.operatorKeys[windowId] = operatorKey
    return true
}

/**
 * From here on, [operatorInput] holds every window that [allowUnsentWindow] does
 * not name, also one the caller knows nothing about (beid#951).
 *
 * A held window and its report do not start, and hold back nothing else. They
 * stay in the ledger as they are, and start in their old order once an input no
 * longer holds them.
 */
public fun holdUnsentWindowsByDefault(operatorInput: UnsentWindowOperatorInput) {
    operatorInput.holdsByDefault = true
}

/** Lets one window start in spite of [holdUnsentWindowsByDefault]. `false` when [windowId] is empty or too long. */
public fun allowUnsentWindow(operatorInput: UnsentWindowOperatorInput, windowId: String): Boolean {
    if (!windowId.isValidLedgerTextField()) return false
    operatorInput.allowedWindowIds += windowId
    return true
}

/**
 * Whether [operatorInput] holds a window that would otherwise be sent now or
 * later. An open window, an accepted one and a stopped one do not count.
 */
public fun hasHeldUnsentWindows(ledger: UnsentWindowLedger, operatorInput: UnsentWindowOperatorInput): Boolean {
    val reports = ledger.state.reports.associateBy { it.submissionKey }
    return ledger.state.windows.any { window ->
        val report = reports[window.reportKey]
        window.closedRevision != null &&
            operatorInput.holds(window.windowId) &&
            (report == null || (report.status != LedgerReportStatus.ACKNOWLEDGED && !report.isStopped))
    }
}

/**
 * Whether [operatorInput] holds the report, so that nothing may be sent or
 * asked for it. An in-flight one that a process left behind is put back with
 * [markUnsentWindowSubmissionRetryable], which keeps its attempts.
 */
public fun isUnsentWindowSubmissionHeld(
    ledger: UnsentWindowLedger,
    submissionKey: String,
    operatorInput: UnsentWindowOperatorInput,
): Boolean = ledger.state.reports.any { it.submissionKey == submissionKey && operatorInput.holds(it) }

/** Selects as if all windows had the same operator. */
public fun prepareNextUnsentWindowSubmission(
    ledger: UnsentWindowLedger,
    maximumWindowCount: Int,
    nowEpochMilliseconds: Long,
): UnsentWindowLedgerTransition = prepareNextUnsentWindowSubmission(
    ledger = ledger,
    maximumWindowCount = maximumWindowCount,
    nowEpochMilliseconds = nowEpochMilliseconds,
    operatorInput = createUnsentWindowOperatorInput(),
)

/**
 * Selects the next report to send, while none is in flight.
 *
 * Retries for one operator share a deadline. A newly released window
 * can start before a newer report retries. Windows that
 * [operatorInput] does not name wait for each other, as if they had one
 * operator of their own.
 *
 * A new report goes first: the oldest closed window that may start, with later
 * windows of the same operator up to [maximumWindowCount]. A waiting report
 * goes when there is no new one, the earliest time first. Its time is a
 * "not before": it can start later, but the new windows are finite, so it does
 * get its turn. The other order would let several unavailable operators keep a
 * healthy one from ever being reached.
 *
 * When the ledger has no room for a new report, a due report still starts.
 *
 * What [operatorInput] holds is left out, see [holdUnsentWindowsByDefault].
 */
public fun prepareNextUnsentWindowSubmission(
    ledger: UnsentWindowLedger,
    maximumWindowCount: Int,
    nowEpochMilliseconds: Long,
    operatorInput: UnsentWindowOperatorInput,
): UnsentWindowLedgerTransition {
    if (maximumWindowCount <= 0) {
        return ledger.failure("invalid_maximum_window_count")
    }
    if (ledger.state.reports.any { it.updatedRevision > ledger.state.durableRevision }) {
        return ledger.unchanged()
    }

    if (ledger.state.reports.any { it.status == LedgerReportStatus.IN_FLIGHT }) {
        return ledger.unchanged()
    }

    if (ledger.state.reports.any { it.isWaitingToRetry && it.retryNotBeforeEpochMilliseconds == null }) {
        return ledger.failure("invalid_retry_state")
    }

    val nextWaiting = ledger.state.nextWaitingReports(operatorInput, nowEpochMilliseconds)
    val newReport = ledger.startNewReport(maximumWindowCount, operatorInput, nextWaiting, nowEpochMilliseconds)
    if (newReport != null && newReport.isSuccess) {
        return newReport
    }
    val dueReport = nextWaiting.values
        .filter { nowEpochMilliseconds >= it.deadline }
        .minWithOrNull(
            compareBy<WaitingReport> { it.deadline }
                .thenBy(CLOSING_ORDER) { it.firstWindow },
        )
    if (dueReport != null) {
        return ledger.startRetry(dueReport.report)
    }
    return newReport ?: ledger.unchanged()
}

private val CLOSING_ORDER: Comparator<LedgerWindow> =
    compareBy<LedgerWindow> { it.closedRevision }.thenBy { it.windowId }

private class WaitingReport(val report: LedgerReport, val firstWindow: LedgerWindow, val deadline: Long) {
    val round = submissionRetryRound(report.attempt)
}

/** Changing whose turn it is must never shorten the wait for an operator. */
private fun LedgerState.nextWaitingReports(
    operatorInput: UnsentWindowOperatorInput,
    nowEpochMilliseconds: Long,
): Map<String?, WaitingReport> {
    val windowsById = windows.associateBy { it.windowId }
    return reports
        .filter { it.isWaitingToRetry && !operatorInput.holds(it) }
        .groupBy { operatorInput.operatorKeys[it.windowIds.first()] }
        .mapValues { (_, waiting) ->
            val deadline = waiting.maxOf {
                val saved = checkNotNull(it.retryNotBeforeEpochMilliseconds)
                savedSubmissionWaitEpochMilliseconds(saved, nowEpochMilliseconds)
            }
            waiting.map { WaitingReport(it, windowsById.getValue(it.windowIds.first()), deadline) }
                .minWith(compareBy<WaitingReport> { it.round }.thenBy(CLOSING_ORDER) { it.firstWindow })
        }
}

private fun LedgerWindow.isBehind(waiting: WaitingReport?, now: Long): Boolean =
    waiting != null && CLOSING_ORDER.compare(waiting.firstWindow, this) < 0 &&
        (now < waiting.deadline || waiting.round == 0)

/** `null` when no closed window may start. */
private fun UnsentWindowLedger.startNewReport(
    maximumWindowCount: Int,
    operatorInput: UnsentWindowOperatorInput,
    nextWaiting: Map<String?, WaitingReport>,
    now: Long,
): UnsentWindowLedgerTransition? {
    val operatorKeys = operatorInput.operatorKeys
    val candidates = state.windows.filter { window ->
        val closedRevision = window.closedRevision
        closedRevision != null &&
            closedRevision <= state.durableRevision &&
            window.reportKey == null &&
            !operatorInput.holds(window.windowId) &&
            !window.isBehind(nextWaiting[operatorKeys[window.windowId]], now)
    }
    val first = candidates.minWithOrNull(CLOSING_ORDER) ?: return null
    // One report goes to one operator.
    val selected = if (maximumWindowCount == 1) {
        listOf(first)
    } else {
        candidates
            .filter { operatorKeys[it.windowId] == operatorKeys[first.windowId] }
            .sortedWith(CLOSING_ORDER)
            .take(maximumWindowCount)
    }

    if (state.reports.size >= MAX_LEDGER_RECORD_COUNT) {
        return failure("ledger_capacity_exceeded")
    }
    val revision = state.revision.incrementRevisionOrNull()
        ?: return failure("ledger_capacity_exceeded")
    val nextReportSequence = state.nextReportSequence.incrementOrNull()
        ?: return failure("ledger_capacity_exceeded")
    val submissionKey = state.ledgerInstanceIdHex +
        state.nextReportSequence.toString(16).padStart(16, '0')
    val selectedIds = selected.map { it.windowId }
    val selectedIdSet = selectedIds.toHashSet()
    val updated = state.copy(
        revision = revision,
        nextReportSequence = nextReportSequence,
        windows = state.windows.map { window ->
            if (window.windowId in selectedIdSet) {
                window.copy(reportKey = submissionKey)
            } else {
                window
            }
        },
        reports = state.reports + LedgerReport(
            submissionKey = submissionKey,
            updatedRevision = revision,
            attempt = 1,
            windowIds = selectedIds,
        ),
    )
    return persistenceRequired(updated)
}

private fun UnsentWindowLedger.startRetry(dueReport: LedgerReport): UnsentWindowLedgerTransition {
    val revision = state.revision.incrementRevisionOrNull()
        ?: return failure("ledger_capacity_exceeded")
    if (dueReport.attempt == Int.MAX_VALUE) {
        return failure("ledger_capacity_exceeded")
    }
    val updated = state.copy(
        revision = revision,
        reports = state.reports.map { report ->
            if (report.submissionKey == dueReport.submissionKey) {
                report.copy(
                    updatedRevision = revision,
                    attempt = report.attempt + 1,
                    status = LedgerReportStatus.IN_FLIGHT,
                    retryNotBeforeEpochMilliseconds = null,
                )
            } else {
                report
            }
        },
    )
    return persistenceRequired(updated)
}

/** Whether an older report of the same operator waits for its retry, so that this one must not be sent now. */
public fun hasOlderWaitingReport(
    ledger: UnsentWindowLedger,
    submissionKey: String,
    operatorInput: UnsentWindowOperatorInput,
    nowEpochMilliseconds: Long = Long.MAX_VALUE,
): Boolean {
    val report = ledger.state.reports.firstOrNull { it.submissionKey == submissionKey } ?: return false
    val firstWindow = ledger.state.windows.first { it.windowId == report.windowIds.first() }
    val nextWaiting = ledger.state.nextWaitingReports(operatorInput, nowEpochMilliseconds)
    return firstWindow.isBehind(nextWaiting[operatorInput.operatorKeys[firstWindow.windowId]], nowEpochMilliseconds)
}

/**
 * Undoes the start of an in-flight report when an older report of its operator
 * waits. This happens when the operator of a window becomes known only after
 * the window was selected (beid#1118).
 *
 * The caller must not have sent anything for this report. For one that may
 * have been sent, [markUnsentWindowSubmissionRetryable] keeps the attempts,
 * which tell the caller to ask for a receipt first.
 *
 * The report is removed and its windows are closed windows without a report
 * again, so no attempt is counted and they start in closing order once the
 * older report is accepted or stopped. Without an older waiting report nothing
 * changes, and the caller goes on and sends it.
 */
public fun putBackUnsentWindowSubmission(
    ledger: UnsentWindowLedger,
    submissionKey: String,
    operatorInput: UnsentWindowOperatorInput,
    nowEpochMilliseconds: Long = Long.MAX_VALUE,
): UnsentWindowLedgerTransition {
    val report = ledger.state.reports.firstOrNull {
        it.submissionKey == submissionKey
    } ?: return ledger.failure("unknown_submission_key")
    if (report.status != LedgerReportStatus.IN_FLIGHT) {
        return ledger.failure("submission_not_in_flight")
    }
    if (report.updatedRevision > ledger.state.durableRevision) {
        return ledger.failure("submission_not_durable")
    }

    if (!hasOlderWaitingReport(ledger, submissionKey, operatorInput, nowEpochMilliseconds)) {
        return ledger.unchanged()
    }

    val revision = ledger.state.revision.incrementRevisionOrNull()
        ?: return ledger.failure("ledger_capacity_exceeded")
    val updated = ledger.state.copy(
        revision = revision,
        windows = ledger.state.windows.map { window ->
            if (window.reportKey == submissionKey) {
                window.copy(reportKey = null)
            } else {
                window
            }
        },
        reports = ledger.state.reports.filter { it.submissionKey != submissionKey },
    )
    return ledger.persistenceRequired(updated)
}

public fun markUnsentWindowSubmissionRetryable(
    ledger: UnsentWindowLedger,
    submissionKey: String,
    retryNotBeforeEpochMilliseconds: Long,
): UnsentWindowLedgerTransition {
    // A deadline that never arrives is not a retry. Stopping is stated with
    // markUnsentWindowSubmissionTerminal, which holds nothing back (beid#607).
    if (retryNotBeforeEpochMilliseconds < 0L ||
        retryNotBeforeEpochMilliseconds == LEGACY_STOPPED_RETRY_NOT_BEFORE
    ) {
        return ledger.failure("invalid_retry_not_before")
    }

    val report = ledger.state.reports.firstOrNull {
        it.submissionKey == submissionKey
    } ?: return ledger.failure("unknown_submission_key")
    if (report.status != LedgerReportStatus.IN_FLIGHT) {
        return ledger.failure("submission_not_in_flight")
    }
    if (report.updatedRevision > ledger.state.durableRevision) {
        return ledger.failure("submission_not_durable")
    }

    val revision = ledger.state.revision.incrementRevisionOrNull()
        ?: return ledger.failure("ledger_capacity_exceeded")
    val updated = ledger.state.copy(
        revision = revision,
        reports = ledger.state.reports.map { current ->
            if (current.submissionKey == submissionKey) {
                current.copy(
                    updatedRevision = revision,
                    status = LedgerReportStatus.RETRYABLE_FAILED,
                    retryNotBeforeEpochMilliseconds = retryNotBeforeEpochMilliseconds,
                )
            } else {
                current
            }
        },
    )
    return ledger.persistenceRequired(updated)
}

/**
 * Stops automatic submission of an in-flight report for good: its windows
 * are never selected or sent again, and the next closed window of its
 * operator can be selected. Native code records why, beside the ledger.
 */
public fun markUnsentWindowSubmissionTerminal(
    ledger: UnsentWindowLedger,
    submissionKey: String,
): UnsentWindowLedgerTransition {
    val report = ledger.state.reports.firstOrNull {
        it.submissionKey == submissionKey
    } ?: return ledger.failure("unknown_submission_key")
    if (report.status != LedgerReportStatus.IN_FLIGHT) {
        return ledger.failure("submission_not_in_flight")
    }
    if (report.updatedRevision > ledger.state.durableRevision) {
        return ledger.failure("submission_not_durable")
    }

    val revision = ledger.state.revision.incrementRevisionOrNull()
        ?: return ledger.failure("ledger_capacity_exceeded")
    val updated = ledger.state.copy(
        revision = revision,
        reports = ledger.state.reports.map { current ->
            if (current.submissionKey == submissionKey) {
                current.copy(
                    updatedRevision = revision,
                    status = LedgerReportStatus.TERMINAL_FAILED,
                    retryNotBeforeEpochMilliseconds = null,
                )
            } else {
                current
            }
        },
    )
    return ledger.persistenceRequired(updated)
}

public fun recordUnsentWindowSubmissionAcceptance(
    ledger: UnsentWindowLedger,
    submissionKey: String,
    persistedAcceptanceReceiptReference: String,
): UnsentWindowLedgerTransition {
    if (!persistedAcceptanceReceiptReference.isValidLedgerTextField()) {
        return ledger.failure("invalid_acceptance_receipt_reference")
    }

    val report = ledger.state.reports.firstOrNull {
        it.submissionKey == submissionKey
    } ?: return ledger.failure("unknown_submission_key")
    if (report.status == LedgerReportStatus.ACKNOWLEDGED) {
        return if (report.acceptanceReceiptReference == persistedAcceptanceReceiptReference) {
            ledger.unchanged()
        } else {
            ledger.failure("acceptance_receipt_conflict")
        }
    }
    if (report.updatedRevision > ledger.state.durableRevision) {
        return ledger.failure("submission_not_durable")
    }

    val revision = ledger.state.revision.incrementRevisionOrNull()
        ?: return ledger.failure("ledger_capacity_exceeded")
    val updated = ledger.state.copy(
        revision = revision,
        reports = ledger.state.reports.map { current ->
            if (current.submissionKey == submissionKey) {
                current.copy(
                    updatedRevision = revision,
                    status = LedgerReportStatus.ACKNOWLEDGED,
                    retryNotBeforeEpochMilliseconds = null,
                    acceptanceReceiptReference = persistedAcceptanceReceiptReference,
                )
            } else {
                current
            }
        },
    )
    return ledger.persistenceRequired(updated)
}

public fun recordUnsentWindowSubmissionInclusion(
    ledger: UnsentWindowLedger,
    submissionKey: String,
    persistedInclusionReceiptReference: String,
): UnsentWindowLedgerTransition {
    if (!persistedInclusionReceiptReference.isValidLedgerTextField()) {
        return ledger.failure("invalid_inclusion_receipt_reference")
    }

    val report = ledger.state.reports.firstOrNull {
        it.submissionKey == submissionKey
    } ?: return ledger.failure("unknown_submission_key")
    if (report.status != LedgerReportStatus.ACKNOWLEDGED) {
        return ledger.failure("submission_not_accepted")
    }
    if (report.updatedRevision > ledger.state.durableRevision) {
        return ledger.failure("submission_not_durable")
    }
    if (report.inclusionReceiptReference != null) {
        return if (report.inclusionReceiptReference == persistedInclusionReceiptReference) {
            ledger.unchanged()
        } else {
            ledger.failure("inclusion_receipt_conflict")
        }
    }

    val revision = ledger.state.revision.incrementRevisionOrNull()
        ?: return ledger.failure("ledger_capacity_exceeded")
    val updated = ledger.state.copy(
        revision = revision,
        reports = ledger.state.reports.map { current ->
            if (current.submissionKey == submissionKey) {
                current.copy(
                    updatedRevision = revision,
                    inclusionReceiptReference = persistedInclusionReceiptReference,
                )
            } else {
                current
            }
        },
    )
    return ledger.persistenceRequired(updated)
}

public fun confirmUnsentWindowLedgerPersistence(
    ledger: UnsentWindowLedger,
    revision: Long,
): UnsentWindowLedgerTransition {
    if (revision <= 0L || revision != ledger.state.revision) {
        return ledger.failure("invalid_persistence_revision")
    }
    if (revision <= ledger.state.durableRevision) {
        return ledger.unchanged()
    }

    return ledger.state
        .copy(durableRevision = revision)
        .emitDurableSubmissionIfNeeded()
}

public fun resumeUnsentWindowSubmissionAfterRestore(
    ledger: UnsentWindowLedger,
): UnsentWindowLedgerTransition = ledger.state.emitDurableSubmissionIfNeeded()

/** Answers as if all windows had the same operator. */
public fun retryNotBeforeEpochMilliseconds(ledger: UnsentWindowLedger): Long? =
    retryNotBeforeEpochMilliseconds(ledger, createUnsentWindowOperatorInput())

/**
 * Returns the earliest time at which a waiting report can start. A held report
 * and one behind an older one of its operator do not count, because their own
 * time starts nothing. `null` when none waits, and also while a report is in
 * flight: nothing can start before its result, and the caller asks again then.
 */
public fun retryNotBeforeEpochMilliseconds(
    ledger: UnsentWindowLedger,
    operatorInput: UnsentWindowOperatorInput,
    nowEpochMilliseconds: Long = Long.MAX_VALUE,
): Long? {
    if (ledger.state.reports.any { it.status == LedgerReportStatus.IN_FLIGHT }) return null
    return ledger.state.nextWaitingReports(operatorInput, nowEpochMilliseconds).values
        .map { it.deadline }
        .minOrNull()
}

private fun LedgerState.emitDurableSubmissionIfNeeded(): UnsentWindowLedgerTransition {
    val report = reports.firstOrNull {
        it.status == LedgerReportStatus.IN_FLIGHT &&
            it.updatedRevision <= durableRevision &&
            it.updatedRevision != lastEmittedReportRevision
    }
    if (report == null) {
        return UnsentWindowLedger(this).unchanged()
    }

    val emittedState = copy(lastEmittedReportRevision = report.updatedRevision)
    val windowsById = windows.associateBy { it.windowId }
    return UnsentWindowLedgerTransition(
        ledger = UnsentWindowLedger(emittedState),
        isSuccess = true,
        changed = false,
        persistenceRevision = 0L,
        snapshotText = null,
        submission = UnsentWindowSubmission(
            submissionKey = report.submissionKey,
            attempt = report.attempt,
            windowIds = report.windowIds,
            observationReferences = report.windowIds.map { windowId ->
                checkNotNull(windowsById[windowId]?.observationReference)
            },
        ),
        errorCode = null,
    )
}

private fun UnsentWindowLedger.persistenceRequired(
    updated: LedgerState,
): UnsentWindowLedgerTransition {
    val updatedLedger = UnsentWindowLedger(updated)
    val snapshotText = encodeUnsentWindowLedgerSnapshot(updatedLedger)
    if (snapshotText.encodeToByteArray().size > MAX_LEDGER_SNAPSHOT_BYTES) {
        return failure("ledger_capacity_exceeded")
    }

    return UnsentWindowLedgerTransition(
        ledger = updatedLedger,
        isSuccess = true,
        changed = true,
        persistenceRevision = updated.revision,
        snapshotText = snapshotText,
        submission = null,
        errorCode = null,
    )
}

private fun UnsentWindowLedger.unchanged(): UnsentWindowLedgerTransition =
    UnsentWindowLedgerTransition(
        ledger = this,
        isSuccess = true,
        changed = false,
        persistenceRevision = 0L,
        snapshotText = null,
        submission = null,
        errorCode = null,
    )

private fun UnsentWindowLedger.failure(errorCode: String): UnsentWindowLedgerTransition =
    UnsentWindowLedgerTransition(
        ledger = this,
        isSuccess = false,
        changed = false,
        persistenceRevision = 0L,
        snapshotText = null,
        submission = null,
        errorCode = errorCode,
    )

private fun Long.incrementOrNull(): Long? =
    if (this == Long.MAX_VALUE) null else this + 1L

/**
 * The reducer never produces `revision == Long.MAX_VALUE`; every mutating
 * transition uses this instead of the plain [incrementOrNull] for
 * `revision` specifically, so `Long.MAX_VALUE` stays permanently unreachable
 * via normal mutation. [decodeUnsentWindowLedgerSnapshot] relies on that and
 * rejects any snapshot claiming `revision == Long.MAX_VALUE` as invalid —
 * keep both in sync if either changes.
 */
private fun Long.incrementRevisionOrNull(): Long? =
    if (this >= Long.MAX_VALUE - 1L) null else this + 1L

private fun String.isValidLedgerTextField(): Boolean {
    if (isEmpty()) {
        return false
    }
    return try {
        encodeToByteArray(throwOnInvalidSequence = true).size <= MAX_LEDGER_TEXT_FIELD_BYTES
    } catch (_: Exception) {
        false
    }
}

/**
 * Prevents bulk relaunch recovery from allocating an oversized snapshot just
 * to discover the 8 MiB limit afterward. Canonical snapshots are ASCII, so
 * their character count is their UTF-8 byte count.
 */
private fun UnsentWindowLedger.reconciledSnapshotFits(
    recoveryInput: UnsentWindowObservationRecoveryInput,
    revision: Long,
    orphanIds: List<String>,
): Boolean {
    var encodedSize = encodeUnsentWindowLedgerSnapshot(this).length.toLong()
    encodedSize += revision.toString().length - state.revision.toString().length
    val resultingWindowCount = state.windows.count { window ->
        window.closedRevision != null || window.windowId == recoveryInput.liveWindowId ||
            recoveryInput.observations.containsKey(window.windowId)
    } + orphanIds.size
    encodedSize +=
        resultingWindowCount.toString().length - state.windows.size.toString().length
    val closedRevisionLength = revision.toString().length.toLong()
    state.windows.forEach { window ->
        if (window.closedRevision != null || window.windowId == recoveryInput.liveWindowId) {
            return@forEach
        }
        val recoveredReference = recoveryInput.observations[window.windowId]
        if (recoveredReference == null) {
            val windowIdBytes = window.windowId
                .encodeToByteArray(throwOnInvalidSequence = true)
                .size
                .toLong()
            encodedSize -=
                "window\t".length +
                (windowIdBytes * 2L) +
                1L +
                window.openedSequence.toString().length +
                1L +
                1L +
                1L +
                1L +
                1L
        } else {
            val referenceBytes = recoveredReference
                .encodeToByteArray(throwOnInvalidSequence = true)
                .size
                .toLong()
            encodedSize += (closedRevisionLength - 1L) + (referenceBytes * 2L - 1L)
        }
    }
    // Synthesized rows have no prior line to diff against — each is a whole
    // new "window\t..." line appended to the snapshot, always already closed
    // (never a bare "-"/"-" tail like a still-open row would encode).
    orphanIds.forEachIndexed { offset, windowId ->
        val windowIdBytes = windowId
            .encodeToByteArray(throwOnInvalidSequence = true)
            .size
            .toLong()
        val openedSequenceLength = (state.nextWindowSequence + offset).toString().length
        val referenceBytes = recoveryInput.observations.getValue(windowId)
            .encodeToByteArray(throwOnInvalidSequence = true)
            .size
            .toLong()
        encodedSize +=
            "window\t".length +
            (windowIdBytes * 2L) +
            1L +
            openedSequenceLength +
            1L +
            closedRevisionLength +
            1L +
            (referenceBytes * 2L) +
            1L
    }
    return encodedSize <= MAX_LEDGER_SNAPSHOT_BYTES.toLong()
}
