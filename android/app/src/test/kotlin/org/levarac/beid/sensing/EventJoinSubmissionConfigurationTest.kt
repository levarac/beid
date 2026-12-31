package org.levarac.beid.sensing

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.levarac.beid.persistence.BindingRecordStore
import org.levarac.beid.persistence.SelfProofRecordStore
import org.levarac.beid.persistence.SubmissionRecordStore
import org.levarac.beid.shared.jointestsupport.createEventDefinitionResolutionForTesting
import org.levarac.parallax.registry.EventDefinitionResolution
import org.levarac.parallax.submission.createSubmissionOperatorConfiguration
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class EventJoinSubmissionConfigurationTest {
    @Test
    fun localOnlyWithSavedPermission() = localOnly(savedPermission = true)

    @Test
    fun localOnlyWithoutPermission() = localOnly(savedPermission = false)

    @Test
    fun localOnlyAfterUpgradeWithQueuedObservation() = localOnly(savedPermission = true, upgrade = true)

    @Test
    fun localOnlyAfterRestartWithUnconfirmedSubmission() =
        localOnly(savedPermission = true, upgrade = true, unconfirmed = true)

    private fun localOnly(savedPermission: Boolean, upgrade: Boolean = false, unconfirmed: Boolean = false) = runTest {
        val directory = Files.createTempDirectory("local-observations").toFile()
        val transport = JoinSubmissionFixture()
        val client = transport.client(backgroundScope)
        val now = NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS
        fun launch(sendingEnabled: Boolean = false) = WindowObservationRuntimeOwner(sendingEnabled = sendingEnabled).acquire(
            directory, signingCryptography(), { now / 1_000.0 }, client,
        )
        val permission = ReportSending.defaultFile(directory)
        if (savedPermission) assertTrue(permission.createNewFile())
        // Only a window of a build that can send gets as far as a report in flight.
        var runtime = launch(sendingEnabled = unconfirmed)
        try {
            runtime.recoverAfterRelaunch()
            runtime.updateContext(WindowObservationContext(
                eventCode = "community-meetup",
                eventIdHex = NearbyEventPromotionFixture.EVENT_ID_HEX,
                eventDefinitionDigestHex = NearbyEventPromotionFixture.DEFINITION_HASH_HEX,
                definitionPeriod = VALID_FROM..VALID_UNTIL,
                submissionConfiguration = expectedConfiguration,
            ))
            // Seed the previous installation without contacting the operator.
            if (upgrade) runtime.submissionDrain.close()
            runtime.accumulator.observe(NearbyEventPromotionFixture.ENIN, "01" + "11".repeat(16), REPORTER, recording = true)
            assertTrue(runtime.accumulator.close())
            val artifact = directory.resolve("canonical-observations-v1").listFiles().orEmpty().single()
            val signedBytes = artifact.readBytes()
            assertTrue(signedBytes.isNotEmpty())
            if (unconfirmed) {
                // The last process died after the durable transition but before acknowledgement.
                assertNotNull(runtime.accumulator.beginNextSubmissionAttempt(now))
            }
            if (upgrade) {
                runCurrent()
                assertTrue(transport.requests.isEmpty())
                runtime = launch()
                runtime.recoverAfterRelaunch()
            }
            runtime.drainPendingSubmissions()
            runCurrent()
            assertEquals(emptyList<String>(), transport.requests.map { it.method }, "no POST or receipt GET")
            // Even a future caller of either consent entry point cannot enable this build.
            assertFalse(runtime.reportSending.choice.value.isAsking)
            runtime.reportSending.answerAtJoin(allows = true)
            runtime.reportSending.answer(allows = true)
            runCurrent()
            assertTrue(transport.requests.isEmpty())
            assertContentEquals(signedBytes, artifact.readBytes())
            assertEquals(savedPermission, permission.exists())
            assertFalse(runtime.reportSending.choice.value.isAllowed)
        } finally {
            runtime.submissionDrain.close()
            client.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun nearbyJoinSubmitsVerifiedSettingsAfterRestartWithRegistryOffline() = restart(nearby = true, expired = false)

    @Test
    fun nearbyJoinSubmitsVerifiedSettingsAfterDefinitionExpires() = restart(nearby = true, expired = true)

    @Test
    fun manualJoinSubmitsVerifiedSettingsAfterRestartWithRegistryOffline() = restart(nearby = false, expired = false)

    @Test
    fun manualJoinSubmitsVerifiedSettingsAfterDefinitionExpires() = restart(nearby = false, expired = true)

    private fun restart(nearby: Boolean, expired: Boolean) = runTest {
        val directory = Files.createTempDirectory("join-submission-config").toFile()
        var now = NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS
        val registry = OneReadRegistry()
        val firstTransport = JoinSubmissionFixture()
        val firstClient = firstTransport.client(backgroundScope)
        val firstOwner = WindowObservationRuntimeOwner(sendingEnabled = true)
        val cryptography = signingCryptography()
        val firstRuntime = firstOwner.acquire(directory, cryptography, { now / 1_000.0 }, firstClient, registry)
        val engine = FakeEventJoinEngine()
        val first = coordinator(directory, engine, firstOwner, registry, cryptography) { now }
        var second: EventJoinCoordinator? = null
        var secondRuntime: WindowObservationRuntime? = null
        val secondTransport = JoinSubmissionFixture()
        val secondClient = secondTransport.client(backgroundScope)
        try {
            // Finish the empty startup recovery before any observations arrive.
            firstRuntime.reportSending.answer(allows = true)
            withContext(Dispatchers.IO) { firstRuntime.recoverAfterRelaunch() }
            if (nearby) {
                engine.emitVerifiedEnvelopeV2("nearby", NearbyEventPromotionFixture.CONTAINER, NearbyEventPromotionFixture.ENIN)
                runCurrent()
                first.joinNearbyEvent(NearbyEventPromotionFixture.EVENT_CODE_HASH)
            } else {
                first.joinEvent("community-meetup")
            }
            runCurrent()
            assertEquals(1, engine.joinEventCalls)
            assertSame(firstRuntime.reportSending, first.reportSending)
            // The nearby refresh times out. Its failure must leave the original settings intact.
            val admissionReads = if (nearby) 2 else 1
            assertEquals(admissionReads, registry.definitionReads)
            repeat(3) { index ->
                engine.emitDetection(NearbyEventPromotionFixture.ENIN, "01" + "${index + 1}".repeat(32), "peer-$index", REPORTER)
            }
            // End the business window with delivery suspended, as if the process
            // died after the durable close and before its first network request.
            firstRuntime.submissionDrain.close()
            now += 10_000
            firstRuntime.reportSending.withdraw()
            firstRuntime.reportSending.reportWaits()
            assertFalse(firstRuntime.reportSending.choice.value.isAsking, "nothing asks during the session")
            first.leaveEvent()
            runCurrent()
            firstRuntime.reportSending.reportWaits()
            assertTrue(firstRuntime.reportSending.choice.value.isAsking, "the session has ended")
            firstRuntime.reportSending.answer(allows = true)
            first.dispose()
            val artifact = directory.resolve("canonical-observations-v1").listFiles().orEmpty().single()
            val signedBytes = artifact.readBytes()
            val recordFile = SubmissionRecordStore.defaultFile(directory)
            val windowId = SubmissionRecordStore(recordFile).records.single().windowId
            assertTrue(firstTransport.requests.isEmpty())

            registry.failure = if (expired) "definition_validity_mismatch" else "timeout"
            now = if (expired) (VALID_UNTIL + 1) * 1_000 else now + 60_000
            // New owners, stores, coordinator and drain: nothing in the first
            // process's context or caches may supply the submission settings.
            val secondOwner = WindowObservationRuntimeOwner(sendingEnabled = true)
            val restoredRuntime = secondOwner.acquire(directory, signingCryptography(), { now / 1_000.0 }, secondClient, registry)
            secondRuntime = restoredRuntime
            // Complete startup recovery before the replacement coordinator
            // acquires this process runtime, so its asynchronous startup cannot
            // race the assertions on the deterministic HTTP dispatcher.
            withContext(Dispatchers.IO) { restoredRuntime.recoverAfterRelaunch() }
            runCurrent()
            second = coordinator(directory, FakeEventJoinEngine(), secondOwner, registry, signingCryptography()) { now }

            assertEquals(admissionReads, registry.definitionReads, "restart must use the window's verified settings without a registry read")
            val posted = secondTransport.requests.single { it.method == "POST" }
            assertEquals("$ENDPOINT/v1/observations", posted.url)
            assertContentEquals(signedBytes, posted.body, "send exactly the original signed observation")
            val restored = assertNotNull(SubmissionRecordStore(recordFile).recordFor(windowId))
            assertEquals(ENDPOINT, restored.submissionEndpoint)
            assertEquals(RECEIPT_KEY, restored.receiptPublicKeyHex)
            assertEquals(expectedConfiguration.operatorId.toByteArray().hex(), restored.operatorIdHex)
            assertEquals(NearbyEventPromotionFixture.DEFINITION_HASH_HEX, restored.eventDefinitionDigestHex)
            assertEquals(VALID_FROM, restored.validFrom)
            assertEquals(VALID_UNTIL, restored.validUntil)
            assertNull(restored.unresolvedReason)
            assertNull(restored.terminalErrorCode, "a temporary operator failure must keep this queued window retryable")
            assertContentEquals(signedBytes, artifact.readBytes())
        } finally {
            firstRuntime.submissionDrain.close()
            secondRuntime?.submissionDrain?.close()
            first.dispose()
            second?.dispose()
            firstClient.close()
            secondClient.close()
            directory.deleteRecursively()
        }
    }

    internal class OneReadRegistry : EventJoinRegistry {
        var definitionReads = 0
        var failure: String? = null
        private val resolution = JoinSubmissionFixture.withSubmissionConfiguration(
            createEventDefinitionResolutionForTesting(
                eventIdHex = NearbyEventPromotionFixture.EVENT_ID_HEX,
                definitionHashHex = NearbyEventPromotionFixture.DEFINITION_HASH_HEX,
                blockHashHex = NearbyEventPromotionFixture.BLOCK_HASH_HEX,
                eventCodeHashHex = NearbyEventPromotionFixture.EVENT_CODE_HASH,
                validFromEpochSeconds = VALID_FROM,
                validUntilEpochSeconds = VALID_UNTIL,
                keySetDigestHex = NearbyEventPromotionFixture.KEY_SET_DIGEST,
            ),
            expectedConfiguration,
        )

        override fun resolveEventId(code: String, completion: (String?, String?) -> Unit) =
            completion(NearbyEventPromotionFixture.EVENT_ID_HEX, null)

        override fun resolveEventDefinition(
            eventIdHex: String,
            useTimeEpochSeconds: Long,
            completion: (EventDefinitionResolution?, String?) -> Unit,
        ) {
            definitionReads++
            assertEquals(NearbyEventPromotionFixture.EVENT_ID_HEX, eventIdHex)
            completion(resolution.takeIf { failure == null && definitionReads == 1 }, failure ?: "timeout".takeIf { definitionReads > 1 })
        }

        val nearby = object : NearbyEventRegistry {
            override fun resolveEventIdByCodeHash(hashHex: String, completion: (NearbyEventIdLookup) -> Unit): NearbyEventRegistryRequest =
                error("the verified envelope already supplies the canonical event ID")

            override fun resolveEventDefinition(
                eventIdHex: String,
                useTimeEpochSeconds: Long,
                completion: (NearbyEventDefinitionVerification) -> Unit,
            ): NearbyEventRegistryRequest {
                this@OneReadRegistry.resolveEventDefinition(eventIdHex, useTimeEpochSeconds) { answer, _ ->
                    completion(
                        answer?.let { NearbyEventDefinitionVerification.fromResolution(it) }
                            ?: NearbyEventDefinitionVerification(false, null, null, null, null, null),
                    )
                }
                return NearbyEventRegistryRequest {}
            }
        }
    }

    /** Also the parts of [SendObservationsEndToEndTest]. */
    internal companion object {
        const val ENDPOINT = "https://operator.example/submit"
        const val SIGNING_KEY = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
        const val RECEIPT_KEY = "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5"
        const val REPORTER = "0110101010101010101010101010101010"
        const val VALID_FROM = NearbyEventPromotionFixture.VALID_FROM_ENIN * 300
        const val VALID_UNTIL = (NearbyEventPromotionFixture.VALID_THROUGH_ENIN + 1) * 300 - 1
        val expectedConfiguration = requireNotNull(createSubmissionOperatorConfiguration(
            endpoint = ENDPOINT,
            receiptPublicKeyHex = RECEIPT_KEY,
            eventIdHex = NearbyEventPromotionFixture.EVENT_ID_HEX,
            eventDefinitionDigestHex = NearbyEventPromotionFixture.DEFINITION_HASH_HEX,
            validFrom = VALID_FROM,
            validUntil = VALID_UNTIL,
        ))

        fun TestScope.coordinator(
            directory: File,
            engine: FakeEventJoinEngine,
            owner: WindowObservationRuntimeOwner,
            registry: OneReadRegistry,
            cryptography: SensingCryptography,
            now: () -> Long,
        ) = EventJoinCoordinator(
            engine = engine,
            nowEpochMillis = now,
            coroutineScope = backgroundScope,
            sensingCryptography = cryptography,
            selfProofRecordStore = SelfProofRecordStore(SelfProofRecordStore.defaultFile(directory)),
            bindingRecordStore = BindingRecordStore(BindingRecordStore.defaultFile(directory)),
            ledgerFilesDir = directory,
            checkpointDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
            windowObservationRuntimeOwner = owner,
            nearbyRegistry = registry.nearby,
            joinRegistry = registry,
            checkpointRuntimeOwner = SessionCheckpointRuntimeOwner(),
        )

        fun signingCryptography() = object : FakeSensingCryptography(eventSigningPublicKeyResult = SIGNING_KEY.fixtureHexBytes()) {
            override fun signWindowReport(eventCode: String, bytes: ByteArray): SensingRecoverableSignature {
                val (r, s) = TestSecp256k1.sign(MessageDigest.getInstance("SHA-256").digest(bytes), 1)
                return SensingRecoverableSignature(r, s, 0)
            }
        }
    }
}

private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
