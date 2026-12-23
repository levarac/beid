package org.levarac.parallax.registry

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.levarac.parallax.discovery.RegistryVerifiedJoinContext
import org.levarac.parallax.discovery.beginNearbyEventRegistryResolutionFromHex
import org.levarac.parallax.discovery.completeNearbyEventRegistryResolutionFromHex
import org.levarac.parallax.discovery.createNearbyEventDiscoveryStore
import org.levarac.parallax.discovery.NearbyEventRegistryResolutionResult
import org.levarac.parallax.discovery.recordNearbyEventRadioSelfVerifiedEnvelope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RegistryClientTest {
    @Test
    fun explicitRpcFactoryRejectsNonLoopbackHttpEndpoints() {
        assertFailsWith<IllegalArgumentException> {
            createSepoliaRegistryClientWithRpcEndpoints(
                readerAddressHex = RegistryTestFixtures.READER,
                primaryEndpointUrl = "http://example.test:8545",
                secondaryEndpointUrl = "http://127.0.0.1:8545",
            )
        }
    }

    @Test
    fun successfulRawReadCarriesTheActualResolverSourceAndPinnedEvent() = runTest {
        val primary = RecordingRegistryTransport(RegistryTestFixtures.headerResponse(), RegistryTestFixtures.callResponse())
        val secondary = RecordingRegistryTransport(RegistryTestFixtures.callResponse())
        val client = RegistryClient(RegistryResolver(
            chainId = 11_155_111,
            readerAddressHex = RegistryTestFixtures.READER,
            primary = JsonRpcEthCallAdapter(RegistryTestFixtures.ENDPOINT, RegistryTestFixtures.READER, primary),
            secondary = JsonRpcEthCallAdapter(RegistryTestFixtures.SECONDARY_ENDPOINT, RegistryTestFixtures.READER, secondary),
            etherscan = null,
            cache = InMemoryRegistryCache(),
        ))
        val response = CompletableDeferred<RegistryResolution>()
        try {
            client.resolve(RegistryTestFixtures.eventId.toPrefixedHex(), safeRegistryReadPin()) { response.complete(it) }
            val result = response.await()
            assertTrue(result.isSuccess)
            val key = assertNotNull(result.readKey)
            assertEquals(11_155_111L, key.chainId)
            assertEquals(RegistryTestFixtures.READER, key.registryAddressHex)
            assertEquals(RegistryTestFixtures.eventId.toPrefixedHex(), key.eventIdHex)
            assertEquals(0x1234L, key.blockNumber)
            assertEquals(RegistryTestFixtures.BLOCK_HASH, key.blockHashHex)
            assertEquals(result.definitionHashHex, key.definitionHashHex)
        } finally {
            client.close()
        }
    }

    @Test
    fun resolveEventIdByCodeHashWithoutTemplateIsFailClosed() = runTest {
        val client = requireNotNull(createSepoliaRegistryClient(RegistryTestFixtures.READER, null))
        val resolution = CompletableDeferred<EventIdLookupResolution>()
        try {
            client.resolveEventIdByCodeHash("0011223344556677") { resolution.complete(it) }
            val result = resolution.await()
            assertFalse(result.isSuccess)
            assertEquals("event_code_lookup_not_configured", result.errorCode)
        } finally {
            client.close()
        }
    }
    @Test
    fun invalidDefinitionTemplateSurfacesTypedConfigurationError() = runTest {
        assertInvalidDefinitionTemplate("http://defs.example/{definitionHash}")
    }

    @Test
    fun localhostHttpDefinitionTemplateSurfacesTypedConfigurationError() = runTest {
        assertInvalidDefinitionTemplate("http://localhost:8545/{definitionHash}")
    }

    @Test
    fun loopbackAddressHttpDefinitionTemplateSurfacesTypedConfigurationError() = runTest {
        assertInvalidDefinitionTemplate("http://127.0.0.1:8545/{definitionHash}")
    }

    @Test
    fun missingEventKeySetUrlTemplateSurfacesATypedConfigurationError() = runTest {
        val client = requireNotNull(
            createSepoliaRegistryClient(
                readerAddressHex = RegistryTestFixtures.READER,
                etherscanApiKey = null,
                definitionUrlTemplate = "https://defs.example/{definitionHash}",
            ),
        )
        val resolution = CompletableDeferred<EventDefinitionResolution>()
        try {
            client.resolveEventDefinition(
                eventIdHex = "0x" + "01".repeat(32),
                pin = safeRegistryReadPin(),
                useTimeEpochSeconds = 150L,
            ) { resolution.complete(it) }

            val result = resolution.await()
            assertFalse(result.isSuccess)
            assertEquals("definition_key_set_not_configured", result.errorCode)
        } finally {
            client.close()
        }
    }

    @Test
    fun invalidEventKeySetUrlTemplateSurfacesATypedConfigurationError() = runTest {
        val client = requireNotNull(
            createSepoliaRegistryClient(
                readerAddressHex = RegistryTestFixtures.READER,
                etherscanApiKey = null,
                definitionUrlTemplate = "https://defs.example/{definitionHash}",
                eventKeySetUrlTemplate = "http://keys.example/{keySetDigest}",
            ),
        )
        val resolution = CompletableDeferred<EventDefinitionResolution>()
        try {
            client.resolveEventDefinition(
                eventIdHex = "0x" + "01".repeat(32),
                pin = safeRegistryReadPin(),
                useTimeEpochSeconds = 150L,
            ) { resolution.complete(it) }

            val result = resolution.await()
            assertFalse(result.isSuccess)
            assertEquals("definition_key_set_invalid_url_template", result.errorCode)
        } finally {
            client.close()
        }
    }

    @Test
    fun resolveEventIdWithNoUrlTemplateConfiguredSurfacesATypedConfigurationError() = runTest {
        val client = requireNotNull(
            createSepoliaRegistryClient(
                readerAddressHex = RegistryTestFixtures.READER,
                etherscanApiKey = null,
            ),
        )
        val resolution = CompletableDeferred<EventIdLookupResolution>()
        try {
            client.resolveEventId(code = "ethtokyo2026") { resolution.complete(it) }

            val result = resolution.await()
            assertFalse(result.isSuccess)
            assertEquals("event_code_lookup_not_configured", result.errorCode)
        } finally {
            client.close()
        }
    }

    @Test
    fun resolveEventIdWithAnInvalidUrlTemplateSurfacesATypedConfigurationError() = runTest {
        val client = requireNotNull(
            createSepoliaRegistryClient(
                readerAddressHex = RegistryTestFixtures.READER,
                etherscanApiKey = null,
                eventCodeLookupUrlTemplate = "http://lookup.example/{code}",
            ),
        )
        val resolution = CompletableDeferred<EventIdLookupResolution>()
        try {
            client.resolveEventId(code = "ethtokyo2026") { resolution.complete(it) }

            val result = resolution.await()
            assertFalse(result.isSuccess)
            assertEquals("event_code_lookup_invalid_url_template", result.errorCode)
        } finally {
            client.close()
        }
    }

    private suspend fun assertInvalidDefinitionTemplate(template: String) {
        val client = requireNotNull(
            createSepoliaRegistryClient(
                readerAddressHex = RegistryTestFixtures.READER,
                etherscanApiKey = null,
                definitionUrlTemplate = template,
            ),
        )
        val resolution = CompletableDeferred<EventDefinitionResolution>()
        try {
            client.resolveEventDefinition(
                eventIdHex = "0x" + "01".repeat(32),
                pin = safeRegistryReadPin(),
                useTimeEpochSeconds = 150L,
            ) { resolution.complete(it) }

            val result = resolution.await()
            assertFalse(result.isSuccess)
            assertEquals("definition_invalid_url_template", result.errorCode)
        } finally {
            client.close()
        }
    }

    @Test
    fun resolveEventDefinitionWithNoRegistryDefinitionsSurfacesNotFound() = runTest {
        val result = resolveWithFixtureContext(
            cbor = codecRegistryContextFixture(records = emptyList()),
            useTimeEpochSeconds = 105L,
        )

        assertFalse(result.isSuccess)
        assertEquals("definition_not_found", result.errorCode)
    }

    @Test
    fun resolveEventDefinitionWithAValidityGapStillSurfacesValidityMismatch() = runTest {
        val result = resolveWithFixtureContext(
            cbor = codecRegistryContextFixture(
                records = listOf(
                    CodecDefinitionFixture(
                        sequence = 1L,
                        previousDefinitionDigestHex = CODEC_ZERO_DIGEST_HEX,
                        definitionDigestHex = "00".repeat(31) + "a1",
                        validFrom = 100L,
                        validUntil = 110L,
                        anchoredAt = 90L,
                    ),
                ),
                registeredAt = 50L,
            ),
            // after validUntil=110: a gap in an event that DOES have definitions,
            // must stay VALIDITY_MISMATCH, not collapse into NOT_FOUND.
            useTimeEpochSeconds = 200L,
        )

        assertFalse(result.isSuccess)
        assertEquals("definition_validity_mismatch", result.errorCode)
    }

    /**
     * An organizer registers the next period while the current one still runs.
     * The newest record is then not the one in force, and Android signs
     * observations with the digest that this read reports.
     */
    @Test
    fun aTypedCodeJoinNamesTheDefinitionInForceWhenTheNextPeriodIsRegistered() = runTest {
        val result = resolveDuringTheFirstOfTwoPeriods()

        assertEquals("0x$OPEN_DEFINITION_DIGEST_HEX", result.definitionHashHex)
        val context = assertNotNull(result.context)
        val join = assertNotNull(
            RegistryVerifiedJoinContext.fromOperatorLookup(context.eventIdHex, result, context.validFrom.value),
        )
        assertEquals(OPEN_DEFINITION_DIGEST_HEX, join.definitionHashHex)
    }

    /**
     * A join from a nearby card takes the digest that discovery kept. Android
     * finds the settings for sending only when it equals the digest in the
     * definition itself (`NearbyEventDiscoverySession.definitionForJoin`).
     */
    @Test
    fun aNearbyCardJoinNamesTheDefinitionInForceWhenTheNextPeriodIsRegistered() = runTest {
        val result = resolveDuringTheFirstOfTwoPeriods()
        val context = assertNotNull(result.context)
        val codeHashHex = assertNotNull(context.eventCodeHashHex).removePrefix("0x")
        val store = createNearbyEventDiscoveryStore()
        recordNearbyEventRadioSelfVerifiedEnvelope(
            store = store,
            peripheralId = "p",
            eventDisplayName = "Event",
            eventCodeHash = codeHashHex.vectorHexBytes(),
            rawContainer = byteArrayOf(1, 2, 3),
            agreesWithRegistry = false,
            additionalNamesOmitted = false,
            additionalEventsOmitted = false,
            observedAtEpochMillis = 1L,
        )
        val candidates = completeNearbyEventRegistryResolutionFromHex(
            store = store,
            attempt = assertNotNull(beginNearbyEventRegistryResolutionFromHex(store, codeHashHex)),
            result = NearbyEventRegistryResolutionResult.VERIFIED,
            resolvedEventIdHex = context.eventIdHex,
            verifiedDefinitionJoinMode = context.joinMode,
            verifiedDefinitionEventIdHex = context.eventIdHex,
            verifiedDefinitionEventCodeHashHex = context.eventCodeHashHex,
            envelopeAgreesWithRegistry = true,
            verifiedDefinitionHashHex = result.definitionHashHex,
            registryBlockHashHex = result.blockHashHex,
            verifiedDefinitionValidFromEpochSeconds = context.validFrom.value,
            verifiedDefinitionValidUntilEpochSeconds = context.validUntil.value,
        ).snapshot

        val join = assertNotNull(
            RegistryVerifiedJoinContext.fromNearbyCandidate(candidates, codeHashHex, context.validFrom.value),
        )
        assertEquals(context.definitionHashHex.removePrefix("0x"), join.definitionHashHex)
    }

    /** Two registered periods, read in the first second of the first one. */
    private suspend fun resolveDuringTheFirstOfTwoPeriods(): EventDefinitionResolution {
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        val registration = vector.anchorRegistration()
        val current = vector.definitionRecord()
        val result = resolveWithFixtureContext(
            cbor = codecRegistryContextFixture(
                records = listOf(
                    CodecDefinitionFixture(
                        sequence = 1L,
                        previousDefinitionDigestHex = CODEC_ZERO_DIGEST_HEX,
                        definitionDigestHex = OPEN_DEFINITION_DIGEST_HEX,
                        validFrom = current.validFrom,
                        validUntil = current.validUntil,
                        anchoredAt = current.anchoredAt,
                    ),
                    CodecDefinitionFixture(
                        sequence = 2L,
                        previousDefinitionDigestHex = OPEN_DEFINITION_DIGEST_HEX,
                        definitionDigestHex = "00".repeat(31) + "b2",
                        validFrom = current.validUntil + 1L,
                        validUntil = current.validUntil + 86_400L,
                        anchoredAt = current.anchoredAt + 1L,
                    ),
                ),
                registeredAt = registration.registeredAt,
                registrarHex = registration.registrarHex.removePrefix("0x"),
                operatorHex = registration.operatorHex.removePrefix("0x"),
                keySetDigestHex = registration.keySetDigestHex.removePrefix("0x"),
            ),
            useTimeEpochSeconds = current.validFrom,
            eventIdHex = vector.vectorEventId().toPrefixedHex(),
            definitionTransport = artifactTransport(OPEN_SIGNED_DEFINITION_HEX),
            keySetTransport = artifactTransport(vector.requiredString("eventKeySetHex")),
        )
        assertTrue(result.isSuccess, "error: ${result.errorCode} ${result.errorMessage}")
        assertEquals("0x$OPEN_DEFINITION_DIGEST_HEX", result.context?.definitionHashHex)
        return result
    }

    private fun artifactTransport(hex: String) = RecordingRegistryTransport(
        RegistryHttpResponse(statusCode = 200, body = "", bodyBytes = hex.vectorHexBytes()),
    )

    private suspend fun resolveWithFixtureContext(
        cbor: ByteArray,
        useTimeEpochSeconds: Long,
        eventIdHex: String = RegistryTestFixtures.eventId.toPrefixedHex(),
        definitionTransport: RegistryHttpTransport = RecordingRegistryTransport(emptyList()),
        keySetTransport: RegistryHttpTransport = RecordingRegistryTransport(emptyList()),
    ): EventDefinitionResolution {
        val primaryTransport = RecordingRegistryTransport(
            RegistryTestFixtures.headerResponse(),
            RegistryTestFixtures.callResponse(cbor),
        )
        val secondaryTransport = RecordingRegistryTransport(RegistryTestFixtures.callResponse(cbor))
        val resolver = RegistryResolver(
            chainId = 11_155_111L,
            readerAddressHex = RegistryTestFixtures.READER,
            primary = JsonRpcEthCallAdapter(
                RegistryTestFixtures.ENDPOINT,
                RegistryTestFixtures.READER,
                primaryTransport,
            ),
            secondary = JsonRpcEthCallAdapter(
                RegistryTestFixtures.SECONDARY_ENDPOINT,
                RegistryTestFixtures.READER,
                secondaryTransport,
            ),
            etherscan = null,
            cache = InMemoryRegistryCache(),
        )
        val client = RegistryClient(
            resolver = resolver,
            definitionFetcher = SignedDefinitionFetcher(
                requireNotNull(createDefinitionUrlTemplate("https://defs.example/{definitionHash}")),
                definitionTransport,
            ),
            eventKeySetFetcher = EventKeySetFetcher(
                requireNotNull(createEventKeySetUrlTemplate("https://keys.example/{keySetDigest}")),
                keySetTransport,
            ),
        )
        val resolution = CompletableDeferred<EventDefinitionResolution>()
        try {
            client.resolveEventDefinition(
                eventIdHex = eventIdHex,
                pin = safeRegistryReadPin(),
                useTimeEpochSeconds = useTimeEpochSeconds,
            ) { resolution.complete(it) }
            return resolution.await()
        } finally {
            client.close()
        }
    }
}
