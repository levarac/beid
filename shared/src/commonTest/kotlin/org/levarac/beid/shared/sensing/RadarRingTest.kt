package org.levarac.beid.shared.sensing

import kotlin.test.Test
import kotlin.test.assertEquals

/** The bands of iOS `SensingRadarViewTests.testSignalBandsLandExactlyOnTheirRings`, and their exact edges. */
class RadarRingTest {
    private fun assertRing(expected: RadarRing, vararg signals: Double?) {
        for (signal in signals) assertEquals(expected, radarRing(signal), "$signal dBm")
    }

    @Test
    fun theStrongThirdIsOnTheInnerRing() {
        assertRing(RadarRing.INNER, -0.1, -20.0, -40.0, -55.0, -59.99)
    }

    @Test
    fun theMiddleThirdStartsAtMinus60() {
        assertRing(RadarRing.MIDDLE, -60.0, -62.0, -70.0, -79.99)
    }

    @Test
    fun theWeakThirdStartsAtMinus80() {
        assertRing(RadarRing.OUTER, -80.0, -85.0, -100.0, -120.0)
    }

    @Test
    fun aDeviceWithoutAUsableMeasurementIsOnTheOuterRing() {
        assertRing(
            RadarRing.OUTER,
            null, 0.0, -0.0, 12.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
        )
    }
}
