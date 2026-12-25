package org.levarac.beid.sensing

import org.levarac.beid.shared.sensing.defaultEventConfirmThreshold

/**
 * Android reads the shared threshold for starting a local recording.
 * iOS can override the shared value in DEBUG.
 */
object BeidConfig {
    // The first Android release keeps observations local, even on upgrade.
    // Before enabling delivery, require fresh consent covering any stored reports.
    internal const val observationSendingEnabled = false

    val eventConfirmThreshold: Int = defaultEventConfirmThreshold

    // Radar node signal strength (beid#722, porting iOS beid#652). Display
    // only: these shape a radius on screen and decide nothing. The values are
    // iOS's `BeidConfig.nodeSignal*`, which iOS marks UNVERIFIED ON HARDWARE;
    // they are copied, not re-chosen, so both radars move alike until a
    // device-lab measurement (beid#588) settles them for both.

    /** EMA weight per usable sample: `new = previous + alpha * (sample - previous)`. */
    const val nodeSignalSmoothingFactor: Double = 0.25

    /** Floor between radar republishes, measured on Barnard event timestamps, never a clock. */
    const val nodeSignalRedrawMinimumIntervalMillis: Long = 500

    /**
     * Exclusive upper bound for a usable RSSI sample. `0` is Barnard's
     * no-measurement sentinel and `127` the platform's unavailable marker;
     * accepting either would draw an unmeasured node at the radar's centre.
     */
    const val nodeSignalUsableUpperBoundDbm: Int = 0

    // Radar peer liveness (iOS release/1.1.0 `detectedNowTimeout` /
    // `detectedNowDimAfter`, #855/#901). Display only: the radar re-evaluates
    // them once per second from a wall clock. Recording, windows, the ledger,
    // presence and signatures never read them. Copied from iOS, which marks
    // both provisional until measured with locked iOS and Android peers.

    /** A peer leaves the radar once it has been silent this long (strict `<` keeps it). */
    const val detectedNowTimeoutMillis: Long = 300_000

    /** A retained peer is dimmed once it has been silent this long (inclusive). */
    const val detectedNowDimAfterMillis: Long = 30_000
}
