package org.levarac.parallax.registry

import org.levarac.parallax.observation.CanonicalCbor
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.levarac.parallax.submission.createSubmissionOperatorConfiguration
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.levarac.parallax.observation.readVectorResource

class EventDefinitionCborCodecTest {
    @Test
    fun committedVectorsMatchThePinnedParallaxSourceChecksums() {
        assertEquals(
            "db889e0a47557ce0fa3ca0ea1b04bf83295c9def70d89e2b53462f7c8898dc00",
            Sha256.digest(
                readVectorResource("vectors/positive/event-definition-v1.json").encodeToByteArray(),
            ).toHexWithoutPrefix(),
        )
        assertEquals(
            "fab1ef02cd5403ef785203a75973159820bf7e1050d2325777913a5a16f03d0d",
            Sha256.digest(
                readVectorResource("vectors/negative/event-definition-v1.json").encodeToByteArray(),
            ).toHexWithoutPrefix(),
        )
        assertEquals(
            "bf4e589730f34d1bb4e0a136fa67bc930775f7309c5ceba326786db9a34a8108",
            Sha256.digest(
                readVectorResource("vectors/positive/submission-endpoint-profile-v1.json").encodeToByteArray(),
            ).toHexWithoutPrefix(),
        )
        assertEquals(
            "9e13c9c756a171935644132c98385df0565352dda42101c9284b94ed67b156ed",
            Sha256.digest(
                readVectorResource("vectors/negative/submission-endpoint-profile-v1.json").encodeToByteArray(),
            ).toHexWithoutPrefix(),
        )
        assertEquals(
            "1d3e73106d075defd39af54e395aaebb353290bb691a672ca06f905dc869733b",
            Sha256.digest(
                readVectorResource("canonical/event-definition-v1.cddl").encodeToByteArray(),
            ).toHexWithoutPrefix(),
        )
        // Pinned to levarac/parallax main at 6fe165f. A regeneration upstream changes this
        // digest, so the refresh becomes a visible failure here instead of being absorbed.
        assertEquals(
            "203b1d3e03b09ab5671e02a7fc4e8223a0efa0ec8e7b423b4ac2e821a039b69e",
            Sha256.digest(
                readVectorResource("vectors/positive/organizer-claim-v1.json").encodeToByteArray(),
            ).toHexWithoutPrefix(),
        )
        assertEquals(
            "c44c2c108aa2d00ac00f97a8104bac0f262d48c50576bf20bc5106477585dd26",
            Sha256.digest(
                readVectorResource("vectors/positive/open-event-code-v1.json").encodeToByteArray(),
            ).toHexWithoutPrefix(),
        )
        assertEquals(
            "fc5ee4ba436d41f5ed9c44d519c186ac6585b640c63a7d2770adb8076b13676a",
            Sha256.digest(
                readVectorResource("vectors/negative/open-event-code-v1.json").encodeToByteArray(),
            ).toHexWithoutPrefix(),
        )
    }

    @Test
    fun submissionEndpointProfilePositiveVectorsPassEndpointValidation() {
        val eventDefinition = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        val keySet = eventDefinition.requiredString("eventKeySetHex").vectorHexBytes()
        val profile = readEventDefinitionVector("vectors/positive/submission-endpoint-profile-v1.json")

        profile.getValue("cases").jsonArray.forEach { element ->
            val case = element.jsonObject
            val outcome = runCatching {
                EventDefinitionCborCodec.verify(
                    signedBytes = signedDefinitionWithEndpoint(
                        eventDefinition,
                        case.requiredString("submissionEndpoint"),
                    ),
                    encodedKeySet = keySet,
                    eventId = eventDefinition.vectorEventId(),
                    registration = eventDefinition.anchorRegistration(),
                    record = eventDefinition.definitionRecord(),
                    at = eventDefinition.definitionRecord().validFrom,
                )
            }
            when (val error = outcome.exceptionOrNull()) {
                null -> Unit
                is DefinitionDecodeException -> {
                    assertEquals(DefinitionDecodeError.INVALID_SIGNATURE, error.reason, case.requiredString("name"))
                }
                else -> throw error
            }
        }
    }

