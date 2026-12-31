package org.levarac.beid.sensing

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.levarac.beid.persistence.BindingRecordStore
import org.levarac.beid.persistence.SelfProofRecordStore
import org.levarac.beid.shared.event.EventJoinFailureReason
import org.levarac.beid.ui.screens.EventJoinViewModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * beid#374 — join, key use, recording and relay are permitted only after this
 * host's own registry read verified the event (spec 122's `REGISTRY_VERIFIED`).
 *
 * `joinEventStartsNeitherJoinNorSensingWhenNoRegistryIsConfigured` → iOS `testStartSensingLeavesNoSensingScreenWhenNoRegistryIsConfigured`.
 * `joinEventStartsNeitherJoinNorSensingWhenTheRegistryLookupFails` → iOS `testStartSensingStartsNeitherJoinNorSensingWhenTheRegistryReadFails`.
 * `joinEventStartsNeitherJoinNorSensingWhileTheRegistryLookupIsPending` → iOS `testStartSensingStartsNeitherJoinNorSensingWhileTheRegistryReadIsPending`.
 * `aRefusedJoinLeavesNoRecordingAndNoRelay` → iOS `testARefusedJoinLeavesNoRecordingAndNoRelay` (same name on both).
 *
 * "Pending" is expressed by a registry that never answers, not by a timer:
 * that is exactly the state a slow or unreachable operator endpoint leaves the
 * app in, and it is the case the old code failed hardest — it had already
 * joined and started sensing before the first byte came back.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EventJoinCoordinatorRegistryGateTest {
    @Test
    fun correctedCodeWithdrawsTheLookupBeforeAskingToSend() = runTest {
        val engine = FakeEventJoinEngine()
        val answers = mutableMapOf<String, (String?, String?) -> Unit>()
        val registry = object : EventJoinRegistry by PeriodRegistry(64_800L) {
            override fun resolveEventId(code: String, completion: (String?, String?) -> Unit) {
                answers[code] = completion
            }
        }
        val session = coordinator(engine, registry, nowEpochMillis = { 64_300_000L })
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            val model = EventJoinViewModel(object : EventJoinSession by session {
                override val reportSending = ReportSending(newTempRecordFile("sending"), enabled = true)
            })
            session.joinEvent("first-event")
            runCurrent()
            model.onEventCodeChanged("second-event")
            model.submit()
            assertTrue(model.uiState.value.asksToSendBeforeJoin)
            answers.getValue("first-event")("ab".repeat(32), null)
            runCurrent()
            assertEquals(0, engine.joinEventCalls)
            assertEquals(EventJoinUiState.Idle, session.state.value)
            assertNull(session.scanStopResult.value)
            assertEquals(listOf("first-event"), answers.keys.toList())

            model.answerBeforeJoin(allows = true)
            runCurrent()
            answers.getValue("second-event")("ab".repeat(32), null)
            runCurrent()
            assertEquals(1, engine.joinEventCalls)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun correctedCodeSupersedesAnOutstandingLookup() = runTest {
        val engine = FakeEventJoinEngine()
        val answers = mutableMapOf<String, (String?, String?) -> Unit>()
        val registry = object : EventJoinRegistry by PeriodRegistry(64_800L) {
            override fun resolveEventId(code: String, completion: (String?, String?) -> Unit) {
                answers[code] = completion
            }
        }
        val coordinator = coordinator(engine, registry, nowEpochMillis = { 64_300_000L })
        coordinator.joinEvent("first-event")
        runCurrent()
        coordinator.joinEvent("second-event")
        runCurrent()
        answers.getValue("first-event")("cd".repeat(32), null)
        runCurrent()
        assertEquals(EventJoinUiState.VerifyingRegistry, coordinator.state.value)
        assertEquals(0, engine.joinEventCalls)

        answers.getValue("second-event")("ab".repeat(32), null)
        runCurrent()
        assertEquals(1, engine.joinEventCalls)
        assertEquals("ab".repeat(32), engine.getCurrentEventCode())
    }

    @Test
    fun expiredDetectionStopsTheRadioBeforeTheDelayedTimerAndDisposeConsumesThePendingClose() = runTest {
        val engine = FakeEventJoinEngine()
        var now = 64_798_000L
        val coordinator = coordinator(engine, PeriodRegistry(64_800L), nowEpochMillis = { now })
        var closed = 0
        coordinator.onBindingAttemptInvalidated = { closed++ }
        coordinator.joinEvent("community-meetup")
        runCurrent()
        now = 64_801_000L
        engine.emitDetection(1, "aa", "device-1", timestampMs = now)
        assertEquals(EventJoinEngineState(false, false), engine.engineState)
        assertNull(engine.configuredRelayVerifier)
        assertNull(coordinator.currentProofId)
        coordinator.dispose()
        assertNull(engine.getCurrentEventCode())
        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
        runCurrent()
        assertEquals(1, closed)
        assertEquals(1, engine.disposeCalls)
    }

    @Test
    fun relayCadenceChecksTheWallClockBeforeAdvancingAfterSleep() = runTest {
        val engine = FakeEventJoinEngine()
        var now = 64_300_000L
        val coordinator = coordinator(engine, PeriodRegistry(64_800L), nowEpochMillis = { now })
        coordinator.joinEvent("community-meetup")
        runCurrent()
        now = 64_801_000L
        advanceTimeBy(EventJoinCoordinator.RELAY_DECISION_BOUNDARY_MILLIS)
        runCurrent()
        assertEquals(0, engine.advanceRelayCalls)
        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
        assertEquals(EventJoinEngineState(false, false), engine.engineState)
    }

    @Test
    fun expiryAndStopShareOneRecordIncludingAnAlreadyQueuedDetection() = runTest {
        val engine = FakeEventJoinEngine()
        var now = 64_798_000L
        val coordinator = coordinator(engine, PeriodRegistry(64_800L), nowEpochMillis = { now })
        val file = newTempRecordFile("period-records")
        val rows = org.levarac.beid.persistence.ProofRecordStore(file)
        org.levarac.beid.wireProofRecording(coordinator, ProofRecordingBridge(rows))
        coordinator.joinEvent("community-meetup")
        runCurrent()
        engine.emitDetection(1, "aa", "device-1", timestampMs = now)
        now = 64_802_000L
        engine.emitDetection(1, "bb", "device-2", timestampMs = 64_800_999L)
        assertEquals(EventJoinEngineState(false, false), engine.engineState)
        coordinator.leaveEvent()
        engine.emitDetection(1, "aa", "device-1", timestampMs = 64_797_999L)
        engine.emitDetection(1, "cc", "device-3", timestampMs = 64_801_000L)
        runCurrent()
        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
        val record = org.levarac.beid.persistence.ProofRecordStore(file).records.single()
        assertEquals(64_797_999L, record.firstDetectionMillis)
        assertEquals(64_800_999L, record.lastDetectionMillis)
        assertEquals(2, record.peersVerified)
    }

    private class PeriodRegistry(val last: Long, val extensionStart: Long? = null) : EventJoinRegistry {
        private val id = "ab".repeat(32)
        var reads = 0
        var extensionEnd = last + 10

        override fun resolveEventId(code: String, completion: (String?, String?) -> Unit) = completion(id, null)

        override fun resolveEventDefinition(
            eventIdHex: String,
            useTimeEpochSeconds: Long,
            completion: (org.levarac.parallax.registry.EventDefinitionResolution?, String?) -> Unit,
        ) {
            reads++
            if (reads > 1 && extensionStart == null) return // Offline after admission.
            completion(
                org.levarac.beid.shared.jointestsupport.createEventDefinitionResolutionForTesting(
                    eventIdHex = id,
                    definitionHashHex = "bb".repeat(32),
                    blockHashHex = "cc".repeat(32),
                    validFromEpochSeconds = if (reads == 1) last - 600 else requireNotNull(extensionStart),
                    validUntilEpochSeconds = if (reads == 1) last else extensionEnd,
                    joinMode = org.levarac.parallax.registry.EventJoinMode.OPEN,
                ),
                null,
            )
        }
    }

    @Test
    fun silentSessionStopsBothRadiosAfterTheLastInclusiveSecondEvenWhenOffline() = runTest {
        val engine = FakeEventJoinEngine()
        val registry = PeriodRegistry(64_800L)
        val coordinator = coordinator(engine, registry, nowEpochMillis = { 64_798_000L + testScheduler.currentTime })
        coordinator.joinEvent("community-meetup")
        runCurrent()
        advanceTimeBy(2_999)
        assertIs<EventJoinUiState.Sensing>(coordinator.state.value)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
        assertEquals(EventJoinEngineState(false, false), engine.engineState)
        assertNull(engine.getCurrentEventCode())
        assertEquals(2, registry.reads)
    }

    @Test
    fun extensionMustCoverTheFirstSecondAfterTheOriginalEnd() = runTest {
        for (gap in listOf(false, true)) {
            val engine = FakeEventJoinEngine()
            val start = testScheduler.currentTime
            val registry = PeriodRegistry(64_800L, if (gap) 64_802L else 64_801L)
            val coordinator = coordinator(engine, registry, nowEpochMillis = { 64_798_000L + testScheduler.currentTime - start })
            coordinator.joinEvent("community-meetup")
            runCurrent()
            advanceTimeBy(3_000)
            runCurrent()
            assertEquals(!gap, coordinator.state.value is EventJoinUiState.Sensing)
            advanceTimeBy(10_000)
            runCurrent()
            assertEquals(EventJoinUiState.Idle, coordinator.state.value)
        }
    }

    @Test
    fun twoShortExtensionsKeepRecordingUntilTheSecondExtensionEnds() = runTest {
        val engine = FakeEventJoinEngine()
        val registry = PeriodRegistry(64_800L, extensionStart = 64_799L)
        val coordinator = coordinator(engine, registry, nowEpochMillis = { 64_798_000L + testScheduler.currentTime })
        coordinator.joinEvent("community-meetup")
        runCurrent()

        // At 18:00:01 the first read has extended coverage through 18:00:10.
        advanceTimeBy(3_000)
        runCurrent()
        assertIs<EventJoinUiState.Sensing>(coordinator.state.value)
        registry.extensionEnd = 64_820L

        // No resume or detection triggers another read while the app stays open.
        advanceTimeBy(10_000)
        runCurrent()
        assertIs<EventJoinUiState.Sensing>(coordinator.state.value)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
        assertEquals(EventJoinEngineState(false, false), engine.engineState)
    }

    @Test
    fun detectionTimeFiltersTheRecordWithoutMovingTheLiveClockBackwards() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = coordinator(engine, PeriodRegistry(64_800L), nowEpochMillis = { 64_800_999L })
        val rows = org.levarac.beid.persistence.ProofRecordStore(newTempRecordFile("live-clock-records"))
        org.levarac.beid.wireProofRecording(coordinator, ProofRecordingBridge(rows))
        coordinator.joinEvent("community-meetup")
        runCurrent()
        engine.emitDetection(1, "aa", "device-1", timestampMs = 64_800_999L)
        engine.emitDetection(1, "bb", "device-2", timestampMs = 64_801_000L)
        engine.emitDetection(1, "cc", "device-3", timestampMs = 64_800_001L)
        val metrics = coordinator.scanSessionMetrics.value()
        assertEquals(java.time.Instant.ofEpochMilli(64_800_999L), coordinator.liveRecordStatus.value.firstSightingAt)
        val window = metrics.aggregate!!.windowAt(0)!!
        assertEquals(1, metrics.aggregate!!.windowCount)
        assertEquals(1L, window.windowIndex)
        assertEquals(2, window.peerCount)

        coordinator.leaveEvent()
        assertEquals(2, assertIs<ScanStopResult.Sealed>(coordinator.scanStopResult.value).session.detectedDeviceCount)
    }

    /** The typed code routes the lookup; only the verified canonical ID reaches Barnard. */
    @Test
    fun aHumanCodeJoinsTheVerifiedCanonicalEventAndStartsSensing() = runTest {
        val engine = FakeEventJoinEngine()
        val typedCodes = mutableListOf<String>()
        val definitionIds = mutableListOf<String>()
        val eventId = "ab".repeat(32)
        val registry = object : EventJoinRegistry {
            override fun resolveEventId(code: String, completion: (String?, String?) -> Unit) {
                typedCodes += code
                completion(eventId, null)
            }

            override fun resolveEventDefinition(
                eventIdHex: String,
                useTimeEpochSeconds: Long,
                completion: (org.levarac.parallax.registry.EventDefinitionResolution?, String?) -> Unit,
            ) {
                definitionIds += eventIdHex
                completion(
                    org.levarac.beid.shared.jointestsupport.createEventDefinitionResolutionForTesting(
                        eventIdHex = eventId,
                        definitionHashHex = "bb".repeat(32),
                        blockHashHex = "cc".repeat(32),
                        validFromEpochSeconds = useTimeEpochSeconds - 60,
                        validUntilEpochSeconds = useTimeEpochSeconds + 60,
                        joinMode = org.levarac.parallax.registry.EventJoinMode.OPEN,
                    ),
                    null,
                )
            }
        }
        val coordinator = coordinator(engine, registry)

        coordinator.joinEvent("community-meetup")
        runCurrent()

        assertEquals(listOf("community-meetup"), typedCodes)
        assertEquals(listOf(eventId), definitionIds)
        assertEquals(1, engine.joinEventCalls)
        assertEquals(1, engine.startAutoCalls)
        assertEquals(eventId, engine.getCurrentEventCode())
        assertIs<EventJoinUiState.Sensing>(coordinator.state.value)
    }

    @Test
    fun invalidCodeLogsDistinctRefusalWithoutReadingRegistry() = runTest {
        val lines = mutableListOf<String>()
        val registry = FakeEventJoinRegistry()
        val engine = FakeEventJoinEngine()
        val coordinator = coordinator(engine, registry, diagnosticLog = lines::add)

        coordinator.joinEvent(" \n\t ")
        runCurrent()

        assertEquals(
            listOf(
                diagnostic("unknown", "registry_resolution", "rejected_invalid_code", "none"),
                diagnostic("unknown", "admission", "rejected_verification_failed", "none"),
            ), lines,
        )
        assertEquals(0, registry.lookupRequests)
        assertEquals(0, registry.definitionRequests)
        assertNoJoinAndNoSensing(engine, coordinator)
    }

    @Test
    fun manualJoinWithoutRegistryLogsResolutionRefusalBeforeAdmission() = runTest {
        val lines = mutableListOf<String>()
        val engine = FakeEventJoinEngine()
        val coordinator = coordinator(engine, joinRegistry = null, diagnosticLog = lines::add)

        coordinator.joinEvent("private-join-code")
        runCurrent()

        assertEquals(
            listOf(
                diagnostic("unknown", "registry_resolution", "rejected_no_registry", "none"),
                diagnostic("unknown", "admission", "rejected_verification_failed", "none"),
            ), lines,
        )
        assertNoJoinAndNoSensing(engine, coordinator)
    }

    @Test
    fun manualJoinLogsLookupFailureBeforeAdmissionWithoutReadingDefinition() = runTest {
        val lines = mutableListOf<String>()
        val registry = FakeEventJoinRegistry(FakeEventJoinRegistry.Answer.HOLDS, errorCode = "timeout")
        val engine = FakeEventJoinEngine()
        val coordinator = coordinator(engine, registry, diagnosticLog = lines::add)

        coordinator.joinEvent("private-join-code")
        runCurrent()
        assertEquals(listOf(diagnostic("unknown", "registry_lookup", "started")), lines)
        registry.completeHeldLookup(routed = false)
        runCurrent()

        assertEquals(
            listOf(
                diagnostic("unknown", "registry_lookup", "started"),
                diagnostic("unknown", "registry_lookup", "rejected_network_required"),
                diagnostic("unknown", "admission", "rejected_network_required", "none"),
            ), lines,
        )
        assertEquals(0, registry.definitionRequests)
        assertNoJoinAndNoSensing(engine, coordinator)
    }

    @Test
    fun manualJoinLogsPendingLookupAndDefinitionFailureWithoutRawErrorOrCode() = runTest {
        val lines = mutableListOf<String>()
        val registry = FakeEventJoinRegistry(
            FakeEventJoinRegistry.Answer.HOLDS,
            errorCode = "private-error-rpid-value\nforged_log_line",
        )
        val coordinator = coordinator(FakeEventJoinEngine(), registry, diagnosticLog = lines::add)

        coordinator.joinEvent("private-join-code")
        runCurrent()
        assertEquals(listOf(diagnostic("unknown", "registry_lookup", "started")), lines)

        registry.completeHeldLookup()
        runCurrent()
        assertEquals(
            listOf(
                diagnostic("unknown", "registry_lookup", "started"),
                diagnostic("21212121", "registry_lookup", "success"),
                diagnostic("21212121", "registry_resolution", "started"),
            ), lines,
        )
        registry.completeHeldDefinition()
        runCurrent()
        assertEquals(
            listOf(
                diagnostic("unknown", "registry_lookup", "started"),
                diagnostic("21212121", "registry_lookup", "success"),
                diagnostic("21212121", "registry_resolution", "started"),
                diagnostic("21212121", "registry_resolution", "rejected_unknown"),
                diagnostic("21212121", "admission", "rejected_unknown", "none"),
            ), lines,
        )
    }

    @Test
    fun successfulRegistryReadIsLoggedEvenWhenAdmissionIsRejected() = runTest {
        val lines = mutableListOf<String>()
        val coordinator = coordinator(
            FakeEventJoinEngine(),
            FakeEventJoinRegistry(FakeEventJoinRegistry.Answer.DEFINITION_NOT_ELIGIBLE),
            diagnosticLog = lines::add,
        )
        coordinator.joinEvent("GATED-EVENT")
        runCurrent()
        assertEquals(
            listOf(
                diagnostic("unknown", "registry_lookup", "started"),
                diagnostic("21212121", "registry_lookup", "success"),
                diagnostic("21212121", "registry_resolution", "started"),
                diagnostic("21212121", "registry_resolution", "success"),
                diagnostic("21212121", "admission", "rejected_event_not_active", "none"),
            ), lines,
        )
    }

    private fun diagnostic(id: String, stage: String, outcome: String, attempt: String = "1") =
        "join_stage event_id=$id stage=$stage outcome=$outcome attempt=$attempt retry_at_epoch_ms=none"

    @Test
    fun joinEventStartsNeitherJoinNorSensingWhenTheRegistryLookupFails() = runTest {
        val engine = FakeEventJoinEngine()
        val registry = FakeEventJoinRegistry(FakeEventJoinRegistry.Answer.LOOKUP_FAILS)
        val coordinator = coordinator(engine, registry)

        coordinator.joinEvent("UNREGISTERED-EVENT")
        runCurrent()

        assertNoJoinAndNoSensing(engine, coordinator)
        assertIs<EventJoinUiState.JoinFailed>(coordinator.state.value)
    }

    @Test
    fun aRegistryRejectionIsWrittenToTheReplaceableJoinDiagnosticSink() = runTest {
        val engine = FakeEventJoinEngine()
        val lines = mutableListOf<String>()
        val coordinator = coordinator(
            engine,
            FakeEventJoinRegistry(FakeEventJoinRegistry.Answer.LOOKUP_FAILS),
            diagnosticLog = lines::add,
        )

        coordinator.joinEvent("UNREGISTERED-EVENT")
        runCurrent()

        assertTrue(
            lines.contains(
                "join_stage event_id=unknown stage=admission outcome=rejected_unknown " +
                    "attempt=none retry_at_epoch_ms=none",
            ),
            "diagnostic lines: $lines",
        )
    }

    /**
     * The definition read comes back **empty**, which is what a failed read
     * looks like on this side: `EventJoinRegistry`'s adapter filters a
     * non-successful resolution to `null` before the gate sees it.
     *
     * Renamed in beid#434. It used to be called
     * `…WhenTheDefinitionDoesNotVerify`, which promises the *other* refusal —
     * a definition that arrives and is then judged ineligible. This drives
     * neither more nor less than a null read: `FakeEventJoinRegistry.Answer`
     * has `DEFINITION_FAILS` succeed the routing call and return `null` from
     * `resolveEventDefinition`, exactly as `LOOKUP_FAILS` does. **The two
     * answers differ only in whether `resolveEventId` succeeds.**
     *
     * The fake now builds the real non-null failure through shared test
     * support, then applies the same adapter filter production uses.
     */
    @Test
    fun joinEventStartsNeitherJoinNorSensingWhenTheDefinitionReadReturnsNothing() = runTest {
        val engine = FakeEventJoinEngine()
        val registry = FakeEventJoinRegistry(FakeEventJoinRegistry.Answer.DEFINITION_FAILS)
        val coordinator = coordinator(engine, registry)

        coordinator.joinEvent("ROUTED-BUT-UNVERIFIABLE")
        runCurrent()

        // Pins this test's own name (beid#434). Without it the name is true and
        // nothing enforces it: every assertion below passes just as well when
        // the routing call fails and no definition read is ever made, so the
        // name would silently become false the moment someone edited
        // `FakeEventJoinRegistry.Answer.DEFINITION_FAILS`. Same idiom as
        // `joinEventStartsNeitherJoinNorSensingWhileTheDefinitionReadIsPending`.
        assertEquals(
            1,
            registry.definitionRequests,
            "the definition read must actually have happened for it to have returned nothing",
        )
        assertNoJoinAndNoSensing(engine, coordinator)
        assertIs<EventJoinUiState.JoinFailed>(
            coordinator.state.value,
            "an Event ID that routes but whose definition read comes back empty is not a verified event",
        )
    }

    /**
     * beid#434 — the branch iOS calls `definitionNotEligible`.
     *
     * A read that succeeded is not by itself permission to join. Until the
     * shared test factory landed (beid#473) this could not be expressed from a
     * test on either platform, so a regression that admitted an ineligible
     * definition would have kept both suites green.
     *
     * The definition here is valid and inside its window; the only thing wrong
     * with it is that it is not open admission. So a refusal can only have come
     * from the eligibility rule.
     */
    @Test
    fun joinEventStartsNeitherJoinNorSensingWhenTheDefinitionIsNotOpenAdmission() = runTest {
        val engine = FakeEventJoinEngine()
        val registry = FakeEventJoinRegistry(FakeEventJoinRegistry.Answer.DEFINITION_NOT_ELIGIBLE)
        val coordinator = coordinator(engine, registry)

        coordinator.joinEvent("GATED-EVENT")
        runCurrent()

        assertEquals(1, registry.definitionRequests, "the gate must have reached the definition read")
        assertNoJoinAndNoSensing(engine, coordinator)
        assertIs<EventJoinUiState.JoinFailed>(coordinator.state.value)
    }

    @Test
    fun joinEventStartsNeitherJoinNorSensingWhileTheRegistryLookupIsPending() = runTest {
        val engine = FakeEventJoinEngine()
        val registry = FakeEventJoinRegistry(FakeEventJoinRegistry.Answer.HOLDS)
        val coordinator = coordinator(engine, registry)

        coordinator.joinEvent("SLOW-EVENT")
        runCurrent()

        assertEquals(1, registry.lookupRequests, "the gate must actually have asked the registry")
        assertNoJoinAndNoSensing(engine, coordinator)
        assertEquals(
            EventJoinUiState.VerifyingRegistry,
            coordinator.state.value,
            "a read still in flight is neither a join nor a failure",
        )
    }

    @Test
    fun joinEventStartsNeitherJoinNorSensingWhileTheDefinitionReadIsPending() = runTest {
        val engine = FakeEventJoinEngine()
        val registry = FakeEventJoinRegistry(FakeEventJoinRegistry.Answer.HOLDS)
        val coordinator = coordinator(engine, registry)

        coordinator.joinEvent("SLOW-EVENT")
        runCurrent()
        registry.completeHeldLookup()
        runCurrent()

        assertEquals(1, registry.definitionRequests, "routing alone must not satisfy the gate")
        assertNoJoinAndNoSensing(engine, coordinator)
        assertEquals(EventJoinUiState.VerifyingRegistry, coordinator.state.value)
    }

    @Test
    fun joinEventStartsNeitherJoinNorSensingWhenNoRegistryIsConfigured() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = coordinator(engine, joinRegistry = null)

        coordinator.joinEvent("ANY-EVENT")
        runCurrent()

        assertNoJoinAndNoSensing(engine, coordinator)
        assertIs<EventJoinUiState.JoinFailed>(
            coordinator.state.value,
            "a deployment with no registry cannot verify anything, so it cannot join anything",
        )
    }

    /**
     * A candidate barnard verified on the radio but that the registry never
     * confirmed. The strongest refusal on this path, because everything except
     * the registry's own answer is present.
     */
    @Test
    fun joinNearbyEventStartsNeitherJoinNorSensingForARadioSelfVerifiedCandidate() = runTest {
        val engine = FakeEventJoinEngine()
        val nearby = FakeNearbyEventRegistry()
        val coordinator = coordinator(engine, FakeEventJoinRegistry(), nearby)
        engine.emitVerifiedEnvelopeV2(
            "peripheral-vector",
            NearbyEventPromotionFixture.CONTAINER,
            NearbyEventPromotionFixture.ENIN,
        )
        runCurrent()

        coordinator.joinNearbyEvent(NearbyEventPromotionFixture.EVENT_CODE_HASH)
        runCurrent()

        assertNoJoinAndNoSensing(engine, coordinator)
        assertIs<EventJoinUiState.JoinFailed>(coordinator.state.value)
    }

    /**
     * The nearby path performs no registry read at the tap -- shape (a) issues
     * from what the promotion already retained -- so there is no pending state
     * to observe here. What remains representable, and what actually matters,
     * is that a card with no promoted candidate behind it joins nothing.
     */
    @Test
    fun joinNearbyEventStartsNeitherJoinNorSensingForACandidateThatWasNeverPromoted() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = coordinator(engine, FakeEventJoinRegistry())

        coordinator.joinNearbyEvent(NearbyEventPromotionFixture.EVENT_CODE_HASH)
        runCurrent()

        assertNoJoinAndNoSensing(engine, coordinator)
        assertIs<EventJoinUiState.JoinFailed>(coordinator.state.value)
    }

    @Test
    fun joinNearbyEventStartsJoinAndSensingOnceTheCandidateIsRegistryVerified() = runTest {
        val engine = FakeEventJoinEngine()
        val nearby = FakeNearbyEventRegistry()
        val joinRegistry = FakeEventJoinRegistry()
        val lines = mutableListOf<String>()
        val coordinator = coordinator(engine, joinRegistry, nearby, diagnosticLog = lines::add)

        joinPromotedVectorEvent(coordinator, engine, nearby)

        assertEquals(1, engine.joinEventCalls)
        assertEquals(NearbyEventPromotionFixture.EVENT_ID_HEX, engine.getCurrentEventCode())
        assertIs<EventJoinUiState.Sensing>(coordinator.state.value)
        assertEquals(0, joinRegistry.lookupRequests, "retained promotion evidence admits the join")
        assertEquals(1, joinRegistry.definitionRequests, "refresh coverage without blocking the join")
        assertTrue(
            lines.contains(
                "join_stage event_id=5d5891b9 stage=admission outcome=admitted " +
                    "attempt=none retry_at_epoch_ms=none",
            ),
            "diagnostic lines: $lines",
        )
    }

    /**
     * The user gave up while the read was outstanding. Its late answer belongs
     * to a session that no longer exists and must not resurrect it — the
     * failure the old code could not have, because it had already joined.
     */
    @Test
    fun aVerificationThatAnswersAfterTheUserLeftStartsNothing() = runTest {
        val engine = FakeEventJoinEngine()
        val registry = FakeEventJoinRegistry(FakeEventJoinRegistry.Answer.HOLDS)
        val coordinator = coordinator(engine, registry)
        coordinator.joinEvent("ABANDONED-EVENT")
        runCurrent()
        assertEquals(1, registry.lookupRequests)

        coordinator.leaveEvent()
        registry.completeHeldLookup()
        runCurrent()
        assertEquals(0, registry.definitionRequests, "a late lookup must not start a definition read")
        registry.completeHeldDefinition()
        runCurrent()

        assertNoJoinAndNoSensing(engine, coordinator)
        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
    }

    @Test
    fun detectionsOnlyAdvanceAnAdmittedSession() = runTest {
        val engine = FakeEventJoinEngine()
        val nearby = FakeNearbyEventRegistry()
        val coordinator = coordinator(engine, FakeEventJoinRegistry(), nearby)

        fun detect() = engine.emitDetection(enin = 6_000_000L, rpid = "aa", detectedDisplayId = "device-1")

        detect()
        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
        assertNull(coordinator.liveRecordStatus.value.firstSightingAt)

        joinPromotedVectorEvent(coordinator, engine, nearby)
        assertIs<ScanPhase.Sensing>(assertIs<EventJoinUiState.Sensing>(coordinator.state.value).phase)
        detect()
        assertNotNull(coordinator.liveRecordStatus.value.firstSightingAt)

        coordinator.leaveEvent()
        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
        assertNotNull(engine.onEvent)
        detect()
        assertEquals(EventJoinUiState.Idle, coordinator.state.value)
        assertNull(coordinator.liveRecordStatus.value.firstSightingAt)
    }

    @Test
    fun aRefusedJoinLeavesNoRecordingAndNoRelay() = runTest {
        val engine = FakeEventJoinEngine()
        val coordinator = coordinator(engine, FakeEventJoinRegistry(FakeEventJoinRegistry.Answer.LOOKUP_FAILS))
        coordinator.joinEvent("UNREGISTERED-EVENT")
        runCurrent()

        // Detections keep arriving from the radio whether or not this device
        // joined; none of them may start a recording session.
        engine.emitDetection(enin = 1, rpid = "aa", detectedDisplayId = "device-1")
        engine.emitDetection(enin = 2, rpid = "bb", detectedDisplayId = "device-2")
        engine.emitDetection(enin = 3, rpid = "cc", detectedDisplayId = "device-3")

        assertNull(engine.configuredRelayVerifier, "an unverified event may not be relayed")
        assertNull(coordinator.publishedRelayGateJoinedEventIdHexForTesting)
        assertTrue(
            coordinator.state.value !is EventJoinUiState.Sensing,
            "detections must not carry a refused join into a recording session",
        )
    }

    /** beid#1115: a typed code is checked against the time after the registry's answer. */
    @Test
    fun aTypedCodeIsRefusedWhenTheEventEndsWhileTheRegistryRequestIsOpen() = runTest {
        val engine = FakeEventJoinEngine()
        val eventId = "ab".repeat(32)
        val requestedAt = NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS / 1_000L
        var answer: ((org.levarac.parallax.registry.EventDefinitionResolution?, String?) -> Unit)? = null
        val registry = object : EventJoinRegistry {
            override fun resolveEventId(code: String, completion: (String?, String?) -> Unit) =
                completion(eventId, null)

            override fun resolveEventDefinition(
                eventIdHex: String,
                useTimeEpochSeconds: Long,
                completion: (org.levarac.parallax.registry.EventDefinitionResolution?, String?) -> Unit,
            ) {
                answer = completion
            }
        }
        val coordinator = coordinator(engine, registry)
        coordinator.joinEvent("community-meetup")
        runCurrent()

        // The period includes its last second, so it is over 61 seconds later.
        advanceTimeBy(61_000)
        requireNotNull(answer) { "no definition read was started" }(
            org.levarac.beid.shared.jointestsupport.createEventDefinitionResolutionForTesting(
                eventIdHex = eventId,
                definitionHashHex = "bb".repeat(32),
                blockHashHex = "cc".repeat(32),
                validFromEpochSeconds = requestedAt - 60,
                validUntilEpochSeconds = requestedAt + 60,
                joinMode = org.levarac.parallax.registry.EventJoinMode.OPEN,
            ),
            null,
        )
        runCurrent()

        assertNoJoinAndNoSensing(engine, coordinator)
        assertEquals(
            EventJoinUiState.JoinFailed(EventJoinFailureReason.EVENT_NOT_ACTIVE),
            coordinator.state.value,
        )
    }

    /**
     * beid#1115: signals past their lifetime are removed after the permission
     * dialog has closed. Only the clock moves here. The wake-up timer does
     * not run, as on a phone that sleeps while the dialog is open.
     */
    @Test
    fun aNearbyCardIsRefusedWhenItsLastSignalBecomesTooOldWhileThePermissionDialogIsOpen() = runTest {
        val engine = FakeEventJoinEngine(permissionResult = null)
        val nearby = FakeNearbyEventRegistry()
        var now = NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS
        val coordinator = coordinator(engine, FakeEventJoinRegistry(), nearby, nowEpochMillis = { now })
        promoteVectorCandidate(engine, nearby)
        assertEquals(
            NearbyEventPromotionFixture.EVENT_ID_HEX,
            coordinator.nearbyEventCards.value.single().eventIdHex,
            "the card must be joinable before the dialog opens",
        )
        coordinator.joinNearbyEvent(NearbyEventPromotionFixture.EVENT_CODE_HASH)
        assertEquals(EventJoinUiState.RequestingPermission, coordinator.state.value)

        now += 300_000L
        engine.completePermissionRequest(FakeEventJoinEngine.GRANTED)
        runCurrent()

        assertNoJoinAndNoSensing(engine, coordinator)
        assertEquals(
            EventJoinUiState.JoinFailed(EventJoinFailureReason.VERIFICATION_FAILED),
            coordinator.state.value,
        )
        assertTrue(coordinator.nearbyEventCards.value.isEmpty())
    }

    private fun assertNoJoinAndNoSensing(engine: FakeEventJoinEngine, coordinator: EventJoinCoordinator) {
        assertEquals(0, engine.joinEventCalls, "no join may be attempted before the registry verifies the event")
        assertNull(engine.getCurrentEventCode())
        assertEquals(0, engine.startAutoCalls, "no sensing may start before the registry verifies the event")
        assertTrue(coordinator.state.value !is EventJoinUiState.Sensing)
        assertNull(engine.configuredRelayVerifier, "relay may not be configured for an unverified event")
    }

    private fun TestScope.coordinator(
        engine: FakeEventJoinEngine,
        joinRegistry: EventJoinRegistry?,
        nearbyRegistry: FakeNearbyEventRegistry = FakeNearbyEventRegistry(),
        diagnosticLog: (String) -> Unit = {},
        nowEpochMillis: () -> Long = {
            NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS + testScheduler.currentTime
        },
    ): EventJoinCoordinator = EventJoinCoordinator(
        engine = engine,
        joinRegistry = joinRegistry,
        nearbyRegistry = nearbyRegistry,
        nowEpochMillis = nowEpochMillis,
        coroutineScope = backgroundScope,
        sensingCryptography = FakeSensingCryptography(),
        selfProofRecordStore = SelfProofRecordStore(newTempRecordFile("gate-self-proofs")),
        bindingRecordStore = BindingRecordStore(newTempRecordFile("gate-binding-records")),
        joinDiagnostics = diagnosticLog,
    )
}
