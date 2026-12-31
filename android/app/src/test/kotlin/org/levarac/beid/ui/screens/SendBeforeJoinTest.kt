package org.levarac.beid.ui.screens

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.levarac.beid.sensing.ClockPreflightController
import org.levarac.beid.sensing.NearbyEventCard
import org.levarac.beid.sensing.ReportSending
import org.levarac.beid.sensing.TrustedDateSource

/** beid#951: the question before a join, as iOS `JoinObservationChoice`, with a real [ReportSending]. */
@OptIn(ExperimentalCoroutinesApi::class)
class SendBeforeJoinTest {
    @get:Rule val folder = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private var clockReads = 0
    private var elapsedMillis = 0L
    private val clock = ClockPreflightController(
        source = object : TrustedDateSource {
            override suspend fun fetchDateHeader(): String? {
                clockReads++
                return null
            }
        },
        wallMillis = { 1_800_000_000_000L + elapsedMillis },
        monotonicMillis = { elapsedMillis },
        eninSeconds = 300,
    )

    @BeforeTest fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest fun tearDown() = Dispatchers.resetMain()

    private fun sending(enabled: Boolean = true) =
        ReportSending(folder.root.resolve("report-sending-allowed-v2"), enabled)

    private fun session(sending: ReportSending?) =
        FakeEventJoinSession(nearbyEventCards = listOf(card("aa"), card("bb")), reportSending = sending)

    private fun card(hash: String) = NearbyEventCard("Event $hash", eventIdHex = "0x$hash", eventCodeHashHex = hash)

    private fun model(session: FakeEventJoinSession) = EventJoinViewModel(session, clock).also { settle() }

    private fun settle() = dispatcher.scheduler.advanceUntilIdle()

    private val EventJoinViewModel.isAsking get() = uiState.value.asksToSendBeforeJoin

    private fun joinsAtOnce(sending: ReportSending?) {
        val before = sending?.choice?.value
        val session = session(sending)
        val model = model(session)

        model.joinNearbyEvent("aa")
        assertFalse(model.isAsking)
        assertEquals(listOf("aa"), session.joins)

        model.onEventCodeChanged(" ABC ")
        model.submit()
        assertFalse(model.isAsking)
        assertEquals(listOf("aa", "abc"), session.joins)
        assertSame(before, sending?.choice?.value, "nothing was answered")
    }

    @Test fun aSessionThatSendsNothingJoinsAtOnce() = joinsAtOnce(null)

    @Test fun aBuildThatCannotSendJoinsAtOnce() = joinsAtOnce(sending(enabled = false))

    @Test fun withThePermissionTheJoinRunsAtOnce() = joinsAtOnce(sending().also { it.answer(allows = true) })

    @Test fun notNowJoinsWithoutThePermissionAndNothingAsksDuringTheSession() {
        val sending = sending()
        val session = session(sending)
        val model = model(session)

        model.joinNearbyEvent("aa")
        assertTrue(model.isAsking)
        assertEquals(emptyList(), session.joins)
        model.answerBeforeJoin(allows = false)

        assertFalse(model.isAsking)
        assertEquals(listOf("aa"), session.joins)
        assertFalse(sending.choice.value.isAllowed)
        sending.reportWaits()
        assertFalse(sending.choice.value.isAsking)
        sending.sessionEnded()
        sending.reportWaits()
        assertTrue(sending.choice.value.isAsking, "the no ends with the session")
    }

    @Test fun allowJoinsWithThePermission() {
        val sending = sending()
        val session = session(sending)
        val model = model(session)

        model.onEventCodeChanged(" ABC ")
        model.submit()
        assertTrue(model.isAsking)
        assertEquals(emptyList(), session.joins)
        model.answerBeforeJoin(allows = true)

        assertFalse(model.isAsking)
        assertEquals(listOf("abc"), session.joins)
        assertTrue(sending.choice.value.isAllowed)
        assertTrue(folder.root.resolve("report-sending-allowed-v2").exists())
    }

    @Test fun anEmptyCodeAsksNothing() {
        val session = session(sending())
        val model = model(session)

        model.onEventCodeChanged("  ")
        model.submit()

        assertFalse(model.isAsking)
        assertEquals(EventJoinFieldError.EmptyCode, model.uiState.value.fieldError)
        assertEquals(emptyList(), session.joins)
    }

    @Test fun aCardThatIsNotListedAsksNothing() {
        val model = model(session(sending()))

        model.joinNearbyEvent("cc")

        assertFalse(model.isAsking)
    }

    @Test fun whileTheQuestionIsOpenTheFirstJoinStays() {
        val session = session(sending())
        val model = model(session)

        model.joinNearbyEvent("aa")
        model.joinNearbyEvent("bb")
        model.onEventCodeChanged("abc")
        model.submit()
        model.answerBeforeJoin(allows = false)
        model.answerBeforeJoin(allows = true)

        assertEquals(listOf("aa"), session.joins, "one join, and the second answer counts for nothing")
        assertFalse(session.reportSending!!.choice.value.isAllowed)
        assertEquals("aa", model.uiState.value.selectedNearbyEventHashHex)
    }

    @Test fun theCodeThatWasCheckedIsTheOneThatJoins() {
        val session = session(sending())
        val model = model(session)

        model.onEventCodeChanged("first")
        model.submit()
        model.onEventCodeChanged("second")
        model.answerBeforeJoin(allows = false)

        assertEquals(listOf("first"), session.joins)
    }

    /** The session explains why such a join is refused, and ends the "no". */
    @Test fun aCardThatHasGoneMeanwhileStillReachesTheSession() {
        val session = session(sending())
        val model = model(session)

        model.joinNearbyEvent("aa")
        session.emitNearbyEventCards(emptyList())
        settle()
        model.answerBeforeJoin(allows = false)

        assertEquals(listOf("aa"), session.joins)
    }

    @Test fun theClockIsCheckedWhenTheJoinRuns() {
        val model = model(session(sending()))
        assertEquals(1, clockReads, "the check of the opened screen")
        elapsedMillis += 24 * 60 * 60 * 1_000L

        model.joinNearbyEvent("aa")
        settle()
        assertEquals(1, clockReads)
        model.answerBeforeJoin(allows = false)
        settle()

        assertEquals(2, clockReads)
    }
}