    @Test
    fun submissionConfigurationConsumesTheVerifiedEndpointWithoutASecondValidator() {
        val eventDefinition = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        val endpoint = "https://operator.example:8443/v1/observations?mode=full#fragment"
        val keySet = eventDefinition.requiredString("eventKeySetHex").vectorHexBytes()
        val verified = EventDefinitionCborCodec.verify(
            signedBytes = eventDefinition.requiredString("signedEventDefinitionHex").vectorHexBytes(),
            encodedKeySet = keySet,
            eventId = eventDefinition.vectorEventId(),
            registration = eventDefinition.anchorRegistration(),
            record = eventDefinition.definitionRecord(),
            at = eventDefinition.definitionRecord().validFrom,
        )
        val base = verified.definition
        val definition = EventDefinition(
            version = base.version,
            eventId = base.eventId,
            registrar = base.registrar,
            anchorOperator = base.anchorOperator,
            nonce = base.nonce,
            keySetDigest = base.keySetDigest,
            sequence = base.sequence,
            previousDefinitionDigest = base.previousDefinitionDigest,
            receiptPublicKey = base.receiptPublicKey,
            operatorId = base.operatorId,
            submissionEndpoint = endpoint,
            validFrom = base.validFrom,
            validUntil = base.validUntil,
            authorityPublicKey = base.authorityPublicKey,
        )
        val context = EventDefinitionContext(
            eventIdHex = eventDefinition.vectorEventId().toPrefixedHex(),
            definitionHashHex = eventDefinition
                .requiredString("eventDefinitionDigestHex")
                .let { "0x$it" },
            selectedAt = eventDefinition.definitionRecord().validFrom,
            record = eventDefinition.definitionRecord(),
            definition = definition,
        )

        val configuration = createSubmissionOperatorConfiguration(context)

        assertEquals(endpoint, configuration?.submissionEndpoint)
    }

    @Test
    fun submissionEndpointProfileNegativeVectorsAreRejectedWithTheirTypedReason() {
        val eventDefinition = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        val keySet = eventDefinition.requiredString("eventKeySetHex").vectorHexBytes()
        val profile = readEventDefinitionVector("vectors/negative/submission-endpoint-profile-v1.json")

        profile.getValue("cases").jsonArray.forEach { element ->
            val case = element.jsonObject
            val error = assertFailsWith<DefinitionDecodeException> {
                EventDefinitionCborCodec.verify(
                    signedBytes = signedDefinitionWithEndpoint(
                        eventDefinition,
                        case.requiredString("submissionEndpoint"),
                    ),
                    encodedKeySet = keySet,
                    eventId = eventDefinition.vectorEventId(),
                    registration = eventDefinition.anchorRegistration(),
                    record = eventDefinition.definitionRecord(),
                    at = eventDefinition.definitionRecord().validFrom,
                )
            }
            assertEquals("endpoint-profile violation", case.requiredString("reason"), case.requiredString("name"))
            assertEquals(DefinitionDecodeError.INVALID_ENDPOINT, error.reason, case.requiredString("name"))
        }
    }

    @Test
    fun positiveVectorDecodesTheExactCanonicalBytesAndVerifiesAllBindings() {
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        val signed = vector.requiredString("signedEventDefinitionHex").vectorHexBytes()
        val keySet = vector.requiredString("eventKeySetHex").vectorHexBytes()
        val eventId = vector.vectorEventId()

        assertContentEquals(
            vector.requiredString("signedEventDefinitionHex").vectorHexBytes(),
            signed,
        )
        assertEquals(
            "0x" + vector.requiredString("keySetDigestHex"),
            EventDefinitionCborCodec.eventKeySetDigest(keySet).toPrefixedHex(),
        )
        assertEquals(
            "0x" + vector.requiredString("eventDefinitionDigestHex"),
            EventDefinitionCborCodec.eventDefinitionDigest(signed).toPrefixedHex(),
        )

        val verified = EventDefinitionCborCodec.verify(
            signedBytes = signed,
            encodedKeySet = keySet,
            eventId = eventId,
            registration = vector.anchorRegistration(),
            record = vector.definitionRecord(),
            at = vector.definitionRecord().validFrom,
        )
        val definition = verified.definition

        assertEquals(1, definition.version)
        assertContentEquals(eventId, definition.eventId.toByteArray())
        assertEquals("1111111111111111111111111111111111111111", definition.registrar.toByteArray().toHexWithoutPrefix())
        assertEquals("2222222222222222222222222222222222222222", definition.anchorOperator.toByteArray().toHexWithoutPrefix())
        assertEquals("3333333333333333333333333333333333333333333333333333333333333333", definition.nonce.toByteArray().toHexWithoutPrefix())
        assertEquals("02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5", definition.receiptPublicKey.toByteArray().toHexWithoutPrefix())
        assertEquals("50d8f3689f95e95c30be32dc4e516460dff139c088ab1117af0c104188252949", definition.operatorId.toByteArray().toHexWithoutPrefix())
        assertEquals("https://operator.example/v1/observations", definition.submissionEndpoint)
        assertEquals(1L, definition.sequence.value)
        assertEquals(1_799_999_900L, definition.validFrom.value)
        assertEquals(1_800_086_400L, definition.validUntil.value)
        assertEquals(null, definition.joinMode)
        assertEquals(null, definition.eventCodeHashHex)
        assertEquals(1, verified.keySet.authorityKeyCount)
        assertEquals(
            "02f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f9",
            definition.authorityPublicKey.toByteArray().toHexWithoutPrefix(),
        )
    }

    @Test
    fun openDefinitionPublishesSignedJoinModeAndCanonicalEventCodeHash() {
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        val verified = verifyExtendedDefinition(vector, OPEN_SIGNED_DEFINITION_HEX, OPEN_DEFINITION_DIGEST_HEX)

        assertEquals(EventJoinMode.OPEN, verified.definition.joinMode)
        assertEquals("9adc61d60dda843e", verified.definition.eventCodeHashHex)
        assertEquals(OPEN_DEFINITION_DIGEST_HEX, verified.digest.toHexWithoutPrefix())
    }

