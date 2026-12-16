package org.levarac.beid.shared.sensing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A literal pins the public default independently of native callers.
 * The scan reducer also retains its separate, explicitly higher-threshold tests.
 */
class EventConfirmThresholdTest {

    @Test
    fun defaultThresholdIsOne() {
        assertEquals(1, defaultEventConfirmThreshold)
    }

    @Test
    fun zeroPeersDoesNotConfirmAndFirstCoPresentPeerStartsRecording() {
        val confirmedWithoutPeers = shouldConfirmScanEvent(
            coPresentDeviceCount = 0,
            distinctDeviceCount = 0,
            eventConfirmThreshold = defaultEventConfirmThreshold,
        )
        assertFalse(confirmedWithoutPeers)

        val firstDetection = applyScanDetection(
            currentPhase = ScanPhaseKind.SENSING,
            coPresentDeviceCount = 1,
            distinctDeviceCount = 0,
            distinctDeviceCountChanged = false,
            eventConfirmThreshold = defaultEventConfirmThreshold,
        )
        assertTrue(firstDetection.transitionedToEventFound)
        assertTrue(firstDetection.confirmedEvent)
        assertEquals(ScanPhaseKind.RECORDING, firstDetection.resultingPhase)
    }
}
