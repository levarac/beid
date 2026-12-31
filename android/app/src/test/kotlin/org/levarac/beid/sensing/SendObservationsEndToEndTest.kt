package org.levarac.beid.sensing

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.levarac.beid.persistence.SubmissionRecordStore
import org.levarac.beid.sensing.EventJoinSubmissionConfigurationTest.Companion.REPORTER
import org.levarac.beid.sensing.EventJoinSubmissionConfigurationTest.Companion.VALID_FROM
import org.levarac.beid.sensing.EventJoinSubmissionConfigurationTest.Companion.VALID_UNTIL
import org.levarac.beid.sensing.EventJoinSubmissionConfigurationTest.Companion.coordinator
import org.levarac.beid.sensing.EventJoinSubmissionConfigurationTest.Companion.expectedConfiguration
import org.levarac.beid.sensing.EventJoinSubmissionConfigurationTest.Companion.signingCryptography
import org.levarac.beid.sensing.EventJoinSubmissionConfigurationTest.OneReadRegistry
import org.levarac.beid.ui.screens.EventJoinViewModel

/**
 * beid#951 from the Join tap to the request. Only the radio, the registry and
 * the HTTP transport are fakes. The runtime owner is the one the app uses, with
 * its own default, so these tests fail in a build that cannot send. The
 * operator answers no POST with a receipt, so a report stays in the queue.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SendObservationsEndToEndTest {
    private val directory: File = Files.createTempDirectory("send-observations").toFile()
    private val transport = JoinSubmissionFixture()
    private var now = NearbyEventPromotionFixture.VECTOR_NOW_EPOCH_MILLIS
    private val phones = mutableListOf<Phone>()

    @AfterTest
    fun tearDown() {
        phones.forEach {
            it.runtime.submissionDrain.close()
            it.session.dispose()
        }
        directory.deleteRecursively()
        Dispatchers.resetMain()
    }

    @Test
    fun withoutAnAnswerNothingIsJoinedOrSent() = runTest {
        val phone = launch()

        phone.tapJoin()
        phone.runtime.drainPendingSubmissions()
        runCurrent()

        assertTrue(phone.model.uiState.value.asksToSendBeforeJoin)
        assertEquals(0, phone.engine.joinEventCalls)
        assertEquals(emptyList(), requests())
    }

    @Test
    fun notNowJoinsAndSendsNothingUntilALaterYes() = runTest {
        val phone = launch()

        phone.tapJoin()
        phone.model.answerBeforeJoin(allows = false)
        senseAndLeave(phone)

        assertEquals(1, phone.engine.joinEventCalls)
        val signed = observations().single().readBytes()
        // As on iOS, the check at the end still belongs to the session, so the next occasion asks.
        assertFalse(phone.sending.choice.value.isAsking)
        phone.session.drainPendingSubmissionsOnForeground()
        runCurrent()
        assertTrue(phone.sending.choice.value.isAsking)
        assertEquals(emptyList(), requests(), "no answer yet")

        phone.sending.answer(allows = true)
        runCurrent()
        assertEquals(listOf("POST"), requests())
        assertContentEquals(signed, transport.requests.single().body)
    }

    @Test
    fun allowSendsTheObservationsOfTheSession() = runTest {
        val phone = launch(nearby = false)

        phone.model.onEventCodeChanged("community-meetup")
        phone.model.submit()
        phone.model.answerBeforeJoin(allows = true)
        senseAndLeave(phone)

        assertEquals(1, phone.engine.joinEventCalls)
        assertEquals(listOf("POST"), requests())
        assertContentEquals(observations().single().readBytes(), transport.requests.single().body)
        assertFalse(phone.sending.choice.value.isAsking)
    }

    @Test
    fun turningSendingOffStopsEveryRequestAndOnAgainContinues() = runTest {
        val phone = launch()
        phone.tapJoin()
        phone.model.answerBeforeJoin(allows = true)
        senseAndLeave(phone)
        assertEquals(listOf("POST"), requests())

        assertTrue(phone.sending.withdraw())
        now += RETRY_IS_DUE
        phone.runtime.drainPendingSubmissions()
        runCurrent()
        assertEquals(listOf("POST"), requests())

        phone.sending.answer(allows = true)
        runCurrent()
        assertEquals(listOf("POST", "GET", "POST"), requests(), "it asks for the receipt before it sends again")
        assertContentEquals(transport.requests.first().body, transport.requests.last().body)
    }

    /** The files of a version that kept everything on the phone, and a permission that a version before it had stored. */
    @Test
    fun afterAnUpgradeOnlyNewObservationsAreSent() = runTest {
        leaveObservationOfAnEarlierVersion()
        val earlier = observations().single()
        val phone = launch()
        phone.runtime.drainPendingSubmissions()
        runCurrent()
        assertFalse(phone.sending.choice.value.isAllowed)
        assertFalse(phone.sending.choice.value.isAsking)
        assertTrue(phone.sending.holdsEarlierObservations.value)
        assertEquals(emptyList(), requests())

        phone.tapJoin()
        assertTrue(phone.model.uiState.value.asksToSendBeforeJoin, "the old permission does not count")
        phone.model.answerBeforeJoin(allows = true)
        senseAndLeave(phone)

        assertEquals(listOf("POST"), requests())
        val new = observations().single { it != earlier }
        assertContentEquals(new.readBytes(), transport.requests.single().body)
        assertTrue(phone.sending.holdsEarlierObservations.value)
    }

    private class Phone(
        val engine: FakeEventJoinEngine,
        val runtime: WindowObservationRuntime,
        val session: EventJoinCoordinator,
        val model: EventJoinViewModel,
    ) {
        val sending: ReportSending get() = runtime.reportSending

        fun tapJoin() = model.joinNearbyEvent(NearbyEventPromotionFixture.EVENT_CODE_HASH)
    }

    /** The registry answers one read. It belongs to the card, or to the code when there is no card. */
    private suspend fun TestScope.launch(nearby: Boolean = true): Phone {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val owner = WindowObservationRuntimeOwner()
        val registry = OneReadRegistry()
        val cryptography = signingCryptography()
        val runtime = owner.acquire(directory, cryptography, { now / 1_000.0 }, transport.client(backgroundScope), registry)
        withContext(Dispatchers.IO) { runtime.recoverAfterRelaunch() }
        val engine = FakeEventJoinEngine()
        val session = coordinator(directory, engine, owner, registry, cryptography) { now }
        val phone = Phone(engine, runtime, session, EventJoinViewModel(session)).also(phones::add)
        if (nearby) {
            engine.emitVerifiedEnvelopeV2("nearby", NearbyEventPromotionFixture.CONTAINER, NearbyEventPromotionFixture.ENIN)
        }
        runCurrent()
        return phone
    }

    private fun TestScope.senseAndLeave(phone: Phone) {
        runCurrent()
        repeat(3) { index ->
            phone.engine.emitDetection(
                NearbyEventPromotionFixture.ENIN, "01" + "${index + 1}".repeat(32), "peer-$index", REPORTER,
            )
        }
        now += 10_000
        phone.session.leaveEvent()
        runCurrent()
    }

    private fun TestScope.leaveObservationOfAnEarlierVersion() {
        val client = transport.client(backgroundScope)
        val earlier = WindowObservationRuntimeOwner(sendingEnabled = false)
            .acquire(directory, signingCryptography(), { now / 1_000.0 }, client)
        earlier.recoverAfterRelaunch()
        earlier.updateContext(
            WindowObservationContext(
                eventCode = "community-meetup",
                eventIdHex = NearbyEventPromotionFixture.EVENT_ID_HEX,
                eventDefinitionDigestHex = NearbyEventPromotionFixture.DEFINITION_HASH_HEX,
                definitionPeriod = VALID_FROM..VALID_UNTIL,
                submissionConfiguration = expectedConfiguration,
            ),
        )
        earlier.accumulator.observe(NearbyEventPromotionFixture.ENIN, "01" + "11".repeat(16), REPORTER, recording = true)
        assertTrue(earlier.accumulator.close())
        earlier.submissionDrain.close()
        val records = SubmissionRecordStore.defaultFile(directory)
        val text = records.readText()
        check(",\"openedByAskingBuild\":false" in text)
        records.writeText(text.replace(",\"openedByAskingBuild\":false", ""))
        directory.resolve("report-sending-allowed-v1").writeText("")
    }

    private fun observations(): List<File> =
        directory.resolve("canonical-observations-v1").listFiles().orEmpty().toList()

    private fun requests(): List<String> = transport.requests.map { it.method }

    private companion object {
        /** Longer than the wait after a failed POST. */
        const val RETRY_IS_DUE = 60_000L
    }
}