    @Test
    fun gatedDefinitionPublishesSignedModeWithoutAnEventCodeHash() {
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        val verified = verifyExtendedDefinition(vector, GATED_SIGNED_DEFINITION_HEX, GATED_DEFINITION_DIGEST_HEX)

        assertEquals(EventJoinMode.GATED, verified.definition.joinMode)
        assertEquals(null, verified.definition.eventCodeHashHex)
        assertEquals(GATED_DEFINITION_DIGEST_HEX, verified.digest.toHexWithoutPrefix())
    }

    @Test
    fun joinModeAndHashShapeViolationsFailClosedBeforeTrust() {
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        val keySet = vector.requiredString("eventKeySetHex").vectorHexBytes()

        val invalid = listOf(
            signedDefinitionWithJoinFields(vector, joinMode = 0, eventCodeHash = null),
            signedDefinitionWithJoinFields(vector, joinMode = 1, eventCodeHash = ByteArray(8)),
            signedDefinitionWithJoinFields(vector, joinMode = 2, eventCodeHash = null),
            signedDefinitionWithJoinFields(vector, joinMode = 0, eventCodeHash = ByteArray(7)),
            signedDefinitionWithJoinFields(vector, joinMode = 0, eventCodeHash = ByteArray(9)),
            signedDefinitionWithJoinFields(
                vector,
                joinMode = null,
                eventCodeHash = null,
                legacyKey14Hash = ByteArray(8),
            ),
        )
        invalid.forEach { signed ->
            val error = assertFailsWith<DefinitionDecodeException> {
                EventDefinitionCborCodec.verify(
                    signedBytes = signed,
                    encodedKeySet = keySet,
                    eventId = vector.vectorEventId(),
                    registration = vector.anchorRegistration(),
                    record = vector.definitionRecord(),
                    at = vector.definitionRecord().validFrom,
                )
            }
            assertEquals(DefinitionDecodeError.MALFORMED, error.reason)
        }
    }

    @Test
    fun negativeVectorSubstitutedKeySetIsAtypedKeySetDigestRejection() {
        val vector = readEventDefinitionVector("vectors/negative/event-definition-v1.json")
        val error = assertFailsWith<DefinitionDecodeException> {
            EventDefinitionCborCodec.verify(
                signedBytes = vector.requiredString("signedEventDefinitionHex").vectorHexBytes(),
                encodedKeySet = vector.requiredString("substitutedEventKeySetHex").vectorHexBytes(),
                eventId = vector.vectorEventId(),
                registration = vector.anchorRegistration(),
                record = vector.definitionRecord(),
                at = vector.definitionRecord().validFrom,
            )
        }
        assertEquals(DefinitionDecodeError.KEY_SET_DIGEST_MISMATCH, error.reason)
    }

    @Test
    fun negativeVectorAnchorAtValidityStartIsAtypedValidityRejection() {
        val vector = readEventDefinitionVector("vectors/negative/event-definition-v1.json")
        val error = assertFailsWith<DefinitionDecodeException> {
            EventDefinitionCborCodec.verify(
                signedBytes = vector.requiredString("signedEventDefinitionHex").vectorHexBytes(),
                encodedKeySet = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
                    .requiredString("eventKeySetHex").vectorHexBytes(),
                eventId = vector.vectorEventId(),
                registration = vector.anchorRegistration(),
                record = vector.definitionRecord("sameTimeDefinitionAnchor"),
                at = vector.definitionRecord().validFrom,
            )
        }
        assertEquals(DefinitionDecodeError.INVALID_VALIDITY, error.reason)
    }

    @Test
    fun trailingBytesAreRejectedBeforeAnyAuthorityVerification() {
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        val error = assertFailsWith<DefinitionDecodeException> {
            EventDefinitionCborCodec.verify(
                signedBytes = vector.requiredString("signedEventDefinitionHex").vectorHexBytes() + byteArrayOf(0),
                encodedKeySet = vector.requiredString("eventKeySetHex").vectorHexBytes(),
                eventId = vector.vectorEventId(),
                registration = vector.anchorRegistration(),
                record = vector.definitionRecord(),
                at = vector.definitionRecord().validFrom,
            )
        }
        assertEquals(DefinitionDecodeError.MALFORMED, error.reason)
    }

