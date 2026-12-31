package org.levarac.parallax.venue

/** How long an interrupted broadcast waits after a check that got no answer. */
private const val VENUE_RECHECK_WAIT_SECONDS = 30L

/** A read from a different source gives no answer about the pack at the expected source. */
public fun venueRegistryUnavailable(code: String?): Boolean =
    code == "registryUnavailable" || code == "registry_unavailable" || code == "registry_source_mismatch"

/**
 * How many seconds the app waits before it checks a blocked pack again by itself,
 * or null when it does not.
 *
 * - An unavailable registry says nothing about the pack. A broadcast that was
 *   started and not refused since is checked again after 30 seconds, or at
 *   [endsAtUnixSeconds] when that is earlier. From that time on it is not.
 * - `notStarted` names the time of its next check, [recheckAtUnixSeconds]. That
 *   time can pass while the check runs. A started broadcast is then checked again
 *   after a second, and a pack that was only loaded is not.
 * - Any other code, or none, is an answer that time does not change.
 *
 * A wait is never shorter than a second, so that a check does not start the next
 * one at once.
 *
 * The app keeps the timer, the check and the radio. It ends the wait when the
 * operator stops the broadcast.
 *
 * iOS decides the same in `VenueSignedServingViewModel.scheduleRecheckIfNeeded`
 * and does not call this function yet.
 *
 * @param blockCode [VenueCurrentLeaseDecision.blockCode], [VenueBundleIdentityCheck.failureCode],
 *   `registryUnavailable`
 *   when the check got no answer, or null when the pack was refused without a code.
 * @param recheckAtUnixSeconds [VenueCurrentLeaseDecision.recheckAtUnixSeconds].
 * @param broadcastWasStarted whether the operator started the broadcast and has
 *   not stopped it. It stays true while the broadcast is interrupted.
 * @param packWasRefused whether a check since the last permit has refused the pack.
 * @param endsAtUnixSeconds the first second in which the pack can no longer be
 *   broadcast, or null when that is not known.
 * @param nowUnixSeconds null when the clock cannot be read. The 30 seconds need no clock.
 */
public fun venueRecheckWaitSeconds(
    blockCode: String?,
    recheckAtUnixSeconds: Long?,
    broadcastWasStarted: Boolean,
    packWasRefused: Boolean,
    endsAtUnixSeconds: Long?,
    nowUnixSeconds: Long?,
): Long? = when {
    venueRegistryUnavailable(blockCode) -> {
        val untilTheEnd = if (endsAtUnixSeconds == null || nowUnixSeconds == null) {
            VENUE_RECHECK_WAIT_SECONDS
        } else {
            endsAtUnixSeconds - nowUnixSeconds
        }
        if (!broadcastWasStarted || packWasRefused || untilTheEnd <= 0) {
            null
        } else {
            minOf(VENUE_RECHECK_WAIT_SECONDS, untilTheEnd)
        }
    }
    blockCode == "notStarted" -> {
        if (recheckAtUnixSeconds == null || nowUnixSeconds == null) {
            null
        } else {
            val untilTheStart = recheckAtUnixSeconds - nowUnixSeconds
            if (untilTheStart > 0 || broadcastWasStarted) maxOf(1L, untilTheStart) else null
        }
    }
    else -> null
}
