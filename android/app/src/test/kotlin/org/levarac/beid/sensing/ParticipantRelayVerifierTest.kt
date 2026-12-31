package org.levarac.beid.sensing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.levarac.barnard.BarnardEventDefinitionV1
import org.levarac.barnard.BarnardRelayVerification
import org.levarac.parallax.discovery.NearbyEventCandidates
import org.levarac.parallax.discovery.NearbyEventRegistryResolutionResult
import org.levarac.parallax.discovery.beginNearbyEventRegistryResolutionFromHex
import org.levarac.parallax.discovery.completeNearbyEventRegistryResolutionFromHex
import org.levarac.parallax.discovery.createNearbyEventDiscoveryStore
import org.levarac.parallax.discovery.recordNearbyEventRadioSelfVerifiedEnvelope
import org.levarac.parallax.registry.EventJoinMode

/**
 * This host's answer to spec 134 step 3 (beid#367).
 *
 * The accept case is one of many; everything else refuses. Relay puts an
 * authority-signed statement on the air from this device, so the gate is built
 * to fail closed and these tests are mostly about the refusals.
 */
class ParticipantRelayVerifierTest {
    @Test
    fun `validity end is clamped to the unsigned 32 bit boundary`() {
        for (through in listOf(4_294_967_295L, 4_294_967_296L)) {
            val result = boundaryVerification(through, 1L) as BarnardRelayVerification.RegistryVerified
            assertEquals(0L, result.validFromEnin)
            assertEquals(4_294_967_295L, result.validThroughEnin)
            assertEquals(1L, result.relayExpiresAtEnin)
        }
    }

    @Test
    fun `signed expiry at the unsigned 32 bit maximum is preserved`() {
        val result = boundaryVerification(4_294_967_295L, 4_294_967_295L)
            as BarnardRelayVerification.RegistryVerified
        assertEquals(4_294_967_295L, result.relayExpiresAtEnin)
    }

    @Test
    fun `signed expiry above the unsigned 32 bit maximum is rejected`() {
        assertEquals(
            BarnardRelayVerification.Rejected,
            boundaryVerification(4_294_967_296L, 4_294_967_296L),
        )
    }

    private fun boundaryVerification(through: Long, expiry: Long): BarnardRelayVerification =
        participantRelayVerification(
            state = gateState(joinedEventIdHex = EVENT_ID),
            signedEnvelopeHex = ENVELOPE_HEX,
            eventCodeHashHex = HASH,
            eventId = EVENT_ID.hexBytes(),
            validFromEnin = 0L,
            validThroughEnin = through,
            relayExpiresAtEnin = expiry,
            currentEnin = 0L,
            agreesWithDefinition = { true },
        )

    @Test
    fun `a registry-verified envelope for the joined event relays`() {
        val result = verification(gateState(joinedEventIdHex = EVENT_ID))

        assertTrue(result is BarnardRelayVerification.RegistryVerified)
        val verified = result as BarnardRelayVerification.RegistryVerified
        assertEquals(VALID_FROM, verified.validFromEnin)
        assertEquals(VALID_THROUGH, verified.validThroughEnin)
    }

    @Test
    fun `the relay window uses the signed envelope expiry`() {
        val verified = verification(gateState(joinedEventIdHex = EVENT_ID))
            as BarnardRelayVerification.RegistryVerified
        assertEquals(1_080L, verified.relayExpiresAtEnin)
    }

    @Test
    fun `the signed expiry is unchanged at different verification times`() {
        for (now in listOf(996L, 1_000L, 1_050L, 1_079L)) {
            val result = participantRelayVerification(
                state = gateState(joinedEventIdHex = EVENT_ID),
                signedEnvelopeHex = ENVELOPE_HEX,
                eventCodeHashHex = HASH,
                eventId = EVENT_ID.hexBytes(),
                validFromEnin = VALID_FROM,
                validThroughEnin = VALID_THROUGH,
                relayExpiresAtEnin = 1_080L,
                currentEnin = now,
                agreesWithDefinition = { true },
            ) as BarnardRelayVerification.RegistryVerified
            assertEquals("signed expiry must be preserved at $now", 1_080L, result.relayExpiresAtEnin)
        }
    }

    @Test
    fun `a device that is not joined relays nothing`() {
        assertEquals(
            BarnardRelayVerification.Rejected,
            verification(gateState(joinedEventIdHex = null)),
        )
    }

    @Test
    fun `a device joined to another event relays nothing`() {
        assertEquals(
            BarnardRelayVerification.Rejected,
            verification(gateState(joinedEventIdHex = OTHER_EVENT_ID)),
        )
    }

    @Test
    fun `radio self-verification alone never relays`() {
        assertEquals(
            BarnardRelayVerification.Rejected,
            verification(gateState(joinedEventIdHex = EVENT_ID, promote = false)),
        )
    }

    /**
     * The tier alone is not the gate. Without the definition this host read,
     * barnard's own comparison cannot be re-run, and an answer that skipped it
     * would be trusting a stored flag instead of the bytes in hand.
     */
    @Test
    fun `a promoted hash with no cached definition relays nothing`() {
        assertEquals(
            BarnardRelayVerification.Rejected,
            verification(gateState(joinedEventIdHex = EVENT_ID, cacheDefinition = false)),
        )
    }