    @Test
    fun directNegativeInputsExposeTypedReasonsForEachVerificationBoundary() {
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        val signed = vector.requiredString("signedEventDefinitionHex").vectorHexBytes()
        val keySet = vector.requiredString("eventKeySetHex").vectorHexBytes()

        assertDecodeReason(
            signed = signed.copyOf().also { bytes ->
                bytes[bytes.lastIndex] = (bytes[bytes.lastIndex].toInt() xor 1).toByte()
            },
            keySet = keySet,
            vector = vector,
            expected = DefinitionDecodeError.INVALID_SIGNATURE,
        )
        assertDecodeReason(
            signed = signed.copyOf().also { bytes ->
                bytes[bytes.size - 32] = 0x80.toByte()
            },
            keySet = keySet,
            vector = vector,
            expected = DefinitionDecodeError.INVALID_SIGNATURE,
        )
        assertDecodeReason(
            signed = signed.copyOf().also { bytes ->
                assertEquals(0x2e.toByte(), bytes[7])
                bytes[7] = 0x2d.toByte()
            },
            keySet = keySet,
            vector = vector,
            expected = DefinitionDecodeError.INVALID_COSE,
        )
        assertDecodeReason(
            signed = mutateProtectedContentType(signed),
            keySet = keySet,
            vector = vector,
            expected = DefinitionDecodeError.INVALID_COSE,
        )
        assertDecodeReason(
            signed = mutatePayloadByteString(signed, field = 10),
            keySet = keySet,
            vector = vector,
            expected = DefinitionDecodeError.OPERATOR_ID_MISMATCH,
        )
        assertDecodeReason(
            signed = mutatePayloadByteString(signed, field = 2),
            keySet = keySet,
            vector = vector,
            expected = DefinitionDecodeError.EVENT_ID_MISMATCH,
        )
        assertDecodeReason(
            signed = signed,
            keySet = readEventDefinitionVector("vectors/negative/event-definition-v1.json")
                .requiredString("substitutedEventKeySetHex")
                .vectorHexBytes(),
            vector = vector,
            expected = DefinitionDecodeError.KEY_SET_DIGEST_MISMATCH,
        )
    }

    @Test
    fun submissionEndpointRejectsWhatTheReferenceUrlParserRejects() {
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        val keySet = vector.requiredString("eventKeySetHex").vectorHexBytes()
        listOf(
            "httpſ://operator.example/submit",
            "https://[not-ipv6]/submit",
            "https://[2001:db8::1/submit",
            "https://[2001:db8::1]]/submit",
            "https://[1.2.3.4::]/submit",
            "https://[2001:db8::1::2]/submit",
            "https://[2001:db8:0:0:0:0:0:0:1]/submit",
            "https://[2001:db8::gg]/submit",
            "https://%zz/submit",
            "https://%2F/submit",
            "https://%00/submit",
            "https://%0B/submit",
            "https://%0C/submit",
            "https://%25/submit",
            "https://%7F/submit",
            "https://%23/submit",
            "https://%40/submit",
            "https://%5C/submit",
            "https://user:pass@operator.example/submit",
            "http://operator.example/submit",
            "https://operator.example:65536/submit",
            "https://operator.example:abc/submit",
        ).forEach { endpoint ->
            assertDecodeReason(
                signed = signedDefinitionWithEndpoint(vector, endpoint),
                keySet = keySet,
                vector = vector,
                expected = DefinitionDecodeError.INVALID_ENDPOINT,
            )
        }
    }

    @Test
    fun asciiUppercaseHttpsSchemeReachesSignatureVerification() {
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        val keySet = vector.requiredString("eventKeySetHex").vectorHexBytes()

        assertDecodeReason(
            signed = signedDefinitionWithEndpoint(vector, "HTTPS://operator.example/submit"),
            keySet = keySet,
            vector = vector,
            expected = DefinitionDecodeError.INVALID_SIGNATURE,
        )
    }

    @Test
    fun percentEncodedHostCharactersAreRejectedByTheEndpointProfile() {
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        val keySet = vector.requiredString("eventKeySetHex").vectorHexBytes()

        assertDecodeReason(
            signed = signedDefinitionWithEndpoint(vector, "https://operator%2D.example/submit"),
            keySet = keySet,
            vector = vector,
            expected = DefinitionDecodeError.INVALID_ENDPOINT,
        )
    }

    @Test
    fun validBracketedIpv6HostsReachSignatureVerification() {
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        val keySet = vector.requiredString("eventKeySetHex").vectorHexBytes()
        listOf(
            "https://[2001:0db8:0000:0000:0000:ff00:0042:8329]/submit",
            "https://[2001:db8::1]/submit",
            "https://[::ffff:192.0.2.128]/submit",
        ).forEach { endpoint ->
            assertDecodeReason(
                signed = signedDefinitionWithEndpoint(vector, endpoint),
                keySet = keySet,
                vector = vector,
                expected = DefinitionDecodeError.INVALID_SIGNATURE,
            )
        }
    }

    private fun assertDecodeReason(
        signed: ByteArray,
        keySet: ByteArray,
        vector: kotlinx.serialization.json.JsonObject,
        expected: DefinitionDecodeError,
    ) {
        val error = assertFailsWith<DefinitionDecodeException> {
            EventDefinitionCborCodec.verify(
                signedBytes = signed,
                encodedKeySet = keySet,
                eventId = vector.vectorEventId(),
                registration = vector.anchorRegistration(),
                record = vector.definitionRecord(),
                at = vector.definitionRecord().validFrom,
            )
        }
        assertEquals(expected, error.reason)
    }

