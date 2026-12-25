package org.levarac.parallax.discovery

/** Records an envelope heard directly from the organizer, for tests that are not about relay. */
internal fun recordNearbyEventRadioSelfVerifiedEnvelope(
    store: NearbyEventDiscoveryStore,
    peripheralId: String,
    eventDisplayName: String,
    eventCodeHash: ByteArray,
    rawContainer: ByteArray,
    agreesWithRegistry: Boolean,
    additionalNamesOmitted: Boolean,
    additionalEventsOmitted: Boolean,
    observedAtEpochMillis: Long,
): NearbyEventDiscoveryUpdate = recordNearbyEventRadioSelfVerifiedEnvelope(
    store = store,
    peripheralId = peripheralId,
    eventDisplayName = eventDisplayName,
    eventCodeHash = eventCodeHash,
    rawContainer = rawContainer,
    relayHopCount = 0,
    relayExpiresAtEnin = 10L,
    eninSeconds = 300,
    agreesWithRegistry = agreesWithRegistry,
    additionalNamesOmitted = additionalNamesOmitted,
    additionalEventsOmitted = additionalEventsOmitted,
    observedAtEpochMillis = observedAtEpochMillis,
)
