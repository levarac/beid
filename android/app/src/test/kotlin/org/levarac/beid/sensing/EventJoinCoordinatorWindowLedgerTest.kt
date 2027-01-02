package org.levarac.beid.sensing

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.levarac.beid.persistence.BindingRecordStore
import org.levarac.beid.persistence.SelfProofRecordStore
import org.levarac.beid.persistence.UnsentWindowLedgerStore
import org.levarac.beid.persistence.WindowObservationDraftStore
import org.levarac.beid.shared.report.createUnsentWindowObservationRecoveryInput
import org.levarac.beid.shared.report.reconcileUnsentWindowLedgerAfterRelaunch
import org.levarac.parallax.observation.ObservationPreparationResult
import org.levarac.parallax.observation.createMutualSensingWindowEvidence
import org.levarac.parallax.observation.prepareMutualSensingObservation

/**
 * Window bookkeeping around the join gate (beid#374).
 *
 * ## Two tests moved to `shared/`, and what that costs here
 *
 * `joiningAnotherEventClosesTheOpenWindowBeforeAcceptingItsDetections` and
 * `replacementCoordinatorContinuesAndClosesTheSameWindowExactlyOnce` used to
 * live here and now live in `shared/`'s observation suite. They asserted on
 * the *signed* observation structure, and that assertion cannot be made in
 * this module any more.
 *
 * The reason is worth stating exactly, because it is not fixture sloppiness.
 * Their canned signature verified because THE OLD CONTEXT WAS THE CONFORMANCE
 * VECTOR'S CONTEXT — same window id, event id, definition digest, observer
 * key, `finalizedAt`, ENIN and participant commitment. The join gate now
 * sources event identity from barnard's B005 vector instead, so that structure
 * is UNREACHABLE BY CONSTRUCTION: no arrangement of fixture values is both the
 * observation vector's context and a promoted candidate. And the window never
 * closes without a signature that verifies — `signWithCompactSignatureHex`
 * throws and the window is given up (beid#1115) — so substituting ledger
 * assertions here was not an option either; they sit downstream of the throw.
 *
 * **The residual coverage gap, stated rather than left as an absence:** before
 * this change, `signatureStructureHex` appeared in exactly two tests in the
 * whole app test module — those two — and
 * [WindowObservationAccumulatorTest] never asserted that a context's
 * `eventIdHex` or definition digest reach the signed structure. After the
 * move, `shared/` covers accumulator-input to signed-structure, and the shared
 * issuer suite covers the capability carrying the right digest. What nothing
 * covers is the step BETWEEN them: [EventJoinCoordinator] building a
 * [WindowObservationContext] out of the capability. That link is uncovered and
 * is filed as a follow-up rather than pretended away.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EventJoinCoordinatorWindowLedgerTest {
    @Test
    fun recoveryFinishesBeforeTheFirstLiveDraftIsWritten() = runTest {
        val directory = Files.createTempDirectory("window-recovery").toFile()
        val ledger = UnsentWindowLedgerStore.defaultFile(directory)
        check(ledger.mkdirs())
        val drafts = WindowObservationDraftStore(WindowObservationDraftStore.defaultFile(directory))
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val cryptography = vectorCryptography()
        val session = coordinator(engine, directory, WindowObservationRuntimeOwner(), cryptography, registry)
        promoteVectorCandidate(engine, registry, DEFINITION_A, BLOCK_A)
        check(ledger.delete())

        session.joinNearbyEvent(NearbyEventPromotionFixture.EVENT_CODE_HASH)
        engine.emitDetection(6_000_000L, RPID_ONE, "device-1", REPORTER_RPID)
        assertIs<EventJoinUiState.Sensing>(session.state.value)
        assertTrue(drafts.load() == null)
        runCurrent()

        assertEquals("0111111111111111111111111111111111", drafts.load()?.observedRpidAt(0))
        assertFalse(cryptography.calls.any { it is FakeSensingCryptography.Call.SignWindowReport })
        session.leaveEvent()
        runCurrent()
        assertEquals(1, cryptography.calls.count { it is FakeSensingCryptography.Call.SignWindowReport })
    }

    @Test
    fun composeSeesSendingBecomeAvailableAfterTheLedgerOpens() = runTest {
        val directory = Files.createTempDirectory("window-sending").toFile()
        val ledger = UnsentWindowLedgerStore.defaultFile(directory)
        check(ledger.mkdirs())
        val session = coordinator(FakeEventJoinEngine(), directory, WindowObservationRuntimeOwner())
        val observer = SnapshotStateObserver { it() }
        var invalidated = false
        observer.start()
        try {
            observer.observeReads(session, { invalidated = true }) {
                assertTrue(session.reportSending == null)
            }
            check(ledger.delete())
            session.drainPendingSubmissionsOnForeground()
            Snapshot.sendApplyNotifications()
            assertTrue(invalidated)
            assertTrue(session.reportSending != null)
        } finally {
            observer.stop()
        }
    }

    @Test
    fun nextWindowUsesTheJoinedEventAfterTheLedgerBecomesReadable() = runTest {
        val directory = Files.createTempDirectory("window-ledger").toFile()
        val ledger = UnsentWindowLedgerStore.defaultFile(directory)
        check(ledger.mkdirs())
        val retained = ledger.resolve("retained").apply { writeText("original") }
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val owner = WindowObservationRuntimeOwner()
        val cryptography = vectorCryptography()
        val session = coordinator(engine, directory, owner, cryptography, registry)
        joinPromotedVectorEvent(session, engine, registry)
        engine.emitDetection(5_999_999L, RPID_ONE, "device-1", REPORTER_RPID)
        assertEquals("original", retained.readText())
        assertTrue(session.reportSending == null)

        check(retained.delete())
        check(ledger.delete())
        owner.acquire(directory, cryptography, { 1_800_000_000.0 }).recoverAfterRelaunch()
        engine.emitDetection(6_000_000L, RPID_TWO, "device-2", REPORTER_RPID)
        runCurrent()

        val draft = WindowObservationDraftStore(WindowObservationDraftStore.defaultFile(directory)).load()
        assertEquals(6_000_000L, draft?.enin)
        assertEquals("5d5891b92a9a6597aa2c58586fd2fdf3974f40f732b9a319ec9f3fc4d7ab3195", draft?.eventIdHex)
        assertEquals("0122222222222222222222222222222222", draft?.observedRpidAt(0))
    }

    @Test
    fun unreadableLedgerKeepsSendingUnavailableUntilForegroundCanOpenIt() = runTest {
        val directory = Files.createTempDirectory("window-ledger").toFile()
        val ledger = UnsentWindowLedgerStore.defaultFile(directory)
        check(ledger.mkdirs())
        val retained = ledger.resolve("retained").apply { writeText("original") }
        val session = coordinator(FakeEventJoinEngine(), directory, WindowObservationRuntimeOwner())

        session.drainPendingSubmissionsOnForeground()
        assertTrue(session.reportSending == null)
        assertEquals("original", retained.readText())

        check(retained.delete())
        check(ledger.delete())
        session.drainPendingSubmissionsOnForeground()
        assertTrue(session.reportSending != null)
    }

    /**
     * The link the moved tests used to cover, recovered here without a signer.
     *
     * [FakeSensingCryptography] appends its [FakeSensingCryptography.Call.SignWindowReport]
     * record BEFORE the observation layer verifies the signature it returns, so
     * the bytes the host actually asked to have signed are observable even
     * though the canned signature cannot verify for this structure. The verify
     * failure is therefore expected, and leaving the event must survive it
     * (beid#1115): this test is about what reached the signer, not about the
     * signature coming back.
     */
    @Test
    fun theJoinedEventIdentityReachesTheBytesTheHostSigns() = runTest {
        val directory = Files.createTempDirectory("window-signed-identity").toFile()
        val windowId = java.util.UUID.fromString("00112233-4455-6677-8899-aabbccddeeff")
        val finalizedAt = NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS.toDouble() / 1_000.0
        val owner = WindowObservationRuntimeOwner(
            newWindowId = { windowId },
            ledgerInstanceId = { "000102030405060708090a0b0c0d0e0f" },
        )
        val cryptography = vectorCryptography()
        // Complete startup recovery before the live window can leave a draft.
        // Its intentionally unverifiable signature must be observed only at close.
        owner.acquire(
            filesDir = directory,
            cryptography = cryptography,
            nowEpochSeconds = { finalizedAt },
        ).recoverAfterRelaunch()
        val engine = FakeEventJoinEngine()
        val registry = FakeNearbyEventRegistry()
        val coordinator = coordinator(engine, directory, owner, cryptography, registry)
        joinPromotedVectorEvent(coordinator, engine, registry, DEFINITION_A, BLOCK_A)
        val firstDetectionEnin = NearbyEventPromotionFixture.ENIN - 1
        engine.emitDetection(firstDetectionEnin, RPID_ONE, "device-1", REPORTER_RPID)
        assertFalse(cryptography.calls.any { it is FakeSensingCryptography.Call.SignWindowReport })

        // The canned signature cannot verify for a structure the conformance
        // vector was not signed over. Everything this test asserts happened
        // before that point.
        coordinator.leaveEvent()
        runCurrent()

        val signingCalls = cryptography.calls.filterIsInstance<FakeSensingCryptography.Call.SignWindowReport>()
        assertEquals(1, signingCalls.size, "leaving after one detection must sign the first eligible window once")
        val sign = signingCalls.single()
        assertEquals(NearbyEventPromotionFixture.EVENT_ID_HEX, sign.eventCode)
        val signatureStructureHex = sign.bytes.toHexString()
        assertTrue(
            NearbyEventPromotionFixture.EVENT_ID_HEX in signatureStructureHex,
            "the joined event's canonical id must reach the bytes the host signs",
        )
        assertTrue(
            DEFINITION_A in signatureStructureHex,
            "the definition digest the capability carried must reach those bytes too",
        )
        val expectedEvidence = requireNotNull(
            createMutualSensingWindowEvidence(
                idHex = windowId.toString().replace("-", ""),
                eventIdHex = NearbyEventPromotionFixture.EVENT_ID_HEX,
                eventDefinitionDigestHex = DEFINITION_A,
                observerHex = PUBLIC_KEY,
                finalizedAt = finalizedAt,
                reporterRpidHex = REPORTER_RPID,
                enin = firstDetectionEnin,
                observedRpidHexes = listOf(RPID_ONE),
            ),
        )
        val expected = assertIs<ObservationPreparationResult.Eligible>(
            prepareMutualSensingObservation(expectedEvidence),
        )
        assertContentEquals(
            expected.prepared.signatureStructure.toByteArray(),
            sign.bytes,
            "the window signer must receive the first detection's ENIN and its single observed RPID",
        )
        // No absence assertion here on purpose: only DEFINITION_A is ever
        // joined in this test, so asserting DEFINITION_B's absence could not
        // fail. The falsifiable form of that property lives in
        // WindowObservationAccumulatorTest.beginningASecondEventClosesTheFirstEventsOpenWindow,
        // where a second event genuinely exists.
    }

    @Test
    fun aDisposedCoordinatorsLateLookupAnswerNeverReachesADefinitionRead() = runTest {
        val engine = FakeEventJoinEngine()
        var lookup: ((NearbyEventIdLookup) -> Unit)? = null
        var definitionReads = 0
        val registry = object : NearbyEventRegistry {
            override fun resolveEventIdByCodeHash(
                hashHex: String,
                completion: (NearbyEventIdLookup) -> Unit,
            ): NearbyEventRegistryRequest {
                lookup = completion
                return NearbyEventRegistryRequest {}
            }

            override fun resolveEventDefinition(
                eventIdHex: String,
                useTimeEpochSeconds: Long,
                completion: (NearbyEventDefinitionVerification) -> Unit,
            ): NearbyEventRegistryRequest {
                definitionReads++
                return NearbyEventRegistryRequest {}
            }
        }
        val coordinator = coordinator(
            engine, Files.createTempDirectory("window-late-lookup").toFile(),
            WindowObservationRuntimeOwner(), nearbyRegistry = registry,
        )
        engine.emitHint("peripheral", "Event", NearbyEventPromotionFixture.EVENT_CODE_HASH_BYTES)
        runCurrent()
        val answer = requireNotNull(lookup)
        assertEquals(0, definitionReads)
        coordinator.dispose()

        answer(NearbyEventIdLookup(true, NearbyEventPromotionFixture.EVENT_ID_HEX, null))
        runCurrent()
        assertEquals(0, definitionReads)
    }

    @Test
    fun aDisposedCoordinatorsLateDefinitionAnswerLeavesItsReplacementSensing() = runTest {
        val directory = Files.createTempDirectory("window-late-context").toFile()
        val owner = WindowObservationRuntimeOwner(
            newWindowId = { java.util.UUID.fromString("00112233-4455-6677-8899-aabbccddeeff") },
            ledgerInstanceId = { "000102030405060708090a0b0c0d0e0f" },
        )
        val cryptography = vectorCryptography()
        val firstEngine = FakeEventJoinEngine()
        // The first coordinator's registry read never answers before the
        // coordinator that asked for it is destroyed, which is the only way its
        // answer can arrive late enough to collide with a replacement.
        val firstRegistry = FakeNearbyEventRegistry()
        val first = coordinator(firstEngine, directory, owner, cryptography, firstRegistry)
        firstEngine.emitVerifiedEnvelopeV2(
            "peripheral-vector",
            NearbyEventPromotionFixture.CONTAINER,
            NearbyEventPromotionFixture.ENIN,
        )
        runCurrent()

        first.dispose()

        val replacementEngine = FakeEventJoinEngine()
        val replacementRegistry = FakeNearbyEventRegistry()
        val replacement = coordinator(replacementEngine, directory, owner, cryptography, replacementRegistry)
        joinPromotedVectorEvent(replacement, replacementEngine, replacementRegistry, DEFINITION_B, BLOCK_B)

        // The dead coordinator's definition read finally answers. Disposal
        // advanced its callback generation, so the answer is discarded before
        // it can reach any shared runtime state. The v2 direct-ID path starts
        // the definition read without the legacy code-hash lookup.
        firstRegistry.completeDefinition(NearbyEventPromotionFixture.definition(DEFINITION_A, BLOCK_A))
        runCurrent()

        assertEquals(
            NearbyEventPromotionFixture.EVENT_ID_HEX,
            replacementEngine.getCurrentEventCode(),
            "the replacement's session is untouched by the dead coordinator's late answer",
        )
        assertIs<EventJoinUiState.Sensing>(
            replacement.state.value,
            "and it is still the live session, not one the late answer disturbed",
        )
    }

    @Test
    fun configurationDestroyDoesNotCloseTheBusinessWindow() = runTest {
        val directory = Files.createTempDirectory("window-config-destroy").toFile()
        val ledgerFile = directory.resolve("ledger.snapshot")
        val accumulator = WindowObservationAccumulator(
            context = { WindowObservationContext("event", "21".repeat(32), "22".repeat(32), 1_700_000_000L..1_900_000_000L, "ab".repeat(32)) },
            cryptography = FakeSensingCryptography(
                eventSigningPublicKeyResult = PUBLIC_KEY.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
                signWindowReportResult = SensingRecoverableSignature(
                    SIGNATURE_R.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
                    SIGNATURE_S.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
                    0,
                ),
            ),
            ledgerStore = UnsentWindowLedgerStore(ledgerFile),
            draftStore = WindowObservationDraftStore(directory.resolve("draft.snapshot")),
            observationDirectory = directory.resolve("observations"),
            nowEpochSeconds = { 1_800_000_000.0 },
            newWindowId = { java.util.UUID.fromString("00112233-4455-6677-8899-aabbccddeeff") },
            ledgerInstanceId = { "000102030405060708090a0b0c0d0e0f" },
        )
        accumulator.observe(6_000_000, RPID_TWO, REPORTER_RPID, recording = false)
        accumulator.observe(6_000_000, RPID_ONE, REPORTER_RPID, recording = true)
        val engine = FakeEventJoinEngine()
        val coordinator = EventJoinCoordinator(
            engine = engine, nowEpochMillis = { testScheduler.currentTime }, coroutineScope = backgroundScope,
            sensingCryptography = FakeSensingCryptography(),
            selfProofRecordStore = SelfProofRecordStore(newTempRecordFile("self-proofs")),
            bindingRecordStore = BindingRecordStore(newTempRecordFile("binding-records")),
            injectedWindowAccumulator = accumulator,
        )

        coordinator.dispose()

        assertEquals(1L, UnsentWindowLedgerStore(ledgerFile).load()?.persistenceRevision)
        assertEquals(0, directory.resolve("observations").listFiles().orEmpty().size)
    }

    /**
     * The observation context now arrives with the join itself (beid#374), so
     * the identity a coordinator will sign under is chosen here, through the
     * registry answer it gets, rather than fed in afterwards.
     */
    private fun kotlinx.coroutines.test.TestScope.coordinator(
        engine: FakeEventJoinEngine,
        directory: java.io.File,
        owner: WindowObservationRuntimeOwner,
        cryptography: FakeSensingCryptography = vectorCryptography(),
        nearbyRegistry: NearbyEventRegistry = FakeNearbyEventRegistry(),
    ): EventJoinCoordinator = EventJoinCoordinator(
        engine = engine,
        nearbyRegistry = nearbyRegistry,
        nowEpochMillis = { NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS },
        coroutineScope = backgroundScope,
        sensingCryptography = cryptography,
        selfProofRecordStore = SelfProofRecordStore(newTempRecordFile("self-proofs")),
        bindingRecordStore = BindingRecordStore(newTempRecordFile("binding-records")),
        ledgerFilesDir = directory,
        windowObservationRuntimeOwner = owner,
        checkpointDispatcher = StandardTestDispatcher(testScheduler),
    )

    private fun vectorCryptography(): FakeSensingCryptography = FakeSensingCryptography(
        eventSigningPublicKeyResult = PUBLIC_KEY.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
        signWindowReportResult = SensingRecoverableSignature(
            SIGNATURE_R.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
            SIGNATURE_S.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
            0,
        ),
    )

    private companion object {
        const val PUBLIC_KEY = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
        const val REPORTER_RPID = "0110101010101010101010101010101010"
        const val RPID_ONE = "0111111111111111111111111111111111"
        const val RPID_TWO = "0122222222222222222222222222222222"
        const val RPID_THREE = "0133333333333333333333333333333333"
        const val SIGNATURE_R = "d9b39668ed2e92db7226461f059a1ecd06a732bd5bfdae0b23d43390a8025349"
        const val SIGNATURE_S = "462b3ecfaa8305881ad1a8b8960e9f3f1e6770683e0c178543613de942c8b765"
        val DEFINITION_A = "a1".repeat(32)
        val DEFINITION_B = "b2".repeat(32)
        val BLOCK_A = "a3".repeat(32)
        val BLOCK_B = "b4".repeat(32)
    }
}

private fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