    private fun mutatePayloadByteString(signed: ByteArray, field: Int): ByteArray {
        val result = signed.copyOf()
        val protectedLength = result[3].toInt() and 0xff
        var payloadLengthOffset = 4 + protectedLength + 1
        assertEquals(0x59.toByte(), result[payloadLengthOffset])
        val payloadLength = ((result[payloadLengthOffset + 1].toInt() and 0xff) shl 8) or
            (result[payloadLengthOffset + 2].toInt() and 0xff)
        val payloadStart = payloadLengthOffset + 3
        val payloadEnd = payloadStart + payloadLength
        val prefix = byteArrayOf(field.toByte(), 0x58, 0x20)
        var valueStart = -1
        for (offset in payloadStart until payloadEnd - prefix.size) {
            if (result.copyOfRange(offset, offset + prefix.size).contentEquals(prefix)) {
                valueStart = offset + prefix.size
                break
            }
        }
        require(valueStart >= 0) { "field $field was not found in the canonical vector" }
        result[valueStart] = (result[valueStart].toInt() xor 1).toByte()
        return result
    }

    private fun mutateProtectedContentType(signed: ByteArray): ByteArray {
        val result = signed.copyOf()
        val protectedLength = result[3].toInt() and 0xff
        val protectedStart = 4
        val protectedEnd = protectedStart + protectedLength
        val contentType = "application/vnd.levarac.event-definition+cbor".encodeToByteArray()
        var valueStart = -1
        for (offset in protectedStart..(protectedEnd - contentType.size)) {
            if (result.copyOfRange(offset, offset + contentType.size).contentEquals(contentType)) {
                valueStart = offset
                break
            }
        }
        require(valueStart >= 0) { "protected content-type was not found in the canonical vector" }
        result[valueStart] = 'x'.code.toByte()
        return result
    }

    private fun signedDefinitionWithEndpoint(
        vector: kotlinx.serialization.json.JsonObject,
        endpoint: String,
    ): ByteArray {
        val original = vector.requiredString("signedEventDefinitionHex").vectorHexBytes()
        val registration = vector.anchorRegistration()
        val payload = CanonicalCbor.encode(
            CanonicalCbor.map(
                CanonicalCbor.uint(1) to CanonicalCbor.uint(1),
                CanonicalCbor.uint(2) to CanonicalCbor.bytes(vector.vectorEventId()),
                CanonicalCbor.uint(3) to CanonicalCbor.bytes(registration.registrarHex.decodeHex(20)),
                CanonicalCbor.uint(4) to CanonicalCbor.bytes(registration.operatorHex.decodeHex(20)),
                CanonicalCbor.uint(5) to CanonicalCbor.bytes("33".repeat(32).decodeHex()),
                CanonicalCbor.uint(6) to CanonicalCbor.bytes(
                    registration.keySetDigestHex.decodeHex(32),
                ),
                CanonicalCbor.uint(7) to CanonicalCbor.uint(1),
                CanonicalCbor.uint(8) to CanonicalCbor.bytes(ByteArray(32)),
                CanonicalCbor.uint(9) to CanonicalCbor.bytes(
                    "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5"
                        .decodeHex(),
                ),
                CanonicalCbor.uint(10) to CanonicalCbor.bytes(
                    "50d8f3689f95e95c30be32dc4e516460dff139c088ab1117af0c104188252949"
                        .decodeHex(),
                ),
                CanonicalCbor.uint(11) to CanonicalCbor.text(endpoint),
                CanonicalCbor.uint(12) to CanonicalCbor.uint(1_799_999_900),
                CanonicalCbor.uint(13) to CanonicalCbor.uint(1_800_086_400),
            ),
        )
        val protectedLength = original[3].toInt() and 0xff
        val protectedHeaders = original.copyOfRange(4, 4 + protectedLength)
        val signature = original.copyOfRange(original.size - 64, original.size)
        return CanonicalCbor.encodeTag(
            tag = 18,
            value = CanonicalCbor.array(
                CanonicalCbor.bytes(protectedHeaders),
                CanonicalCbor.map(),
                CanonicalCbor.bytes(payload),
                CanonicalCbor.bytes(signature),
            ),
        )
    }

