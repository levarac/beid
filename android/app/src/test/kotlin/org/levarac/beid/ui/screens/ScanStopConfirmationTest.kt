package org.levarac.beid.ui.screens

import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.levarac.beid.sensing.EventJoinSession
import org.levarac.beid.sensing.EventJoinUiState
import org.levarac.beid.sensing.ScanEventSession
import org.levarac.beid.sensing.ScanPhase

@OptIn(ExperimentalCoroutinesApi::class)
class ScanStopConfirmationTest {
    private val main = StandardTestDispatcher()
    private val event = ScanEventSession("ABC123")
    private val fake = FakeEventJoinSession(EventJoinUiState.Sensing(ScanPhase.Recording(event, 3)))
    private var proofId: UUID? = UUID.randomUUID()
    private val session = object : EventJoinSession by fake {
        override val currentProofId get() = proofId
    }

    private fun model() = EventJoinViewModel(session)

    @BeforeTest fun setUp() = Dispatchers.setMain(main)
    @AfterTest fun tearDown() = Dispatchers.resetMain()

    @Test fun externalIdleClearsPendingConfirmation() {
        val model = model()
        model.requestScanClose()
        main.scheduler.runCurrent()
        fake.emit(EventJoinUiState.Idle)
        main.scheduler.runCurrent()
        assertNull(model.uiState.value.stopConfirmation)
        assertEquals(0, fake.leaveEventCallCount)
    }

    @Test fun differentEventClearsPendingConfirmation() {
        val model = model()
        model.requestScanClose()
        main.scheduler.runCurrent()
        fake.emit(EventJoinUiState.Sensing(ScanPhase.Recording(ScanEventSession("OTHER"), 3)))
        main.scheduler.runCurrent()
        assertNull(model.uiState.value.stopConfirmation)
        model.confirmStopSensing()
        assertEquals(0, fake.leaveEventCallCount)
    }

    @Test fun newProofForSameEventClearsPendingConfirmation() {
        val model = model()
        model.requestScanClose()
        main.scheduler.runCurrent()
        proofId = UUID.randomUUID()
        fake.emit(EventJoinUiState.Sensing(ScanPhase.Recording(event, 4)))
        main.scheduler.runCurrent()
        assertNull(model.uiState.value.stopConfirmation)
    }

    // MARK: - when a Stop asks

    private fun modelIn(phase: ScanPhase, record: UUID?): EventJoinViewModel {
        proofId = record
        fake.emit(EventJoinUiState.Sensing(phase))
        return model().also { main.scheduler.runCurrent() }
    }

    @Test fun waitingForTheFirstDetectionEndsAtOnce() {
        val model = modelIn(ScanPhase.Sensing, record = null)
        model.requestScanClose()
        assertNull(model.uiState.value.stopConfirmation)
        assertEquals(1, fake.leaveEventCallCount)
    }

    @Test fun afterADetectionAStopAsksAlsoWithoutARecord() {
        for (phase in listOf(ScanPhase.EventFound(event), ScanPhase.Recording(event, 1), ScanPhase.SignalLost(event, 1))) {
            val model = modelIn(phase, record = null)
            model.requestScanClose()
            assertEquals(false, model.uiState.value.stopConfirmation?.hasRecord, "$phase")
        }
        assertEquals(0, fake.leaveEventCallCount)
    }

    @Test fun afterADetectionAStopAsksAboutTheRecord() {
        for (phase in listOf(ScanPhase.EventFound(event), ScanPhase.Recording(event, 1), ScanPhase.SignalLost(event, 1))) {
            val model = modelIn(phase, record = UUID.randomUUID())
            model.requestScanClose()
            assertEquals(true, model.uiState.value.stopConfirmation?.hasRecord, "$phase")
        }
        assertEquals(0, fake.leaveEventCallCount)
    }

    // MARK: - whether the answer still applies

    @Test fun aRecordCreatedWhileTheQuestionIsOpenDoesNotTakeTheStopAway() {
        val model = modelIn(ScanPhase.EventFound(event), record = null)
        model.requestScanClose()
        proofId = UUID.randomUUID()
        fake.emit(EventJoinUiState.Sensing(ScanPhase.Recording(event, 1)))
        main.scheduler.runCurrent()
        assertNotNull(model.uiState.value.stopConfirmation, "the question stays")
        model.confirmStopSensing()
        assertEquals(1, fake.leaveEventCallCount)
    }

    @Test fun aNameThatArrivesWhileTheQuestionIsOpenDoesNotTakeTheStopAway() {
        val model = modelIn(ScanPhase.Recording(event, 1), record = UUID.randomUUID())
        model.requestScanClose()
        fake.emit(EventJoinUiState.Sensing(ScanPhase.Recording(event.copy(eventName = "Community meetup"), 1)))
        main.scheduler.runCurrent()
        assertNotNull(model.uiState.value.stopConfirmation, "the question stays")
        model.confirmStopSensing()
        assertEquals(1, fake.leaveEventCallCount)
    }

    /** The session changes and the answer comes before the view model has heard of it. */
    @Test fun anAnswerAboutAnotherSessionStopsNothing() {
        val replaced = modelIn(ScanPhase.Recording(event, 1), record = UUID.randomUUID())
        replaced.requestScanClose()
        proofId = UUID.randomUUID()
        replaced.confirmStopSensing()

        val moved = modelIn(ScanPhase.Recording(event, 1), record = null)
        moved.requestScanClose()
        fake.emit(EventJoinUiState.Sensing(ScanPhase.Recording(ScanEventSession("OTHER"), 1)))
        moved.confirmStopSensing()

        val ended = modelIn(ScanPhase.Recording(event, 1), record = null)
        ended.requestScanClose()
        fake.emit(EventJoinUiState.Idle)
        ended.confirmStopSensing()

        assertEquals(0, fake.leaveEventCallCount)
    }

    @Test fun cancelKeepsTheSessionAndTheNextStopAsksAgain() {
        val model = modelIn(ScanPhase.Recording(event, 1), record = UUID.randomUUID())
        model.requestScanClose()
        model.keepSensing()
        assertNull(model.uiState.value.stopConfirmation)
        model.confirmStopSensing()
        assertEquals(0, fake.leaveEventCallCount, "a late answer to a cancelled question")
        model.requestScanClose()
        assertNotNull(model.uiState.value.stopConfirmation)
        model.confirmStopSensing()
        assertEquals(1, fake.leaveEventCallCount)
    }

    @Test fun aSecondTapOnTheAnswerStopsOnce() {
        val model = modelIn(ScanPhase.EventFound(event), record = null)
        model.requestScanClose()
        model.confirmStopSensing()
        model.confirmStopSensing()
        assertEquals(1, fake.leaveEventCallCount)
    }

    @Test fun liveDetectionAndSignalLossPreserveConfirmation() {
        val model = model()
        model.requestScanClose()
        main.scheduler.runCurrent()
        val confirmation = model.uiState.value.stopConfirmation
        fake.emit(EventJoinUiState.Sensing(ScanPhase.Recording(event, 4)))
        main.scheduler.runCurrent()
        assertEquals(confirmation, model.uiState.value.stopConfirmation)
        fake.emit(EventJoinUiState.Sensing(ScanPhase.SignalLost(event, 4)))
        main.scheduler.runCurrent()
        assertEquals(confirmation, model.uiState.value.stopConfirmation)
    }

}
