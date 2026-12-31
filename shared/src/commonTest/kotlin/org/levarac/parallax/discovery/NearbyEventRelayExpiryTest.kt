package org.levarac.parallax.discovery

import org.levarac.parallax.registry.EventJoinMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * When a relayed announcement stops counting as a source (beid#1128).
 *
 * With 300-second ENINs, the relay period of an envelope that expires at
 * ENIN 10 ends at 3,000,000 ms, and at ENIN 11 at 3,300,000 ms.
 */
class NearbyEventRelayExpiryTest {
    @Test
    fun aRelayedSourceLeavesWhenItsRelayPeriodEnds() {
        val store = createNearbyEventDiscoveryStore()
        val recorded = recordEnvelope(store, "relay", hop = 1, expiresAtEnin = 10L, observedAt = 2_900_000L)

        assertTrue(recorded.acceptedHint)
        assertEquals(3_000_000L, recorded.snapshot.nextExpiryAtEpochMillis)
        assertEquals(1, refreshNearbyEventDiscovery(store, 2_999_999L).snapshot.candidateCount)

        val ended = refreshNearbyEventDiscovery(store, 3_000_000L)
        assertTrue(ended.changed)
        assertEquals(0, ended.snapshot.candidateCount)
        assertNull(ended.snapshot.nextExpiryAtEpochMillis)
    }

    @Test
    fun aDirectSourceKeepsTheCardJoinableAfterTheRelayedSourceEnds() {
        val store = createNearbyEventDiscoveryStore()
        recordEnvelope(store, "relay", hop = 2, expiresAtEnin = 10L, observedAt = 2_900_000L)
        recordEnvelope(store, "organizer", hop = 0, expiresAtEnin = 10L, observedAt = 2_950_000L)
        verifyRegistration(store)

        val ended = refreshNearbyEventDiscovery(store, 3_000_000L).snapshot
        val candidate = assertNotNull(ended.candidateAt(0))
        assertEquals(1, candidate.sourceCount)
        assertEquals("organizer", candidate.sourceAt(0)?.peripheralId)
        assertEquals(
            NearbyEventJoinEligibility.ELIGIBLE,
            nearbyCandidateJoinEligibility(ended, HASH, nowEpochSeconds = 3_000L),
        )

        assertEquals(1, refreshNearbyEventDiscovery(store, 3_249_999L).snapshot.candidateCount)
        assertEquals(0, refreshNearbyEventDiscovery(store, 3_250_000L).snapshot.candidateCount)
    }

    @Test
    fun relayedCopiesOfDifferentAnnouncementsEachEndAtTheirOwnTime() {
        val store = createNearbyEventDiscoveryStore()
        recordEnvelope(store, "relay-a", hop = 1, expiresAtEnin = 10L, observedAt = 2_900_000L)
        recordEnvelope(store, "relay-b", hop = 1, expiresAtEnin = 11L, observedAt = 2_900_000L)

        val firstEnded = refreshNearbyEventDiscovery(store, 3_000_000L).snapshot
        val candidate = assertNotNull(firstEnded.candidateAt(0))
        assertEquals(1, candidate.sourceCount)
        assertEquals("relay-b", candidate.sourceAt(0)?.peripheralId)

        // Heard again, so its age does not remove it before its relay period ends.
        recordEnvelope(store, "relay-b", hop = 1, expiresAtEnin = 11L, observedAt = 3_100_000L)
        assertEquals(1, refreshNearbyEventDiscovery(store, 3_299_999L).snapshot.candidateCount)
        assertEquals(0, refreshNearbyEventDiscovery(store, 3_300_000L).snapshot.candidateCount)
    }

    @Test
    fun expiryRestoresTheSurvivingAgreedAnnouncementAndItsName() {
        val store = createNearbyEventDiscoveryStore()
        recordEnvelope(
            store, "relay", hop = 1, expiresAtEnin = 11L, observedAt = 2_900_000L, eventDisplayName = "Longer",
        )
        verifyRegistration(store)
        val shorter = recordEnvelope(
            store, "relay", hop = 1, expiresAtEnin = 10L, observedAt = 2_950_000L,
            agreesWithRegistry = true, eventDisplayName = "Shorter",
        )
        assertEquals("030100010a", shorter.snapshot.candidateAt(0)?.rawEnvelopeContainerHex)
        assertEquals("Shorter", shorter.snapshot.candidateAt(0)?.radioVerifiedEventName)

        val ended = refreshNearbyEventDiscovery(store, 3_000_000L).snapshot
        val candidate = assertNotNull(ended.candidateAt(0))
        assertEquals(NearbyEventReceiverState.REGISTRY_VERIFIED, candidate.receiverState)
        assertEquals("030100010b", candidate.rawEnvelopeContainerHex)
        assertEquals("Longer", candidate.radioVerifiedEventName)
        assertEquals(
            NearbyEventRelayEligibility.ELIGIBLE,
            nearbyEventRelayEligibility(ended, "0b", HASH, EVENT_ID, EVENT_ID),
        )
    }

    @Test
    fun oneRelayThatPassesOnARenewedAnnouncementStaysUntilTheLaterEnd() {
        val store = createNearbyEventDiscoveryStore()
        recordEnvelope(store, "relay", hop = 1, expiresAtEnin = 10L, observedAt = 2_900_000L)
        recordEnvelope(store, "relay", hop = 1, expiresAtEnin = 11L, observedAt = 2_990_000L)
        recordEnvelope(store, "relay", hop = 1, expiresAtEnin = 10L, observedAt = 2_999_000L)

        assertEquals(1, refreshNearbyEventDiscovery(store, 3_000_000L).snapshot.candidateCount)
        recordEnvelope(store, "relay", hop = 1, expiresAtEnin = 11L, observedAt = 3_100_000L)
        assertEquals(1, refreshNearbyEventDiscovery(store, 3_299_999L).snapshot.candidateCount)
        assertEquals(0, refreshNearbyEventDiscovery(store, 3_300_000L).snapshot.candidateCount)
    }

    @Test
    fun aRelayedSourceThatIsNoLongerHeardLeavesAfter300SecondsBeforeItsRelayPeriodEnds() {
        val store = createNearbyEventDiscoveryStore()
        val recorded = recordEnvelope(store, "relay", hop = 1, expiresAtEnin = 10L, observedAt = 2_000_000L)

        assertEquals(2_300_000L, recorded.snapshot.nextExpiryAtEpochMillis)
        assertEquals(1, refreshNearbyEventDiscovery(store, 2_299_999L).snapshot.candidateCount)
        assertEquals(0, refreshNearbyEventDiscovery(store, 2_300_000L).snapshot.candidateCount)
    }

    @Test
    fun aPeripheralHeardBothWaysStaysFor300SecondsAfterItsDirectAnnouncement() {
        val store = createNearbyEventDiscoveryStore()
        recordEnvelope(store, "p", hop = 0, expiresAtEnin = 10L, observedAt = 2_900_000L)
        recordEnvelope(store, "p", hop = 1, expiresAtEnin = 10L, observedAt = 2_950_000L)

        assertEquals(1, refreshNearbyEventDiscovery(store, 3_000_000L).snapshot.candidateCount)
        assertEquals(1, refreshNearbyEventDiscovery(store, 3_199_999L).snapshot.candidateCount)
        assertEquals(0, refreshNearbyEventDiscovery(store, 3_200_000L).snapshot.candidateCount)
    }

    /** The relayed source leaves by its age here, before its relay period ends. */
    @Test
    fun aHintLeftAfterTheRelayedSourceIsNoLongerHeardIsNotJoinable() {
        val store = createNearbyEventDiscoveryStore()
        recordEnvelope(store, "relay", hop = 1, expiresAtEnin = 10L, observedAt = 2_600_000L)
        recordNearbyEventHint(store, "hint", "Event", HASH.hexBytes(), null, false, false, 2_600_000L)
        verifyRegistration(store)
        recordNearbyEventHint(store, "hint", "Event", HASH.hexBytes(), null, false, false, 2_890_000L)
        assertEquals(NearbyEventJoinEligibility.ELIGIBLE, eligibilityAt(store, 2_899_999L))

        assertEquals(NearbyEventJoinEligibility.NOT_REGISTRY_VERIFIED, eligibilityAt(store, 2_900_000L))
        assertEquals(NearbyEventJoinEligibility.NOT_REGISTRY_VERIFIED, eligibilityAt(store, 3_000_000L))
        val candidate = assertNotNull(store.snapshot.candidateAt(0))
        assertEquals(1, candidate.sourceCount)
        assertEquals("hint", candidate.sourceAt(0)?.peripheralId)
    }

    @Test
    fun anEnvelopeThatDisagreedWithTheRegistryIsNotJoinableOnceTheAgreeingOneEnds() {
        val store = createNearbyEventDiscoveryStore()
        recordEnvelope(store, "relay", hop = 1, expiresAtEnin = 10L, observedAt = 2_900_000L)
        verifyRegistration(store)
        recordEnvelope(store, "other", hop = 0, expiresAtEnin = 12L, observedAt = 2_950_000L)
        assertEquals(NearbyEventJoinEligibility.ELIGIBLE, eligibilityAt(store, 2_999_999L))

        assertEquals(NearbyEventJoinEligibility.NOT_REGISTRY_VERIFIED, eligibilityAt(store, 3_000_000L))
        val candidate = assertNotNull(store.snapshot.candidateAt(0))
        assertEquals("other", candidate.sourceAt(0)?.peripheralId)
        assertEquals(NearbyEventReceiverState.RADIO_SELF_VERIFIED, candidate.receiverState)
        assertEquals("030000010c", candidate.rawEnvelopeContainerHex)
    }

    /** The registry answered while the disagreeing envelope was the newest one. */
    @Test
    fun aDisagreementFoundWhenTheRegistryAnsweredIsRemembered() {
        val store = createNearbyEventDiscoveryStore()
        recordEnvelope(store, "other", hop = 0, expiresAtEnin = 12L, observedAt = 2_900_000L)
        verifyRegistration(store, envelopeAgrees = false)
        recordEnvelope(
            store, "relay", hop = 1, expiresAtEnin = 10L, observedAt = 2_950_000L, agreesWithRegistry = true,
        )
        assertEquals(NearbyEventJoinEligibility.ELIGIBLE, eligibilityAt(store, 2_999_999L))

        assertEquals(NearbyEventJoinEligibility.NOT_REGISTRY_VERIFIED, eligibilityAt(store, 3_000_000L))
    }

    @Test
    fun oneSourceStopsBeingJoinableWhenItsAgreeingEnvelopeEndsBeforeItsDisagreeingOne() {
        val store = createNearbyEventDiscoveryStore()
        recordEnvelope(store, "relay", hop = 1, expiresAtEnin = 10L, observedAt = 2_900_000L)
        verifyRegistration(store)
        val both = recordEnvelope(store, "relay", hop = 1, expiresAtEnin = 11L, observedAt = 2_950_000L)
        assertEquals(3_000_000L, both.snapshot.nextExpiryAtEpochMillis)
        assertEquals(NearbyEventJoinEligibility.ELIGIBLE, eligibilityAt(store, 2_999_999L))

        assertEquals(NearbyEventJoinEligibility.NOT_REGISTRY_VERIFIED, eligibilityAt(store, 3_000_000L))
        assertEquals(1, store.snapshot.candidateCount)
    }

    /**
     * When the registry answers, only the newest envelope is compared with it.
     * One that was heard earlier has not disagreed, so it keeps the event joinable.
     */
    @Test
    fun anOrganizerHeardBeforeTheRegistryAnsweredKeepsTheEventJoinable() {
        val store = createNearbyEventDiscoveryStore()
        recordEnvelope(store, "organizer", hop = 0, expiresAtEnin = 12L, observedAt = 2_900_000L)
        recordEnvelope(store, "relay", hop = 1, expiresAtEnin = 10L, observedAt = 2_950_000L)
        verifyRegistration(store)

        assertEquals(NearbyEventJoinEligibility.ELIGIBLE, eligibilityAt(store, 3_000_000L))
        assertEquals("organizer", store.snapshot.candidateAt(0)?.sourceAt(0)?.peripheralId)
        assertEquals(
            NearbyEventRelayEligibility.CONTAINER_MISMATCH,
            nearbyEventRelayEligibility(store.snapshot, "0c", HASH, EVENT_ID, EVENT_ID),
        )
    }

    @Test
    fun aLateAgreementForAnExpiredRelayCannotPromoteAnUncomparedOrganizer() {
        val store = createNearbyEventDiscoveryStore()
        recordEnvelope(store, "organizer", hop = 0, expiresAtEnin = 12L, observedAt = 2_900_000L)
        val attempt = assertNotNull(beginNearbyEventRegistryResolutionFromHex(store, HASH))
        recordEnvelope(store, "relay", hop = 1, expiresAtEnin = 10L, observedAt = 2_950_000L)
        refreshNearbyEventDiscovery(store, 3_000_000L)

        // The host retained the comparison for the most recent envelope, the expired relay.
        verifyRegistration(store, attempt = attempt)
        assertFalse(isNearbyEventRegistryResolutionAttemptActive(store, attempt))
        assertEquals(NearbyEventRegistryStatus.REGISTERED_VIA_OPERATOR_LOOKUP, store.snapshot.candidateAt(0)?.registryStatus)
        assertEquals(NearbyEventJoinEligibility.NOT_REGISTRY_VERIFIED, eligibilityAt(store, 3_000_001L))
        assertEquals("organizer", store.snapshot.candidateAt(0)?.sourceAt(0)?.peripheralId)
        assertFalse(applyNearbyEventRegistryAgreementFromHex(store, HASH, agrees = true).changed)

        recordEnvelope(
            store, "organizer", hop = 0, expiresAtEnin = 12L, observedAt = 3_000_002L, agreesWithRegistry = true,
        )
        assertEquals(NearbyEventJoinEligibility.ELIGIBLE, eligibilityAt(store, 3_000_002L))
    }

    @Test
    fun aRetryCanPromoteWhenADirectCopyOfTheComparedEnvelopeIsStillLive() {
        val store = createNearbyEventDiscoveryStore()
        recordEnvelope(store, "organizer", hop = 0, expiresAtEnin = 10L, observedAt = 2_900_000L)
        val first = assertNotNull(beginNearbyEventRegistryResolutionFromHex(store, HASH))
        completeNearbyEventRegistryResolutionFromHex(
            store, first, NearbyEventRegistryResolutionResult.LOOKUP_UNAVAILABLE, null, null, null, null, false,
        )
        refreshNearbyEventDiscovery(store, 2_900_000L)
        recordEnvelope(store, "relay", hop = 1, expiresAtEnin = 10L, observedAt = 2_950_000L)
        val retry = assertNotNull(beginNearbyEventRegistryResolutionFromHex(store, HASH))
        refreshNearbyEventDiscovery(store, 3_000_000L)

        verifyRegistration(store, attempt = retry)
        assertFalse(isNearbyEventRegistryResolutionAttemptActive(store, retry))
        assertEquals(NearbyEventJoinEligibility.ELIGIBLE, eligibilityAt(store, 3_000_001L))
    }

    /**
     * "other" is compared only when it is heard again, after the agreeing
     * source left. No source ends then, so the verdict itself has to count.
     */
    @Test
    fun aDisagreementFoundAfterTheAgreeingSourceLeftIsNotJoinable() {
        val store = createNearbyEventDiscoveryStore()
        recordEnvelope(store, "other", hop = 0, expiresAtEnin = 98L, observedAt = 2_600_000L)
        recordEnvelope(store, "organizer", hop = 0, expiresAtEnin = 99L, observedAt = 2_610_000L)
        verifyRegistration(store)
        recordNearbyEventHint(store, "other", "Event", HASH.hexBytes(), null, false, false, 2_800_000L)
        assertEquals(NearbyEventJoinEligibility.ELIGIBLE, eligibilityAt(store, 2_910_000L))
        assertEquals(1, store.snapshot.candidateAt(0)?.sourceCount)

        val compared = recordEnvelope(store, "other", hop = 0, expiresAtEnin = 98L, observedAt = 2_920_000L)
        assertEquals(
            NearbyEventReceiverState.RADIO_SELF_VERIFIED,
            compared.snapshot.candidateAt(0)?.receiverState,
        )
        assertEquals(NearbyEventJoinEligibility.NOT_REGISTRY_VERIFIED, eligibilityAt(store, 2_930_000L))
    }

    @Test
    fun aDisagreementDoesNotStopJoiningWhileAnUncomparedEnvelopeIsLeft() {
        val store = createNearbyEventDiscoveryStore()
        recordEnvelope(store, "first", hop = 0, expiresAtEnin = 97L, observedAt = 2_680_000L)
        recordEnvelope(store, "other", hop = 0, expiresAtEnin = 98L, observedAt = 2_680_000L)
        recordEnvelope(store, "relay", hop = 1, expiresAtEnin = 9L, observedAt = 2_690_000L)
        verifyRegistration(store)
        assertEquals(NearbyEventJoinEligibility.ELIGIBLE, eligibilityAt(store, 2_700_000L))

        recordEnvelope(store, "other", hop = 0, expiresAtEnin = 98L, observedAt = 2_710_000L)
        assertEquals(NearbyEventJoinEligibility.ELIGIBLE, eligibilityAt(store, 2_720_000L))

        recordEnvelope(store, "first", hop = 0, expiresAtEnin = 97L, observedAt = 2_730_000L)
        assertEquals(NearbyEventJoinEligibility.NOT_REGISTRY_VERIFIED, eligibilityAt(store, 2_740_000L))
    }

    @Test
    fun aDisagreementCoversCopiesOfTheSameSignedEnvelopeFromOtherSources() {
        val store = createNearbyEventDiscoveryStore()
        recordEnvelope(store, "other", hop = 0, expiresAtEnin = 12L, observedAt = 2_900_000L)
        recordEnvelope(store, "relay", hop = 1, expiresAtEnin = 10L, observedAt = 2_950_000L)
        verifyRegistration(store)
        assertEquals(NearbyEventJoinEligibility.ELIGIBLE, eligibilityAt(store, 3_000_000L))

        // The same signed bytes arrive with a different hop count and are now compared.
        recordEnvelope(store, "another", hop = 1, expiresAtEnin = 12L, observedAt = 3_010_000L)
        assertEquals(NearbyEventJoinEligibility.NOT_REGISTRY_VERIFIED, eligibilityAt(store, 3_010_000L))
    }

    @Test
    fun aRelayedCopyThatArrivesAfterItsRelayPeriodIsNotRecorded() {
        val store = createNearbyEventDiscoveryStore()
        val late = recordEnvelope(store, "relay", hop = 1, expiresAtEnin = 10L, observedAt = 3_000_000L)

        assertFalse(late.acceptedHint)
        assertEquals(0, late.snapshot.candidateCount)
        assertEquals(0, late.snapshot.unverifiedEnvelopeCount)
    }

    /**
     * A v1 hint is unsigned, so on its own it must not keep an event joinable
     * after the signed announcement behind it has ended.
     */
    @Test
    fun aHintLeftAfterTheRelayedSourceEndsKeepsTheCardButNotItsVerifiedTier() {
        val store = createNearbyEventDiscoveryStore()
        recordNearbyEventHint(store, "hint", "Event", HASH.hexBytes(), null, false, false, 2_900_000L)
        recordEnvelope(store, "relay", hop = 1, expiresAtEnin = 10L, observedAt = 2_900_000L)
        verifyRegistration(store)
        assertEquals(
            NearbyEventJoinEligibility.ELIGIBLE,
            nearbyCandidateJoinEligibility(store.snapshot, HASH, nowEpochSeconds = 2_900L),
        )

        val ended = refreshNearbyEventDiscovery(store, 3_000_000L).snapshot
        val candidate = assertNotNull(ended.candidateAt(0))
        assertEquals("hint", candidate.sourceAt(0)?.peripheralId)
        assertEquals(NearbyEventReceiverState.UNVERIFIED, candidate.receiverState)
        assertNull(candidate.rawEnvelopeContainer)
        assertNull(candidate.radioVerifiedEventName)
        assertEquals(
            NearbyEventJoinEligibility.NOT_REGISTRY_VERIFIED,
            nearbyCandidateJoinEligibility(ended, HASH, nowEpochSeconds = 3_000L),
        )

        val renewed = recordEnvelope(
            store, "relay", hop = 1, expiresAtEnin = 11L, observedAt = 3_010_000L, agreesWithRegistry = true,
        ).snapshot
        assertEquals(
            NearbyEventJoinEligibility.ELIGIBLE,
            nearbyCandidateJoinEligibility(renewed, HASH, nowEpochSeconds = 3_010L),
        )
    }

    @Test
    fun aRelayedCopyWithoutAComputablePeriodIsCountedAsADrop() {
        val store = createNearbyEventDiscoveryStore()
        val update = recordEnvelope(
            store, "relay", hop = 1, expiresAtEnin = 10L, observedAt = 2_900_000L, eninSeconds = 0,
        )

        assertFalse(update.acceptedHint)
        assertEquals(0, update.snapshot.candidateCount)
        assertEquals(1, update.snapshot.unverifiedEnvelopeCount)
    }

    @Test
    fun theHexEntryAppliesTheSameRelayPeriod() {
        val store = createNearbyEventDiscoveryStore()
        assertTrue(recordEnvelopeFromHex(store, HASH).acceptedHint)
        assertEquals(1, refreshNearbyEventDiscovery(store, 2_999_999L).snapshot.candidateCount)
        assertEquals(0, refreshNearbyEventDiscovery(store, 3_000_000L).snapshot.candidateCount)

        val malformed = recordEnvelopeFromHex(store, "not-hex")
        assertFalse(malformed.acceptedHint)
        assertEquals(1, malformed.snapshot.unverifiedEnvelopeCount)
    }

    private fun eligibilityAt(store: NearbyEventDiscoveryStore, nowEpochMillis: Long): NearbyEventJoinEligibility =
        nearbyCandidateJoinEligibility(
            refreshNearbyEventDiscovery(store, nowEpochMillis).snapshot,
            HASH,
            nowEpochSeconds = nowEpochMillis / 1_000L,
        )

    private fun recordEnvelope(
        store: NearbyEventDiscoveryStore,
        peripheralId: String,
        hop: Int,
        expiresAtEnin: Long,
        observedAt: Long,
        eninSeconds: Int = 300,
        agreesWithRegistry: Boolean = false,
        eventDisplayName: String = "Event",
    ): NearbyEventDiscoveryUpdate = recordNearbyEventRadioSelfVerifiedEnvelope(
        store = store,
        peripheralId = peripheralId,
        eventDisplayName = eventDisplayName,
        eventCodeHash = HASH.hexBytes(),
        rawContainer = byteArrayOf(3, hop.toByte(), 0, 1, expiresAtEnin.toByte()),
        relayHopCount = hop,
        relayExpiresAtEnin = expiresAtEnin,
        eninSeconds = eninSeconds,
        agreesWithRegistry = agreesWithRegistry,
        additionalNamesOmitted = false,
        additionalEventsOmitted = false,
        observedAtEpochMillis = observedAt,
    )

    private fun recordEnvelopeFromHex(
        store: NearbyEventDiscoveryStore,
        eventCodeHashHex: String,
    ): NearbyEventDiscoveryUpdate = recordNearbyEventRadioSelfVerifiedEnvelopeFromHex(
        store = store,
        peripheralId = "relay",
        eventDisplayName = "Event",
        eventCodeHashHex = eventCodeHashHex,
        rawContainerHex = "030100010a",
        relayHopCount = 1,
        relayExpiresAtEnin = 10L,
        eninSeconds = 300,
        agreesWithRegistry = false,
        additionalNamesOmitted = false,
        additionalEventsOmitted = false,
        observedAtEpochMillis = 2_900_000L,
    )

    private fun verifyRegistration(
        store: NearbyEventDiscoveryStore,
        envelopeAgrees: Boolean = true,
        attempt: NearbyEventRegistryResolutionAttempt = assertNotNull(beginNearbyEventRegistryResolutionFromHex(store, HASH)),
    ) {
        completeNearbyEventRegistryResolutionFromHex(
            store = store,
            attempt = attempt,
            result = NearbyEventRegistryResolutionResult.VERIFIED,
            resolvedEventIdHex = EVENT_ID,
            verifiedDefinitionJoinMode = EventJoinMode.OPEN,
            verifiedDefinitionEventIdHex = EVENT_ID,
            verifiedDefinitionEventCodeHashHex = HASH,
            envelopeAgreesWithRegistry = envelopeAgrees,
            verifiedDefinitionHashHex = "a".repeat(64),
            registryBlockHashHex = "b".repeat(64),
            verifiedDefinitionValidFromEpochSeconds = 0L,
            verifiedDefinitionValidUntilEpochSeconds = 10_000L,
        )
    }

    private companion object {
        const val EVENT_ID = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
        const val HASH = "6c86c6aac5fb24bc"
    }
}

private fun String.hexBytes(): ByteArray =
    chunked(2).map { it.toInt(16).toByte() }.toByteArray()