    private fun signedDefinitionWithJoinFields(
        vector: kotlinx.serialization.json.JsonObject,
        joinMode: Long?,
        eventCodeHash: ByteArray?,
        legacyKey14Hash: ByteArray? = null,
        organizerClaim: Pair<Long, ByteArray>? = null,
        extraLabel: Long? = null,
    ): ByteArray {
        val original = vector.requiredString("signedEventDefinitionHex").vectorHexBytes()
        val registration = vector.anchorRegistration()
        val fields = mutableListOf(
            CanonicalCbor.uint(1) to CanonicalCbor.uint(1),
            CanonicalCbor.uint(2) to CanonicalCbor.bytes(vector.vectorEventId()),
            CanonicalCbor.uint(3) to CanonicalCbor.bytes(registration.registrarHex.decodeHex(20)),
            CanonicalCbor.uint(4) to CanonicalCbor.bytes(registration.operatorHex.decodeHex(20)),
            CanonicalCbor.uint(5) to CanonicalCbor.bytes("33".repeat(32).decodeHex()),
            CanonicalCbor.uint(6) to CanonicalCbor.bytes(registration.keySetDigestHex.decodeHex(32)),
            CanonicalCbor.uint(7) to CanonicalCbor.uint(1),
            CanonicalCbor.uint(8) to CanonicalCbor.bytes(ByteArray(32)),
            CanonicalCbor.uint(9) to CanonicalCbor.bytes(
                "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5".decodeHex(),
            ),
            CanonicalCbor.uint(10) to CanonicalCbor.bytes(
                "50d8f3689f95e95c30be32dc4e516460dff139c088ab1117af0c104188252949".decodeHex(),
            ),
            CanonicalCbor.uint(11) to CanonicalCbor.text("https://operator.example/v1/observations"),
            CanonicalCbor.uint(12) to CanonicalCbor.uint(1_799_999_900),
            CanonicalCbor.uint(13) to CanonicalCbor.uint(1_800_086_400),
        )
        if (joinMode != null) fields += CanonicalCbor.uint(14) to CanonicalCbor.uint(joinMode)
        if (legacyKey14Hash != null) fields += CanonicalCbor.uint(14) to CanonicalCbor.bytes(legacyKey14Hash)
        if (eventCodeHash != null) fields += CanonicalCbor.uint(15) to CanonicalCbor.bytes(eventCodeHash)
        if (organizerClaim != null) {
            fields += CanonicalCbor.uint(16) to CanonicalCbor.map(
                CanonicalCbor.uint(1) to CanonicalCbor.uint(organizerClaim.first),
                CanonicalCbor.uint(2) to CanonicalCbor.bytes(organizerClaim.second),
            )
        }
        if (extraLabel != null) fields += CanonicalCbor.uint(extraLabel) to CanonicalCbor.uint(1)
        val payload = CanonicalCbor.encode(
            CanonicalCbor.map(*fields.toTypedArray()),
        )
        val protectedLength = original[3].toInt() and 0xff
        val protectedHeaders = original.copyOfRange(4, 4 + protectedLength)
        val signature = original.copyOfRange(original.size - 64, original.size)
        return CanonicalCbor.encodeTag(
            tag = 18,
            value = CanonicalCbor.array(
                CanonicalCbor.bytes(protectedHeaders),
                CanonicalCbor.map(),
                CanonicalCbor.bytes(payload),
                CanonicalCbor.bytes(signature),
            ),
        )
    }

    // --- thegreeting/beid#458: organizer claim (label 16) ---------------------
    //
    // Label 16 is ORTHOGONAL to joinMode (label 14): it may appear with or without
    // it. The decoder therefore selects optional labels by PRESENCE. A decoder that
    // infers WHICH optional labels are present from the payload map's field count
    // accepts the claim only on OPEN definitions, which is the inverse of the
    // reserved-optional contract. The interop bytes below are emitted by
    // levarac/parallax and are the witness for that.

    @Test
    fun organizerClaimDecodesWithoutJoinModeAndIsRetained() {
        val claim = readEventDefinitionVector("vectors/positive/organizer-claim-v1.json")
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        val signedHex = claim.getValue("interop").jsonObject.requiredString("legacyPlusClaimHex")

        val verified = verifyClaimDefinition(vector, signedHex)

        assertEquals(null, verified.definition.joinMode)
        assertEquals(1L, verified.definition.organizerClaim?.method)
        assertEquals(
            "domain-constant-record",
            verified.definition.organizerClaim?.dataToByteArray()?.decodeToString(),
        )
        // Method 1 is a RECOGNISED registry name that this version does not implement.
        // isVerified must be false because nothing has been CHECKED, not merely because the
        // method is unknown. This is the assertion that goes red the day someone implements
        // method 1 and makes the getter conditional on recognition alone.
        assertEquals(false, verified.definition.organizerClaim?.isVerified)
    }

    @Test
    fun organizerClaimDecodesAlongsideJoinModeAndIsRetained() {
        val claim = readEventDefinitionVector("vectors/positive/organizer-claim-v1.json")
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        val interop = claim.getValue("interop").jsonObject

        val gated = verifyClaimDefinition(vector, interop.requiredString("gatedPlusClaimHex"))
        assertEquals(EventJoinMode.GATED, gated.definition.joinMode)
        assertEquals(1L, gated.definition.organizerClaim?.method)

        // Method 1 is a RECOGNISED registry name that this version does not implement, so
        // isVerified is false because nothing has been CHECKED. Do not delete: this is the
        // assertion that fails if a later version makes the getter true on recognition alone.
        assertEquals(false, gated.definition.organizerClaim?.isVerified)

        val open = verifyClaimDefinition(vector, interop.requiredString("openPlusClaimHex"))
        assertEquals(EventJoinMode.OPEN, open.definition.joinMode)
        assertEquals(1L, open.definition.organizerClaim?.method)
        // Same rule as the gated case above, asserted separately because this decodes a
        // SECOND definition: method 1 is recognised, nothing is checked, so isVerified is
        // false. Do not delete when implementing a method.
        assertEquals(false, open.definition.organizerClaim?.isVerified)
    }

