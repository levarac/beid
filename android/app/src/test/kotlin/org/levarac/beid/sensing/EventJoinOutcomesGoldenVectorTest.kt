package org.levarac.beid.sensing

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.levarac.beid.persistence.BindingRecordStore
import org.levarac.beid.persistence.SelfProofRecordStore
import org.levarac.beid.shared.event.EventJoinFailureReason
import org.levarac.beid.shared.event.eventJoinFailureReasonKey
import org.levarac.beid.shared.jointestsupport.createEventDefinitionResolutionForTesting
import org.levarac.beid.ui.screens.EventJoinFieldError
import org.levarac.beid.ui.screens.EventJoinViewModel
import org.levarac.parallax.registry.EventDefinitionResolution
import org.levarac.parallax.registry.EventJoinMode
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Android half of `golden/event-join-outcomes-v1.json` (beid#517). iOS runs
 * the same cases in `EventJoinOutcomesGoldenVectorTests`.
 *
 * Each case holds an entered event code and the registry's answers. The test
 * enters the code the way the join screen does, through [EventJoinViewModel],
 * and lets the real [EventJoinCoordinator] decide. It then compares what this
 * app ends up with: the event the radio is told to join, or the reason the
 * field shows, and whether the first detected device starts a recording. A test
 * that called `shared/` directly would pass even if this app did not use it.
 *
 * The open code is the Event ID of the `open-event-code-v1` vector, and its
 * other spellings follow that vector's negative cases.
 *
 * Not compared: the name each app signs a session under. After a readable code
 * iOS uses the code and Android the Event ID, which beid#1126 tracks.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EventJoinOutcomesGoldenVectorTest {
    private val fixture: JsonObject = Json.parseToJsonElement(
        requireNotNull(javaClass.getResourceAsStream("/golden/event-join-outcomes-v1.json")) {
            "golden fixture is not on the Android test classpath"
        }.use { String(it.readBytes(), Charsets.UTF_8) },
    ).jsonObject
    private val now = fixture.getValue("nowEpochSeconds").jsonPrimitive.long
    private val cases = fixture.getValue("cases").jsonArray.map { it.jsonObject }

    @BeforeTest
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun everyCaseEndsAsRecorded() = runTest {
        assertEquals("beid-golden/event-join-outcomes/v1", fixture.text("schema"))
        assertTrue(cases.isNotEmpty())

        val differences = cases.mapNotNull { case ->
            val expected = case.getValue("expected").jsonObject
            val actual = outcome(case)
            if (actual == expected) null else "${case.text("name")}: recorded $expected, this app $actual"
        }
        assertEquals(emptyList(), differences)
    }

    /** A reason added to `shared/` needs a case here, so that both apps are checked for it. */
    @Test
    fun theCasesCoverEveryFailureReason() {
        assertEquals(
            EventJoinFailureReason.entries.map(::eventJoinFailureReasonKey).toSet(),
            cases.mapNotNull { it.getValue("expected").jsonObject.text("reason") }.toSet(),
        )
    }

    private fun TestScope.outcome(case: JsonObject): JsonObject {
        val engine = FakeEventJoinEngine()
        val registry = (case.getValue("registry") as? JsonObject)?.let(::RecordedAnswersRegistry)
        val coordinator = EventJoinCoordinator(
            engine = engine,
            joinRegistry = registry,
            nearbyRegistry = FakeNearbyEventRegistry(),
            nowEpochMillis = { now * 1_000L },
            coroutineScope = backgroundScope,
            sensingCryptography = FakeSensingCryptography(),
            selfProofRecordStore = SelfProofRecordStore(newTempRecordFile("join-outcome-self-proofs")),
            bindingRecordStore = BindingRecordStore(newTempRecordFile("join-outcome-binding-records")),
            joinDiagnostics = {},
        )
        val viewModel = EventJoinViewModel(coordinator)
        runCurrent()

        viewModel.onEventCodeChanged(requireNotNull(case.text("code")))
        viewModel.submit()
        runCurrent()

        val screen = viewModel.uiState.value
        val error = screen.fieldError
        val outcome = when {
            error is EventJoinFieldError.EmptyCode -> "code_required"
            error is EventJoinFieldError.JoinFailed -> "refused"
            screen.sessionState is EventJoinUiState.Sensing -> "joined"
            else -> "unsettled: ${screen.sessionState}"
        }

        // The radio reports devices whether or not this phone joined.
        engine.emitDetection(
            enin = now / 300,
            rpid = "aa".repeat(16),
            detectedDisplayId = "0a0b0c0d",
            timestampMs = now * 1_000L,
        )
        runCurrent()
        val phase = (viewModel.uiState.value.sessionState as? EventJoinUiState.Sensing)?.phase
        val joinedEventIdHex = engine.getCurrentEventCode()
        coordinator.dispose()

        return JsonObject(
            mapOf(
                "outcome" to JsonPrimitive(outcome),
                "reason" to JsonPrimitive(
                    (error as? EventJoinFieldError.JoinFailed)?.let { eventJoinFailureReasonKey(it.reason) },
                ),
                "joinedEventIdHex" to JsonPrimitive(joinedEventIdHex),
                "definitionReadFor" to JsonPrimitive(registry?.definitionReads?.firstOrNull()),
                "recordsFirstDevice" to JsonPrimitive(phase is ScanPhase.Recording),
            ),
        )
    }

    /** Answers with a case's recorded lookup and definition. */
    private class RecordedAnswersRegistry(private val answers: JsonObject) : EventJoinRegistry {
        val definitionReads = mutableListOf<String>()

        override fun resolveEventId(code: String, completion: (String?, String?) -> Unit) {
            val lookup = answers.getValue("lookup").jsonObject
            completion(lookup.text("eventIdHex"), lookup.text("errorCode"))
        }

        override fun resolveEventDefinition(
            eventIdHex: String,
            useTimeEpochSeconds: Long,
            completion: (EventDefinitionResolution?, String?) -> Unit,
        ) {
            definitionReads += eventIdHex
            val definition = answers.getValue("definition").jsonObject
            val errorCode = definition.text("errorCode")
            if (errorCode != null) {
                completion(null, errorCode)
                return
            }
            completion(
                createEventDefinitionResolutionForTesting(
                    eventIdHex = requireNotNull(definition.text("eventIdHex")),
                    definitionHashHex = "0x" + "bb".repeat(32),
                    blockHashHex = "0x" + "cc".repeat(32),
                    validFromEpochSeconds = definition.getValue("validFromEpochSeconds").jsonPrimitive.long,
                    validUntilEpochSeconds = definition.getValue("validUntilEpochSeconds").jsonPrimitive.long,
                    joinMode = EventJoinMode.valueOf(requireNotNull(definition.text("joinMode"))),
                ),
                null,
            )
        }
    }
}

/** The text of [key], or `null` when it is absent or JSON null. */
private fun JsonObject.text(key: String): String? =
    this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull
