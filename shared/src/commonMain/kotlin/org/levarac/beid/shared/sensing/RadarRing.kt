package org.levarac.beid.shared.sensing

private const val STRONG_SIGNAL_DBM = -40.0
private const val WEAK_SIGNAL_DBM = -100.0

/** One of the radar's three rings, from the middle outwards. */
public enum class RadarRing { INNER, MIDDLE, OUTER }

/**
 * The ring on which a detected device sits, by its signal strength.
 *
 * The range from -40 to -100 dBm is split into three equal bands: the strong
 * third is on the inner ring, the middle third on the middle one and the weak
 * third on the outer one. A device without a usable measurement is on the outer
 * ring. That includes 0, positive and non-finite values, so a sentinel for
 * "never measured" cannot look like a device close by.
 *
 * Both anchors are provisional and not calibrated on hardware. The ring is for
 * display only and never reaches a record or a submission.
 */
public fun radarRing(signalDbm: Double?): RadarRing {
    if (signalDbm == null || !signalDbm.isFinite() || signalDbm >= 0.0) return RadarRing.OUTER
    val fraction = (STRONG_SIGNAL_DBM - signalDbm) / (STRONG_SIGNAL_DBM - WEAK_SIGNAL_DBM)
    return when {
        fraction < 1.0 / 3.0 -> RadarRing.INNER
        fraction < 2.0 / 3.0 -> RadarRing.MIDDLE
        else -> RadarRing.OUTER
    }
}