    @Test
    fun unrecognisedOrganizerClaimMethodIsRetainedUnverifiedInsteadOfRejected() {
        val claim = readEventDefinitionVector("vectors/positive/organizer-claim-v1.json")
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")

        val verified = verifyClaimDefinition(
            vector,
            claim.requiredString("unknownMethodSignedEventDefinitionHex"),
        )

        assertEquals(99L, verified.definition.organizerClaim?.method)
        assertEquals(false, verified.definition.organizerClaim?.isVerified)
        assertEquals(
            "unrecognised method payload",
            verified.definition.organizerClaim?.dataToByteArray()?.decodeToString(),
        )
    }

    @Test
    fun definitionWithoutAnOrganizerClaimLeavesTheFieldAbsent() {
        val claim = readEventDefinitionVector("vectors/positive/organizer-claim-v1.json")
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")

        val verified = verifyClaimDefinition(
            vector,
            claim.requiredString("absentSignedEventDefinitionHex"),
        )

        assertEquals(null, verified.definition.organizerClaim)
    }

    @Test
    fun accepting16DoesNotMakeTheDecoderAcceptAnUnknownLabel() {
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        // Label 17 is not reserved by the specification and must still be refused.
        // This is the guard on the guard: presence-based decoding must not buy
        // acceptance of the claim by becoming permissive about labels in general.
        val signed = signedDefinitionWithJoinFields(
            vector,
            joinMode = null,
            eventCodeHash = null,
            extraLabel = 17L,
        )

        val error = assertFailsWith<DefinitionDecodeException> { verifyRawClaimDefinition(vector, signed) }
        assertEquals(DefinitionDecodeError.MALFORMED, error.reason)
    }

    @Test
    fun organizerClaimDoesNotLetEventCodeHashSkipJoinMode() {
        val claim = readEventDefinitionVector("vectors/positive/organizer-claim-v1.json")
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        // Keys 1..13, 15 and 16 with 14 omitted. Under count-based decoding this
        // shape could not be expressed at all; presence-based decoding makes it
        // representable, so the prefix-chain rule has to be enforced explicitly.
        val signedHex = claim.getValue("interop").jsonObject
            .requiredString("rejectedClaimWithoutJoinModeHex")

        assertFailsWith<DefinitionDecodeException> {
            verifyClaimDefinition(vector, signedHex)
        }
    }

    @Test
    fun organizerClaimShapeViolationsFailClosedWhileAnUnknownMethodDoesNot() {
        val vector = readEventDefinitionVector("vectors/positive/event-definition-v1.json")
        val refused = listOf(
            0L to ByteArray(16),
            1L to ByteArray(0),
            1L to ByteArray(1_025),
        )
        // signedDefinitionWithJoinFields re-uses the original COSE signature over a new
        // payload, so EVERY definition it builds has an invalid signature. Asserting only
        // that decoding throws would therefore pass on the signature and prove nothing
        // about shape. Assert the REASON: a shape violation must be reported as MALFORMED,
        // which the codec can only do by rejecting before it reaches the signature.
        refused.forEach { (method, data) ->
            val signed = signedDefinitionWithJoinFields(
                vector,
                joinMode = null,
                eventCodeHash = null,
                organizerClaim = method to data,
            )
            val error = assertFailsWith<DefinitionDecodeException>("method=$method data=${data.size}") {
                verifyRawClaimDefinition(vector, signed)
            }
            assertEquals(DefinitionDecodeError.MALFORMED, error.reason, "method=$method data=${data.size}")
        }
        // A method outside the registry is NOT a shape violation, so it must survive the
        // shape gate and fail later on the re-used signature instead of earlier as MALFORMED.
        // Acceptance of an unrecognised method on a CORRECTLY signed definition is proved by
        // unrecognisedOrganizerClaimMethodIsRetainedUnverifiedInsteadOfRejected.
        val unknownMethod = signedDefinitionWithJoinFields(
            vector,
            joinMode = null,
            eventCodeHash = null,
            organizerClaim = 4_096L to ByteArray(1_024),
        )
        val survived = assertFailsWith<DefinitionDecodeException> {
            verifyRawClaimDefinition(vector, unknownMethod)
        }
        assertEquals(DefinitionDecodeError.INVALID_SIGNATURE, survived.reason)
    }

    private fun verifyClaimDefinition(
        vector: kotlinx.serialization.json.JsonObject,
        signedHex: String,
    ): EventDefinitionCborCodec.VerifiedDefinition =
        verifyRawClaimDefinition(vector, signedHex.vectorHexBytes())

