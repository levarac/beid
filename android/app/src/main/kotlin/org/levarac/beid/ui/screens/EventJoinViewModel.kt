package org.levarac.beid.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.levarac.beid.navigation.isAtRest
import org.levarac.beid.sensing.ClockPreflightController
import org.levarac.beid.sensing.EventJoinSession
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.LiveRecordStatus
import org.levarac.beid.sensing.ScanEventSession
import org.levarac.beid.sensing.ScanPhase
import org.levarac.beid.sensing.ScanSessionMetrics
import org.levarac.beid.sensing.ScanStopResult
import org.levarac.beid.sensing.kind
import org.levarac.beid.shared.clock.ClockPreflightState
import org.levarac.beid.shared.event.EventJoinFailureReason
import org.levarac.beid.shared.event.NearbyEventSearchOutcome
import org.levarac.beid.shared.event.SuggestedEvents
import org.levarac.beid.shared.event.normalizedEventCodeOrNull
import org.levarac.beid.shared.sensing.StopRequest
import org.levarac.beid.shared.sensing.stopRequest
import org.levarac.beid.shared.sensing.stopStillApplies

/**
 * Field-level validation error shown inline under the event-code field,
 * mirroring iOS's `EventCodeEntryView.errorMessage` (`ios/Beid/Views/
 * EventCodeEntryView.swift`) — same copy, same "clear on edit" behavior.
 *
 * [JoinFailed] is produced as of beid#463, from
 * [EventJoinUiState.JoinFailed]'s reason. Before it, this class carried a note
 * saying the case had no producer because the session collapsed every
 * non-permission outcome together — which is precisely the gap acceptance
 * condition 3 names: a participant who cannot reach the network has to be told
 * that, and a screen that renders nothing at all cannot tell them anything.
 */
sealed class EventJoinFieldError {
    data object EmptyCode : EventJoinFieldError()

    /** A join that was attempted and refused. [reason] is decided in `shared/`, the copy for it is not. */
    data class JoinFailed(val reason: EventJoinFailureReason) : EventJoinFieldError()
}

/**
 * The open question "Stop sensing?" and the session it was asked about, which goes on meanwhile.
 * [hasRecord] is what was true when it was asked, so its text does not change while it is read.
 */
data class ScanStopConfirmation(val proofId: UUID?, val event: ScanEventSession, val hasRecord: Boolean)

/**
 * What the live Sensing panel shows of the running session besides its phase and
 * its radar. [evaluateMetrics] replays every observation of the session, so only
 * the panel calls it, off the main thread and at most once per second.
 */
data class LiveSession(
    val record: LiveRecordStatus = LiveRecordStatus(),
    val evaluateMetrics: () -> ScanSessionMetrics = noMetrics,
)

private val noMetrics = { ScanSessionMetrics() }

/** Everything [org.levarac.beid.ui.screens.EventJoinScreen] needs to render, combined into one flow. */
data class EventJoinScreenState(
    val eventCode: String = "",
    val fieldError: EventJoinFieldError? = null,
    val sessionState: EventJoinUiState = EventJoinUiState.Idle,
    val nearbyEventCards: List<org.levarac.beid.sensing.NearbyEventCard> = emptyList(),
    val selectedNearbyEventHashHex: String? = null,
    /**
     * The verified name of the nearby event whose join is running (iOS
     * `nowEventRegistration`). Null for a join by code, for an event without a
     * verified name, and at rest.
     */
    val joiningEventName: String? = null,
    /**
     * The verified name of the nearby event whose join was refused, until the
     * next join. Null whenever [joiningEventName] was, so a code is never named.
     */
    val refusedEventName: String? = null,
    val searchOutcome: NearbyEventSearchOutcome = NearbyEventSearchOutcome.SEARCHING,
    /** See [org.levarac.beid.sensing.EventJoinSession.nearbyEventsOmitted]. */
    val nearbyEventsOmitted: Boolean = false,
    /**
     * beid#464's device-clock preflight. `null` until the first check has an
     * answer; the notice renders only the two states the participant must be told.
     */
    val clockPreflight: ClockPreflightState? = null,
    val stopConfirmation: ScanStopConfirmation? = null,
    val liveSession: LiveSession = LiveSession(),
    /** See [EventJoinSession.scanStopResult]. */
    val scanStopResult: ScanStopResult? = null,
    /** Whether the stop screen for [scanStopResult] is still up. Always changes in one step with it. */
    val stopScreenPresented: Boolean = false,
    /** A join waits for the answer to "Send observations?" (beid#951). */
    val asksToSendBeforeJoin: Boolean = false,
    val offersPracticeEvent: Boolean = false,
)