    @Test
    fun `an envelope that no longer agrees with the definition relays nothing`() {
        assertEquals(
            BarnardRelayVerification.Rejected,
            verification(gateState(joinedEventIdHex = EVENT_ID), agrees = false),
        )
    }

    /** Bytes that are not a container never reach any of the above. */
    @Test
    fun `unparseable bytes are refused by the verifier itself`() {
        val verifier = ParticipantRelayVerifier { gateState(joinedEventIdHex = EVENT_ID) }

        assertEquals(
            BarnardRelayVerification.Rejected,
            verifier.verify(ByteArray(8) { 0x7f }, NOW),
        )
    }

    /**
     * The refusal reason reaches the diagnostics, not just the caller. The
     * shared gate names its reasons so a venue where nothing relays can be
     * told apart from a venue with nothing to relay, which is only true if
     * something reports them.
     */
    @Test
    fun `a refusal reports its reason`() {
        val reasons = mutableListOf<String>()

        participantRelayVerification(
            state = gateState(joinedEventIdHex = null),
            signedEnvelopeHex = ENVELOPE_HEX,
            eventCodeHashHex = HASH,
            eventId = EVENT_ID.hexBytes(),
            validFromEnin = VALID_FROM,
            validThroughEnin = VALID_THROUGH,
            relayExpiresAtEnin = SIGNED_RELAY_EXPIRY,
            currentEnin = NOW,
            agreesWithDefinition = { true },
            reportRefusal = { reasons += it },
        )
        participantRelayVerification(
            state = gateState(joinedEventIdHex = EVENT_ID, cacheDefinition = false),
            signedEnvelopeHex = ENVELOPE_HEX,
            eventCodeHashHex = HASH,
            eventId = EVENT_ID.hexBytes(),
            validFromEnin = VALID_FROM,
            validThroughEnin = VALID_THROUGH,
            relayExpiresAtEnin = SIGNED_RELAY_EXPIRY,
            currentEnin = NOW,
            agreesWithDefinition = { true },
            reportRefusal = { reasons += it },
        )

        assertEquals(listOf("NOT_JOINED", "NO_CACHED_DEFINITION"), reasons)
    }

    private fun verification(
        state: ParticipantRelayGateState,
        agrees: Boolean = true,
    ): BarnardRelayVerification = participantRelayVerification(
        state = state,
        signedEnvelopeHex = ENVELOPE_HEX,
        eventCodeHashHex = HASH,
        eventId = EVENT_ID.hexBytes(),
        validFromEnin = VALID_FROM,
        validThroughEnin = VALID_THROUGH,
        relayExpiresAtEnin = SIGNED_RELAY_EXPIRY,
        currentEnin = NOW,
        agreesWithDefinition = { agrees },
    )

    private fun gateState(
        joinedEventIdHex: String?,
        promote: Boolean = true,
        cacheDefinition: Boolean = true,
    ): ParticipantRelayGateState = ParticipantRelayGateState(
        candidates = candidates(promote),
        verifiedDefinitionsByHash = if (cacheDefinition) mapOf(HASH to DEFINITION) else emptyMap(),
        joinedEventIdHex = joinedEventIdHex,
    )

    private fun candidates(promote: Boolean): NearbyEventCandidates {
        val store = createNearbyEventDiscoveryStore()
        recordNearbyEventRadioSelfVerifiedEnvelope(
            store = store,
            peripheralId = "p",
            eventDisplayName = "Event",
            eventCodeHash = HASH.hexBytes(),
            rawContainer = CONTAINER,
            relayHopCount = 0,
            relayExpiresAtEnin = 10L,
            eninSeconds = 300,
            agreesWithRegistry = false,
            additionalNamesOmitted = false,
            additionalEventsOmitted = false,
            observedAtEpochMillis = 1L,
        )
        if (!promote) return store.snapshot
        val attempt = requireNotNull(beginNearbyEventRegistryResolutionFromHex(store, HASH))
        return completeNearbyEventRegistryResolutionFromHex(
            store = store,
            attempt = attempt,
            result = NearbyEventRegistryResolutionResult.VERIFIED,
            resolvedEventIdHex = EVENT_ID,
            verifiedDefinitionJoinMode = EventJoinMode.OPEN,
            verifiedDefinitionEventIdHex = EVENT_ID,
            verifiedDefinitionEventCodeHashHex = HASH,
            envelopeAgreesWithRegistry = true,
        ).snapshot
    }

    private companion object {
        const val EVENT_ID = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
        const val OTHER_EVENT_ID = "1f1e1d1c1b1a191817161514131211100f0e0d0c0b0a09080706050403020100"
        const val HASH = "6c86c6aac5fb24bc"
        const val ENVELOPE_HEX = "11223344"
        const val NOW = 1_000L
        const val VALID_FROM = 995L
        const val VALID_THROUGH = 1_100L
        const val SIGNED_RELAY_EXPIRY = 1_080L
        val CONTAINER = byteArrayOf(3, 0, 0, 4, 0x11, 0x22, 0x33, 0x44)
        val DEFINITION = BarnardEventDefinitionV1(
            eventId = EVENT_ID.hexBytes(),
            keySetDigest = ByteArray(32),
            joinMode = 0,
            eventCodeHash = HASH.hexBytes(),
            validFromUnixSeconds = 0L,
            validUntilUnixSeconds = 1L,
        )
    }
}

private fun String.hexBytes(): ByteArray =
    chunked(2).map { it.toInt(16).toByte() }.toByteArray()