    private fun verifyRawClaimDefinition(
        vector: kotlinx.serialization.json.JsonObject,
        signed: ByteArray,
    ): EventDefinitionCborCodec.VerifiedDefinition =
        verifyExtendedDefinition(
            vector,
            signed.toHexWithoutPrefix(),
            definitionDigestHex(signed),
        )

    /**
     * The anchored definition digest is domain-separated, not a bare SHA-256 of the signed
     * bytes. The separator is fixed by the protocol and lives in parallax's
     * wire-identifiers.ts, whose digest this repository already pins, so a change to it
     * fails ParallaxEventDefinitionSourceChecksumTest rather than silently rotting here.
     */
    private fun definitionDigestHex(signed: ByteArray): String =
        Sha256.digest(
            "levarac:event-definition-digest:v1\u0000".encodeToByteArray() + signed,
        ).toHexWithoutPrefix()

    private fun verifyExtendedDefinition(
        vector: kotlinx.serialization.json.JsonObject,
        signedHex: String,
        digestHex: String,
    ): EventDefinitionCborCodec.VerifiedDefinition {
        val legacyRecord = vector.definitionRecord()
        val record = RegistryDefinitionRecord(
            sequence = legacyRecord.sequence,
            previousDefinitionDigestHex = legacyRecord.previousDefinitionDigestHex,
            definitionDigestHex = digestHex,
            validFrom = legacyRecord.validFrom,
            validUntil = legacyRecord.validUntil,
            anchoredAt = legacyRecord.anchoredAt,
        )
        return EventDefinitionCborCodec.verify(
            signedBytes = signedHex.vectorHexBytes(),
            encodedKeySet = vector.requiredString("eventKeySetHex").vectorHexBytes(),
            eventId = vector.vectorEventId(),
            registration = vector.anchorRegistration(),
            record = record,
            at = record.validFrom,
        )
    }

    private companion object {
        const val GATED_DEFINITION_DIGEST_HEX =
            "8c3cee30c9bdd2982d3c6a3e19e0c71543e7e558c9f2af066238b8e39e66c100"
        const val GATED_SIGNED_DEFINITION_HEX =
            "d284583ea301382e03782d6170706c69636174696f6e2f766e642e6c6576617261632e6576656e742d646566696e6974696f6e2b63626f720448f5df3c6eefaf5217a059013dae01010258205d5891b92a9a6597aa2c58586fd2fdf3974f40f732b9a319ec9f3fc4d7ab319503541111111111111111111111111111111111111111045422222222222222222222222222222222222222220558203333333333333333333333333333333333333333333333333333333333333333065820cba59e50c7666ef2468a14f2e53f04decfd078933cd245a9a2d77532eb23b7000701085820000000000000000000000000000000000000000000000000000000000000000009582102c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee50a582050d8f3689f95e95c30be32dc4e516460dff139c088ab1117af0c1041882529490b782868747470733a2f2f6f70657261746f722e6578616d706c652f76312f6f62736572766174696f6e730c1a6b49d19c0d1a6b4b23800e0158402fe1ac328efc01dfa6e728171d6aff971fee83be06a71b4a92496f3926cc741e30e805dd27f66640976d68367a0d638a53e7c32a8d4d32c6deb1016ac99332bb"
        const val OPEN_DEFINITION_DIGEST_HEX =
            "534c58ee5752f3835863892eee4388ac99b2ecec8ef1287efb902d179e454026"
        const val OPEN_SIGNED_DEFINITION_HEX =
            "d284583ea301382e03782d6170706c69636174696f6e2f766e642e6c6576617261632e6576656e742d646566696e6974696f6e2b63626f720448f5df3c6eefaf5217a0590147af01010258205d5891b92a9a6597aa2c58586fd2fdf3974f40f732b9a319ec9f3fc4d7ab319503541111111111111111111111111111111111111111045422222222222222222222222222222222222222220558203333333333333333333333333333333333333333333333333333333333333333065820cba59e50c7666ef2468a14f2e53f04decfd078933cd245a9a2d77532eb23b7000701085820000000000000000000000000000000000000000000000000000000000000000009582102c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee50a582050d8f3689f95e95c30be32dc4e516460dff139c088ab1117af0c1041882529490b782868747470733a2f2f6f70657261746f722e6578616d706c652f76312f6f62736572766174696f6e730c1a6b49d19c0d1a6b4b23800e000f489adc61d60dda843e584057ed6756de81dd41140f2606dee0893c16aac6d8d6df90f29037a785641cb0c7385acd9190cf092af925865d6548601174a8f878d25e1b9b3b1f6f0f44d38c38"
    }
}

private fun ByteArray.toHexWithoutPrefix(): String = buildString(size * 2) {
    for (byte in this@toHexWithoutPrefix) {
        val value = byte.toInt() and 0xff
        append("0123456789abcdef"[value ushr 4])
        append("0123456789abcdef"[value and 0x0f])
    }
}
