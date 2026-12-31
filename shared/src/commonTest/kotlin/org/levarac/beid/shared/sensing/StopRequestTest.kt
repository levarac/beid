package org.levarac.beid.shared.sensing

import kotlin.test.Test
import kotlin.test.assertEquals

/** iOS `AppCoordinator.requestScanClose` and the guards of `finalizeStop`. */
class StopRequestTest {
    // MARK: - whether a Stop asks

    @Test
    fun waitingForTheFirstDetectionStopsAtOnce() {
        assertEquals(StopRequest.STOP_NOW, stopRequest(ScanPhaseKind.SENSING, null))
        assertEquals(StopRequest.STOP_NOW, stopRequest(ScanPhaseKind.IDLE, null))
    }

    /** iOS decides by the phase alone; a Record id does not turn the wait into a question. */
    @Test
    fun aRecordIdDoesNotMakeTheWaitAsk() {
        assertEquals(StopRequest.STOP_NOW, stopRequest(ScanPhaseKind.SENSING, "record"))
        assertEquals(StopRequest.STOP_NOW, stopRequest(ScanPhaseKind.IDLE, "record"))
    }

    @Test
    fun afterADetectionAStopAsksAndSaysThatThereIsNoRecordYet() {
        assertEquals(StopRequest.ASK_WITHOUT_RECORD, stopRequest(ScanPhaseKind.EVENT_FOUND, null))
        assertEquals(StopRequest.ASK_WITHOUT_RECORD, stopRequest(ScanPhaseKind.RECORDING, null))
        assertEquals(StopRequest.ASK_WITHOUT_RECORD, stopRequest(ScanPhaseKind.SIGNAL_LOST, null))
    }

    @Test
    fun aStopWithARecordAsksAboutTheRecord() {
        assertEquals(StopRequest.ASK_WITH_RECORD, stopRequest(ScanPhaseKind.EVENT_FOUND, "record"))
        assertEquals(StopRequest.ASK_WITH_RECORD, stopRequest(ScanPhaseKind.RECORDING, "record"))
        assertEquals(StopRequest.ASK_WITH_RECORD, stopRequest(ScanPhaseKind.SIGNAL_LOST, "record"))
    }

    // MARK: - whether the answer still applies

    private val afterADetection = listOf(ScanPhaseKind.EVENT_FOUND, ScanPhaseKind.RECORDING, ScanPhaseKind.SIGNAL_LOST)

    @Test
    fun theSameRecordOfTheSameEventMayBeStopped() {
        for (phase in afterADetection) {
            assertEquals(true, stopStillApplies("event", "record", phase, "event", "record"), "$phase")
        }
    }

    @Test
    fun aRecordCreatedWhileTheQuestionWasOpenIsFine() {
        for (phase in afterADetection) {
            assertEquals(true, stopStillApplies("event", null, phase, "event", null), "$phase")
            assertEquals(true, stopStillApplies("event", null, phase, "event", "record"), "$phase")
        }
    }

    @Test
    fun anotherRecordOrNoneIsNotTheOneThatWasAskedAbout() {
        for (phase in afterADetection) {
            assertEquals(false, stopStillApplies("event", "record", phase, "event", "other"), "$phase")
            assertEquals(false, stopStillApplies("event", "record", phase, "event", null), "$phase")
        }
    }

    @Test
    fun anotherEventIsNeverStopped() {
        for (phase in afterADetection) {
            assertEquals(false, stopStillApplies("event", "record", phase, "other", "record"), "$phase")
            assertEquals(false, stopStillApplies("event", null, phase, "other", null), "$phase")
            assertEquals(false, stopStillApplies("event", null, phase, null, null), "$phase")
        }
    }

    /** The session that was asked about is over. */
    @Test
    fun nothingIsLeftToStopAtRestOrBeforeADetection() {
        for (phase in listOf(ScanPhaseKind.IDLE, ScanPhaseKind.SENSING)) {
            assertEquals(false, stopStillApplies("event", "record", phase, "event", "record"), "$phase")
            assertEquals(false, stopStillApplies("event", null, phase, "event", null), "$phase")
        }
    }
}