/**
 * Presentation layer over [EventJoinSession] — owns the event-code text
 * field and its validation state, and forwards the actual join decision to
 * [session]. This is a thin layer, not a second decision-maker: what counts
 * as empty and what the canonical form is come from
 * `org.levarac.beid.shared.event.normalizedEventCodeOrNull` (beid#226,
 * DECISIONS 2026-08-20), the same `shared/` decision iOS's join path
 * applies, not a native `isBlank()`/trim/lowercase check owned here.
 */
class EventJoinViewModel(
    private val session: EventJoinSession,
    private val clockPreflight: ClockPreflightController? = null,
    loadSuggestedEvents: (suspend () -> SuggestedEvents)? = null,
    private val epochSeconds: () -> Long = { Instant.now().epochSecond },
) : ViewModel() {
    private var suggestedEvents: SuggestedEvents? = null

    /** The join that waits for the answer. It is kept here so that it survives a rotation. */
    private var joinAfterAnswer: Join? = null
    private val _uiState = MutableStateFlow(
        EventJoinScreenState(
            sessionState = session.state.value,
            liveSession = LiveSession(session.liveRecordStatus.value, session.scanSessionMetrics.value),
            // An older result is known, but its stop screen has had its turn.
            scanStopResult = session.scanStopResult.value,
        ),
    )
    val uiState: StateFlow<EventJoinScreenState> = _uiState.asStateFlow()

    private val _joinStarted = Channel<Unit>(Channel.CONFLATED)

    /**
     * One value for each nearby join handed to the session, taken by the first
     * collector: Home opens Sensing details on it. A tap whose candidate is
     * gone sends nothing, and a Home built again finds nothing left to open.
     */
    val joinStarted: Flow<Unit> = _joinStarted.receiveAsFlow()

    init {
        // Only code entry supplies a reader. Its back stack entry owns this scope
        // across rotations and cancels it when the entry is removed.
        if (loadSuggestedEvents != null) {
            viewModelScope.launch {
                val events = loadSuggestedEvents()
                suggestedEvents = events
                val offered = events.eventCodeAt(epochSeconds()) != null
                _uiState.update { it.copy(offersPracticeEvent = offered) }
            }
        }
        clockPreflight?.let { preflight ->
            viewModelScope.launch {
                preflight.state.collect { state -> _uiState.update { it.copy(clockPreflight = state) } }
            }
            viewModelScope.launch { preflight.check() }
        }
        viewModelScope.launch {
            // The code entry opens with its own view model: a refusal from before is not about its code.
            var earlierRefusal = session.state.value as? EventJoinUiState.JoinFailed
            session.state.collect { sessionState ->
                if (sessionState != earlierRefusal) earlierRefusal = null
                _uiState.update {
                    it.copy(
                        sessionState = sessionState,
                        joiningEventName = it.joiningEventName.takeUnless { sessionState.isAtRest() },
                        refusedEventName = (it.joiningEventName ?: it.refusedEventName).takeIf { sessionState.isRefusedJoin() },
                        stopConfirmation = it.stopConfirmation?.takeIf { asked -> asked.stillApplies(sessionState) },
                        // A refusal is surfaced under the field, where the code
                        // that caused it is still on screen and still editable.
                        // Any other state clears it: leaving the error visible
                        // through the next attempt would attach last attempt's
                        // explanation to this attempt's code.
                        fieldError = (sessionState as? EventJoinUiState.JoinFailed)?.takeIf { earlierRefusal == null }
                            ?.let { failed -> EventJoinFieldError.JoinFailed(failed.reason) },
                    )
                }
            }
        }
        viewModelScope.launch {
            combine(session.liveRecordStatus, session.scanSessionMetrics, ::LiveSession).collect { live ->
                _uiState.update { it.copy(liveSession = live) }
            }
        }
        viewModelScope.launch {
            session.scanStopResult.collect { result ->
                _uiState.update {
                    if (it.scanStopResult == result) {
                        it
                    } else {
                        it.copy(scanStopResult = result, stopScreenPresented = result.presentsStopScreen())
                    }
                }
            }
        }
        viewModelScope.launch {
            session.nearbyEventSearchOutcome.collect { outcome ->
                _uiState.update { it.copy(searchOutcome = outcome) }
            }
        }
        viewModelScope.launch {
            session.nearbyEventsOmitted.collect { omitted ->
                _uiState.update { it.copy(nearbyEventsOmitted = omitted) }
            }
        }
        viewModelScope.launch {
            session.nearbyEventCards.collect { cards ->
                _uiState.update {
                    val joinableCards = cards.filter { card -> card.eventIdHex != null }
                    val selectedHash = when {
                        joinableCards.isEmpty() -> null
                        joinableCards.any { card -> card.eventCodeHashHex == it.selectedNearbyEventHashHex } ->
                            it.selectedNearbyEventHashHex
                        joinableCards.size == 1 -> joinableCards.single().eventCodeHashHex
                        else -> null
                    }
                    it.copy(
                        nearbyEventCards = cards,
                        selectedNearbyEventHashHex = selectedHash,
                    )
                }
            }
        }
    }

    fun onEventCodeChanged(code: String) {
        _uiState.update { it.copy(eventCode = code, fieldError = null) }
    }

    /**
     * Fills the field from the clipboard in one action (beid#463).
     *
     * A separate entry point from [onEventCodeChanged] rather than a call into
     * it, because the thing that has to be true here is not "the field ends up
     * holding this text" but "the participant never typed it". A canonical
     * open code is 64 hex characters; the issue rules out hand-entering one as
     * a route that does not exist in practice, and a paste that went through
     * the per-keystroke path would be indistinguishable in a test from someone
     * typing it, which is exactly the claim acceptance condition 2 makes.
     *
     * Blank clipboard content is ignored rather than clearing the field: a
     * mis-tap on paste with an empty clipboard should not destroy a code the
     * participant already has in front of them.
     */
    fun onEventCodePasted(clipboardText: String?) {
        val pasted = clipboardText?.takeIf { it.isNotBlank() } ?: return
        _uiState.update { it.copy(eventCode = pasted, fieldError = null) }
    }

    // The coordinator leaves rest synchronously, before Compose can disable either button.
    private fun canSubmitCode(): Boolean = joinAfterAnswer == null && session.state.value.isAtRest()

    fun joinPracticeEvent() {
        if (!_uiState.value.offersPracticeEvent || !canSubmitCode()) return
        val code = suggestedEvents?.eventCodeAt(epochSeconds())
        if (code == null) {
            _uiState.update { it.copy(offersPracticeEvent = false) }
            return
        }
        onEventCodeChanged(code)
        submit()
    }

    fun submit() {
        if (!canSubmitCode()) return
        val code = _uiState.value.eventCode
        val normalized = normalizedEventCodeOrNull(code)
        if (normalized == null) {
            _uiState.update { it.copy(fieldError = EventJoinFieldError.EmptyCode) }
            return
        }
        askThenJoin(Join.WithCode(normalized))
    }

    fun openAppSettings() = session.openAppSettings()

    /**
     * Forwards the tapped card's stable hash, not the Event ID it was
     * rendering (beid#374). The lookup below is presentation only — it decides
     * what to select in the list — and the session re-reads the current
     * candidate itself. Whether this event may actually be joined is decided
     * there and in `shared/`, never by what this list happened to show.
     */
    fun joinNearbyEvent(eventCodeHashHex: String) {
        val card = _uiState.value.nearbyEventCards
            .firstOrNull { it.eventCodeHashHex == eventCodeHashHex }
            ?: return
        askThenJoin(Join.Nearby(eventCodeHashHex, card.verifiedEventName))
    }

    /**
     * iOS `JoinObservationChoice.ask`: joins at once when there is nothing to
     * ask. Otherwise the join waits for [answerBeforeJoin], and another Join
     * tap does nothing until then.
     */
    private fun askThenJoin(join: Join) {
        if (joinAfterAnswer != null) return
        val sending = session.reportSending
        if (sending == null || !sending.isEnabled || sending.isAllowed) {
            perform(join)
            return
        }
        joinAfterAnswer = join
        _uiState.update { it.copy(asksToSendBeforeJoin = true) }
    }

    /**
     * Joining does not depend on the answer. The session is called also when
     * the card has gone meanwhile: it checks the candidate again and explains a
     * refusal, and only its end lifts a "no" given here.
     */
    fun answerBeforeJoin(allows: Boolean) {
        val join = joinAfterAnswer ?: return
        joinAfterAnswer = null
        _uiState.update { it.copy(asksToSendBeforeJoin = false) }
        session.reportSending?.answerAtJoin(allows)
        perform(join)
    }

    /** The only place that starts a join from the app's screens. */
    private fun perform(join: Join) {
        when (join) {
            is Join.WithCode -> {
                _uiState.update { it.copy(fieldError = null) }
                session.joinEvent(join.normalizedCode)
            }

            is Join.Nearby -> {
                _uiState.update { it.copy(selectedNearbyEventHashHex = join.eventCodeHashHex) }
                // Re-read the preflight at the moment of joining: shared re-measures an
                // expired cache and catches a clock changed since the screen opened.
                clockPreflight?.let { preflight -> viewModelScope.launch { preflight.check() } }
                val wasAtRest = session.state.value.isAtRest()
                session.joinNearbyEvent(join.eventCodeHashHex)
                // The session may ignore or refuse the join at once; its name must not wait for the next one.
                if (wasAtRest) {
                    val state = session.state.value
                    _uiState.update {
                        it.copy(
                            joiningEventName = join.verifiedEventName.takeUnless { state.isAtRest() },
                            refusedEventName = join.verifiedEventName.takeIf { state.isRefusedJoin() },
                        )
                    }
                }
                _joinStarted.trySend(Unit)
            }
        }
    }

    /** The notice's "Check again": always measures, even with a valid cache. */
    fun retryClockPreflight() {
        clockPreflight?.let { preflight -> viewModelScope.launch { preflight.check(force = true) } }
    }

    fun simulateSignalLost() = session.simulateSignalLost()

    fun resumeSensing() = session.resumeSensing()

    /** The Stop button, the only way for a person to end a live session. Shared code decides whether it asks first. */
    fun requestScanClose() {
        if (_uiState.value.stopConfirmation != null) return
        val phase = session.state.value.scanPhase()
        val proofId = session.currentProofId
        val request = stopRequest(phase.kind(), proofId?.toString())
        val event = phase.eventSession()
        if (request == StopRequest.STOP_NOW || event == null) {
            session.leaveEvent()
            return
        }
        val confirmation = ScanStopConfirmation(proofId, event, hasRecord = request == StopRequest.ASK_WITH_RECORD)
        _uiState.update { it.copy(stopConfirmation = confirmation) }
    }

    /** Cancel in the question. The session goes on unchanged. */
    fun keepSensing() {
        clearStopConfirmation()
    }

    fun confirmStopSensing() {
        val snapshot = _uiState.value.stopConfirmation ?: return
        // Consume before finalizing: even a callback retained by a second tap is harmless.
        clearStopConfirmation()
        if (snapshot.stillApplies(session.state.value)) session.leaveEvent()
    }

    fun clearScanStopResult() = session.clearScanStopResult()

    /** Done on the stop screen: it goes away, and what it told stays available to Now. */
    fun finishStopScreen() {
        session.finishStopScreen()
        val result = session.scanStopResult.value
        _uiState.update { it.copy(scanStopResult = result, stopScreenPresented = false) }
    }

    private fun ScanStopResult?.presentsStopScreen(): Boolean = when (this) {
        is ScanStopResult.Sealed, is ScanStopResult.NoRecordSaved -> true
        is ScanStopResult.Stopped, null -> false
    }

    private fun clearStopConfirmation() {
        _uiState.update { it.copy(stopConfirmation = null) }
    }

    /** Reads the Record from the session at this moment: the state of the screen can be older. */
    private fun ScanStopConfirmation.stillApplies(state: EventJoinUiState): Boolean {
        val phase = state.scanPhase()
        return stopStillApplies(
            askedEventId = event.eventCode,
            askedRecordId = proofId?.toString(),
            currentPhase = phase.kind(),
            currentEventId = phase.eventSession()?.eventCode,
            currentRecordId = session.currentProofId?.toString(),
        )
    }

    private fun EventJoinUiState.scanPhase(): ScanPhase = (this as? EventJoinUiState.Sensing)?.phase ?: ScanPhase.Idle

    private fun ScanPhase.eventSession(): ScanEventSession? = when (this) {
        ScanPhase.Idle, ScanPhase.Sensing -> null
        is ScanPhase.EventFound -> session
        is ScanPhase.Recording -> session
        is ScanPhase.SignalLost -> session
    }

    private sealed interface Join {
        data class WithCode(val normalizedCode: String) : Join
        data class Nearby(val eventCodeHashHex: String, val verifiedEventName: String?) : Join
    }

    class Factory(
        private val session: EventJoinSession,
        private val clockPreflight: ClockPreflightController? = null,
        private val loadSuggestedEvents: (suspend () -> SuggestedEvents)? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            EventJoinViewModel(session, clockPreflight, loadSuggestedEvents) as T
    }
}
