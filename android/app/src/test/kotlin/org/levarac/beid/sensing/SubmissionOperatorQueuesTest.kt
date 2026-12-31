package org.levarac.beid.sensing

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import org.levarac.beid.persistence.StoreWriteSerialization
import org.levarac.beid.persistence.SubmissionRecordStore
import org.levarac.beid.persistence.UnsentWindowLedgerStore
import org.levarac.beid.persistence.WindowObservationDraftStore
import org.levarac.beid.sensing.WindowObservationSubmissionDrain.SubmissionConfigurationResolver
import org.levarac.beid.shared.report.UnsentWindowSubmission
import org.levarac.parallax.submission.SubmissionOperatorConfiguration
import org.levarac.parallax.submission.createSubmissionClient
import org.levarac.parallax.submission.createSubmissionOperatorConfiguration

/**
 * beid#1118: while one operator is unavailable, reports for another one are
 * sent. beid#783: a report that got no answer is sent again later. beid#951: without the permission nothing is
 * sent and no receipt is looked up. The production accumulator and drain run against two local servers.
 * Only the clock and the retry timer are fakes, so no test waits 30 seconds.
 */
class SubmissionOperatorQueuesTest {
    private val directory: File = Files.createTempDirectory("submission-operator-queues").toFile()
    private val ledgerFile = directory.resolve("ledger.snapshot")
    private val submissionRecordFile = directory.resolve("submission-records.json")
    private val ledgerWrites = FaultyWrites()
    private val time = FakeTime()
    private val serverA = server(EVENT_A, RECEIPT_KEY_A, receiptPrivateScalar = 2, otherEventId = EVENT_B)
    private val serverB = server(EVENT_B, RECEIPT_KEY_B, receiptPrivateScalar = 3)
    private val contextA = joinContext("event-a", EVENT_A, configuration(serverA.start(), EVENT_A, RECEIPT_KEY_A))
    private val contextB = joinContext("event-b", EVENT_B, configuration(serverB.start(), EVENT_B, RECEIPT_KEY_B))
    private val windowIds = ArrayDeque(listOf(FIRST, SECOND, THIRD))
    private var joined = contextA
    private val permissionFile = directory.resolve("allowed")
    private val session = MutableStateFlow<EventJoinUiState>(EventJoinUiState.Idle)

    init {
        ReportSending(permissionFile, enabled = true).answer(allows = true)
    }

    @AfterTest
    fun stopServers() {
        serverA.stop()
        serverB.stop()
    }

    @Test
    fun anUnreadableObservationLetsTheNextOneThroughAndWaitsLongerAfterAnotherFailure() {
        var blocked: File? = null
        val phone = Phone(beforeDrain = {
            if (blocked == null) {
                val file = directory.resolve("observations").listFiles().orEmpty().single { it.name.startsWith(FIRST) }
                check(file.renameTo(directory.resolve("saved")) && file.mkdir())
                blocked = file
            }
        })
        phone.closeWindow(contextA)
        assertEquals(listOf(1_800_000_030_000L), time.pending)
        phone.closeWindow(contextA)
        waitUntil { accepted(SECOND) && time.planned == 2 }
        assertEquals(listOf(observation(SECOND)), serverA.sent())
        assertFalse(accepted(FIRST))

        time.moveTo(1_800_000_030_000L)
        val retry = time.pending.single()
        assertTrue(retry - time.millis in 32_000L..64_000L)
        assertEquals(1, serverA.postCount)

        val file = requireNotNull(blocked)
        check(file.delete() && directory.resolve("saved").renameTo(file))
        time.moveTo(retry)
        waitUntil { accepted(FIRST) && inFlightCount() == 0 }
        assertEquals(listOf(observation(SECOND), observation(FIRST)), serverA.sent())
        assertTrue(time.pending.isEmpty())
    }

    @Test
    fun equivalentIpv6AddressesShareOneQueue() {
        val origin = submissionOperatorOrigin("https://[2001:db8::1]/submit")
        assertNotEquals(null, origin)
        assertEquals(origin, submissionOperatorOrigin("https://[2001:0DB8:0:0:0:0:0:1]:443"))
        assertNotEquals(origin, submissionOperatorOrigin("https://[2001:db8::2]"))
    }

    /** The reproduction in the issue. */
    @Test
    fun aReportForAHealthyOperatorIsSentWhileAnotherOperatorIsUnavailable() {
        serverA.unavailable = true
        val phone = Phone()
        phone.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.pending == listOf(START + BACKOFF) }

        phone.closeWindow(contextB)

        waitUntil { accepted(SECOND) && time.planned == 2 }
        assertEquals(listOf(START + BACKOFF), time.pending)
        assertEquals(1, serverB.postCount)
        assertEquals(1, serverA.postCount, "the waiting report must keep its time")

        repeat(3) { index ->
            time.moveTo(time.millis + BACKOFF)
            waitUntil { serverA.getCount == index + 1 && time.pending == listOf(time.millis + BACKOFF) }
        }
        assertEquals(1, serverB.postCount)
        assertEquals(0, serverB.getCount)

        serverA.unavailable = false
        time.moveTo(time.millis + BACKOFF)
        waitUntil { accepted(FIRST) && inFlightCount() == 0 }
        assertEquals(2, serverA.postCount)
        assertEquals(emptyList(), time.pending)
    }

    @Test
    fun operatorWaitCoversLookupsAndNewReportsButLeavesOtherOperatorsFree() {
        serverA.unavailable = true
        serverA.retryAfter = "90"
        val phone = Phone()
        phone.closeWindow(contextA)
        waitUntil { time.planned == 1 }
        assertEquals(listOf(START + 90_000L), time.pending)
        phone.closeWindow(contextA)
        phone.closeWindow(contextB)
        waitUntil { accepted(THIRD) && time.pending == listOf(START + 90_000L) }
        time.moveTo(START + 89_999L)
        phone.drain.start()
        assertEquals(listOf(1, 0, 1, 0), contacts())
        time.moveTo(START + 90_000L)
        waitUntil { serverA.getCount == 1 && time.pending == listOf(START + 180_000L) }
        serverA.unavailable = false
        time.moveTo(START + 180_000L)
        waitUntil { accepted(FIRST) && accepted(SECOND) }
    }

    @Test
    fun allowingAnEarlierWindowRespectsTheOperatorWaitFromANewerReport() {
        val earlier = Phone()
        earlier.drain.close()
        earlier.closeWindow(contextA)
        val phone = relaunchedAfterAnEarlierBuild(earlier)
        serverA.unavailable = true
        serverA.retryAfter = "90"
        phone.closeWindow(contextA)
        waitUntil { time.pending == listOf(START + 90_000L) }

        serverA.unavailable = false
        phone.sending.allowEarlierObservations()
        time.moveTo(START + 89_999L)
        phone.drain.start()
        assertEquals(listOf(1, 0, 0, 0), contacts())
        assertEquals(listOf(START + 90_000L), time.pending)
        time.moveTo(START + 90_000L)
        waitUntil { accepted(FIRST) && accepted(SECOND) }
        assertEquals(listOf(observation(SECOND), observation(FIRST), observation(SECOND)), serverA.sent())
    }

    @Test
    fun holdingAnEarlierWindowDoesNotLiftTheOperatorWait() {
        serverA.unavailable = true
        serverA.retryAfter = "90"
        val earlier = Phone()
        earlier.closeWindow(contextA)
        waitUntil { time.planned == 1 }
        val phone = relaunchedAfterAnEarlierBuild(earlier)
        serverA.unavailable = false
        phone.closeWindow(contextA)
        waitUntil { time.pending.isNotEmpty() || serverA.postCount > 1 }
        assertEquals(listOf(START + 90_000L), time.pending)
        assertEquals(listOf(1, 0, 0, 0), contacts())
        time.moveTo(START + 90_000L)
        waitUntil { accepted(SECOND) }
        assertFalse(accepted(FIRST))
    }

    @Test
    fun aNewReportStoresTheCappedWaitAfterASmallBackwardClockStep() {
        time.moveTo(START + 2_000L)
        serverA.unavailable = true
        serverA.retryAfter = "3600"
        val earlier = Phone()
        earlier.closeWindow(contextA)
        waitUntil { time.pending == listOf(START + 3_602_000L) }
        val phone = relaunchedAfterAnEarlierBuild(earlier)

        time.moveTo(START)
        serverA.unavailable = false
        phone.closeWindow(contextA)
        waitUntil { time.pending.isNotEmpty() || serverA.postCount > 1 }
        // The ledger also filters when planning a timer. Check what the drain actually saved.
        assertEquals(listOf(START + 3_602_000L, START + 3_600_000L), waitingTimes())
        assertEquals(listOf(START + 3_600_000L), time.pending)
        assertEquals(listOf(1, 0, 0, 0), contacts())
    }

    @Test
    fun aWrongClockRecordCannotHideAnotherWaitForTheSameOperator() {
        serverA.unavailable = true
        serverA.retryAfter = "90"
        val earlier = Phone()
        earlier.closeWindow(contextA)
        waitUntil { time.pending == listOf(START + 90_000L) }
        earlier.closeWindow(contextA)
        val phone = relaunchedAfterAnEarlierBuild(earlier) {
            val records = SubmissionRecordStore(submissionRecordFile)
            assertTrue(records.recordRetryAfter(SECOND, START + 365L * 24 * 3_600_000))
        }
        serverA.unavailable = false
        phone.closeWindow(contextA)
        waitUntil { time.pending.isNotEmpty() || serverA.postCount > 1 }
        assertEquals(listOf(START + 90_000L), time.pending)
        assertEquals(listOf(1, 0, 0, 0), contacts())
        time.moveTo(START + 90_000L)
        waitUntil { accepted(THIRD) }
    }

    @Test
    fun aWaitFromBeforeClockCorrectionCannotDelayAnotherRetryAtTheSameOperator() {
        serverA.unavailable = true
        val phone = Phone()
        phone.closeWindow(contextA)
        waitUntil { time.pending == listOf(START + BACKOFF) }
        time.moveTo(START + BACKOFF)
        waitUntil { time.pending == listOf(START + 2 * BACKOFF) }
        val nextYear = START + 365L * 24 * 3_600_000
        time.moveTo(nextYear)
        waitUntil { time.pending == listOf(nextYear + BACKOFF) }

        time.moveTo(START)
        val planned = time.planned
        phone.closeWindow(contextA)
        waitUntil { serverA.postCount == 2 && time.planned > planned }
        assertEquals(listOf(observation(FIRST), observation(SECOND)), serverA.sent())
        assertEquals(listOf(START + 30_000L), time.pending)
    }

    @Test
    fun repeatedFailuresGiveAnotherWindowATurnAtTheSameOperator() {
        serverA.unavailable = true
        val phone = Phone()
        phone.closeWindow(contextA)
        waitUntil { time.pending == listOf(START + BACKOFF) }
        phone.closeWindow(contextA)
        repeat(2) {
            time.moveTo(time.millis + BACKOFF)
            waitUntil { time.pending == listOf(time.millis + BACKOFF) }
        }
        assertEquals(listOf(observation(FIRST)), serverA.sent())
        serverA.unavailable = false
        time.moveTo(START + 3 * BACKOFF)
        waitUntil { accepted(SECOND) && accepted(FIRST) }
        assertEquals(listOf(observation(FIRST), observation(SECOND), observation(FIRST)), serverA.sent())
        assertEquals(3, serverA.getCount)
    }

    @Test
    fun laterReportsOfOneOperatorWaitUntilTheEarlierOneIsAccepted() {
        serverA.unavailable = true
        val phone = Phone()
        phone.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.planned == 1 }
        phone.closeWindow(contextA)
        phone.closeWindow(contextB)
        waitUntil { accepted(THIRD) && time.planned == 3 }
        assertEquals(listOf(observation(FIRST)), serverA.sent(), "the second report must wait behind the first")

        serverA.unavailable = false
        time.moveTo(START + BACKOFF)

        waitUntil { accepted(FIRST) && accepted(SECOND) }
        assertEquals(listOf(observation(FIRST), observation(FIRST), observation(SECOND)), serverA.sent())
        assertEquals(1, serverA.getCount, "only the report that was posted before asks for a receipt")
    }

    /** Without network every report stays, and all of them are sent when the network is back. */
    @Test
    fun reportsWithoutAnAnswerAreSentOnceTheNetworkIsBack() {
        serverA.unreachable = true
        serverB.unreachable = true
        val phone = Phone()
        phone.closeWindow(contextA)
        waitUntil { time.pending == listOf(START + BACKOFF) }
        phone.closeWindow(contextA)
        phone.closeWindow(contextB)
        waitUntil { waitingTimes() == listOf(START + BACKOFF, START + BACKOFF) && time.planned == 3 }

        // The question for a receipt gets no answer either.
        time.moveTo(START + BACKOFF)
        waitUntil { waitingTimes() == listOf(START + 2 * BACKOFF, START + 2 * BACKOFF) && inFlightCount() == 0 }
        waitUntil { time.pending == listOf(START + 2 * BACKOFF) }
        assertEquals(listOf(null, null, null), listOf(FIRST, SECOND, THIRD).map(::stoppedBecause))

        serverA.unreachable = false
        serverB.unreachable = false
        time.moveTo(START + 2 * BACKOFF)
        waitUntil { accepted(FIRST) && accepted(SECOND) && accepted(THIRD) && inFlightCount() == 0 }
        assertEquals(listOf(observation(FIRST), observation(SECOND)), serverA.sent())
        assertEquals(listOf(observation(THIRD)), serverB.sent())
        assertEquals(emptyList(), time.pending)
    }

    /** An answer that refuses the report is final, also one with the same error code as a missing answer. */
    @Test
    fun aRefusedReportIsNotSentAgain() {
        serverA.refusesWithStatus = 400
        val phone = Phone()
        phone.closeWindow(contextA)
        waitUntil { stoppedBecause(FIRST) == "http_error" && inFlightCount() == 0 }

        serverA.refusesWithStatus = null
        phone.closeWindow(contextA)

        waitUntil { accepted(SECOND) && inFlightCount() == 0 }
        assertEquals(listOf(observation(FIRST), observation(SECOND)), serverA.sent())
        assertEquals(0, time.planned, "nothing waits to be sent again")
    }

    @Test
    fun nothingIsSentBeforeTheYesAndEverythingAfterIt() {
        ReportSending(permissionFile, enabled = true).withdraw()
        val phone = Phone()
        phone.closeWindow(contextA)
        phone.closeWindow(contextA)
        assertTrue(phone.sending.choice.value.isAsking)

        // No, then the next window, the foreground and a new process.
        phone.sending.answer(allows = false)
        assertFalse(phone.sending.choice.value.isAsking)
        phone.closeWindow(contextB)
        phone.drain.start()
        assertTrue(phone.sending.choice.value.isAsking)
        phone.drain.close()
        val relaunched = Phone()
        assertFalse(relaunched.sending.choice.value.isAllowed)
        relaunched.accumulator.recoverAfterRelaunch()
        relaunched.drain.resumeAfterRestore()
        assertTrue(relaunched.sending.choice.value.isAsking)
        assertEquals(emptyList(), reportRows(), "no report has begun")
        assertEquals(emptyList(), time.pending)
        assertEquals(listOf(0, 0, 0, 0), contacts())

        relaunched.sending.answer(allows = true)

        waitUntil { accepted(FIRST) && accepted(SECOND) && accepted(THIRD) && inFlightCount() == 0 }
        assertEquals(listOf(observation(FIRST), observation(SECOND)), serverA.sent())
        assertEquals(listOf(observation(THIRD)), serverB.sent())
        assertFalse(relaunched.sending.choice.value.isAsking)
        assertTrue(Phone().sending.choice.value.isAllowed, "the yes stays after a restart")
    }

    @Test
    fun aNoAtTheJoinIsAskedAgainOnlyAfterTheSession() {
        ReportSending(permissionFile, enabled = true).withdraw()
        val phone = Phone()
        phone.sending.answerAtJoin(allows = false)
        // A report can become due before the join has begun.
        phone.closeWindow(contextA)
        assertFalse(phone.sending.choice.value.isAsking)
        session.value = EventJoinUiState.Sensing(ScanPhase.Sensing)
        phone.drain.start()
        assertFalse(phone.sending.choice.value.isAsking)

        session.value = EventJoinUiState.Idle
        phone.sending.sessionEnded()
        phone.drain.start()

        assertTrue(phone.sending.choice.value.isAsking)
        assertEquals(listOf(0, 0, 0, 0), contacts())
    }

    /** The operator may already have the report, so the yes is followed by a question for the receipt. */
    @Test
    fun aReportSentBeforeThePermissionEndedIsLookedUpAfterTheNextYes() {
        serverA.unavailable = true
        val phone = Phone()
        phone.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.planned == 1 }
        phone.sending.withdraw()
        time.moveTo(START + BACKOFF)
        phone.drain.close()
        inFlightAgain()

        val relaunched = Phone()
        relaunched.accumulator.recoverAfterRelaunch()
        relaunched.drain.resumeAfterRestore()
        assertEquals(listOf(1, 0, 0, 0), contacts())
        assertTrue(relaunched.sending.choice.value.isAsking)

        serverA.unavailable = false
        relaunched.sending.answer(allows = true)
        waitUntil { accepted(FIRST) && inFlightCount() == 0 }
        assertEquals(listOf(2, 1, 0, 0), contacts())
        assertEquals(listOf(observation(FIRST), observation(FIRST)), serverA.sent())
    }

    @Test
    fun noPostFollowsALookupDuringWhichThePermissionEnded() {
        serverA.unavailable = true
        val phone = Phone()
        phone.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.planned == 1 }
        serverA.unavailable = false
        serverA.beforeLookupAnswer = { phone.sending.withdraw() }

        time.moveTo(START + BACKOFF)

        waitUntil { phone.sending.choice.value.isAsking && inFlightCount() == 0 }
        assertEquals(listOf(1, 1, 0, 0), contacts())
        assertFalse(accepted(FIRST))
    }

    @Test
    fun theQuestionComesWhenTheTimeOfAWaitingReportHasCome() {
        serverA.unavailable = true
        val phone = Phone()
        phone.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.planned == 1 }
        phone.sending.withdraw()
        phone.drain.close()
        val relaunched = Phone()
        relaunched.accumulator.recoverAfterRelaunch()
        relaunched.drain.resumeAfterRestore()
        assertFalse(relaunched.sending.choice.value.isAsking)
        assertEquals(listOf(START + BACKOFF), time.pending)

        time.moveTo(START + BACKOFF)

        assertTrue(relaunched.sending.choice.value.isAsking)
        assertEquals(listOf(1, 0, 0, 0), contacts())
    }

    @Test
    fun theQuestionComesAlsoWhenTheQueueFileCouldNotBeWrittenAtFirst() {
        serverA.unavailable = true
        val phone = Phone()
        phone.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.planned == 1 }
        phone.sending.withdraw()
        phone.drain.close()
        inFlightAgain()
        val relaunched = Phone()
        relaunched.accumulator.recoverAfterRelaunch()
        ledgerWrites.failing = true
        relaunched.drain.resumeAfterRestore()
        assertFalse(relaunched.sending.choice.value.isAsking)

        ledgerWrites.failing = false
        time.moveTo(START + BACKOFF)

        assertTrue(relaunched.sending.choice.value.isAsking)
        assertEquals(listOf(1, 0, 0, 0), contacts())
    }

    @Test
    fun aWithdrawalThatCannotBeStoredIsReported() {
        permissionFile.delete()
        check(permissionFile.mkdir() && permissionFile.resolve("entry").createNewFile())
        val sending = ReportSending(permissionFile, enabled = true)
        assertTrue(sending.choice.value.isAllowed)

        assertFalse(sending.withdraw())

        assertFalse(sending.choice.value.isAllowed)
        assertTrue(ReportSending(directory.resolve("other"), enabled = true).withdraw())
    }

    @Test
    fun noRequestBeginsAfterAWithdrawal() {
        val sending = ReportSending(permissionFile, enabled = true)
        val starting = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val request = thread { sending.whileAllowed { starting.countDown(); goOn.await() } }
        val withdrawal = thread(start = false) { sending.withdraw() }
        try {
            assertTrue(starting.await(5, TimeUnit.SECONDS), "request never started")
            withdrawal.start()
            waitUntil { withdrawal.state == Thread.State.BLOCKED }
            assertTrue(sending.choice.value.isAllowed, "the withdrawal waits for the request that is starting")
        } finally {
            goOn.countDown()
            request.join(5_000)
            withdrawal.join(5_000)
        }
        assertFalse(request.isAlive)
        assertFalse(withdrawal.isAlive)

        assertFalse(sending.whileAllowed { error("must not start") })
    }

    /** Otherwise data would be sent under a yes that the next start does not know. */
    @Test
    fun aYesThatCannotBeStoredSendsNothing() {
        val sending = ReportSending(directory.resolve("missing/folder/allowed"), enabled = true)
        sending.answerAtJoin(allows = true)
        assertFalse(sending.choice.value.isAllowed)
    }

    @Test
    fun twoUnavailableOperatorsKeepTheirOwnTimesAcrossARestart() {
        serverA.unavailable = true
        serverB.unavailable = true
        val phone = Phone()
        phone.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.pending == listOf(START + BACKOFF) }
        time.moveTo(START + 10_000L)
        phone.closeWindow(contextB)
        waitUntil { serverB.postCount == 1 && time.planned == 2 }
        assertEquals(listOf(START + BACKOFF, START + 10_000L + BACKOFF), waitingTimes())
        assertEquals(listOf(START + BACKOFF), time.pending, "one timer waits for the earliest time")
        val queue = ledgerFile.readText()
        phone.drain.close()
        assertEquals(emptyList(), time.pending)

        val relaunched = Phone()
        relaunched.accumulator.recoverAfterRelaunch()
        relaunched.drain.resumeAfterRestore()

        assertEquals(queue, ledgerFile.readText(), "a restart must change neither the reports nor their times")
        assertEquals(listOf(START + BACKOFF), time.pending)
        serverA.unavailable = false
        serverB.unavailable = false
        time.moveTo(START + BACKOFF)
        waitUntil { accepted(FIRST) && time.pending == listOf(START + 10_000L + BACKOFF) }
        assertEquals(0, serverB.getCount, "the other operator's time has not come")
        time.moveTo(START + 10_000L + BACKOFF)
        waitUntil { accepted(SECOND) && inFlightCount() == 0 }
        assertEquals(listOf(1, 1), listOf(serverA.getCount, serverB.getCount), "each must ask before the second POST")
        assertEquals(listOf(2, 2), listOf(serverA.postCount, serverB.postCount))
    }

    @Test
    fun aReportTheOperatorAlreadyHasIsNotPostedAgainAfterAnotherOperatorsReport() {
        serverA.unavailable = true
        serverA.storesWhileUnavailable = true
        val phone = Phone()
        phone.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.planned == 1 }
        phone.closeWindow(contextB)
        waitUntil { accepted(SECOND) && time.planned == 2 }

        serverA.unavailable = false
        time.moveTo(START + BACKOFF)

        waitUntil { accepted(FIRST) && inFlightCount() == 0 }
        assertEquals(1, serverA.getCount)
        assertEquals(1, serverA.postCount, "the receipt makes a second POST unnecessary")
    }

    @Test
    fun aFailingRegistryReadHoldsBackOnlyItsOwnEvent() {
        val asked = mutableListOf<String>()
        val phone = Phone(
            resolver = SubmissionConfigurationResolver { eventId, _, completion ->
                asked += eventId
                completion(
                    if (eventId == EVENT_A) {
                        SubmissionConfigurationResolution.RetryableFailure("timeout")
                    } else {
                        resolved(contextB)
                    },
                )
            },
        )
        phone.closeWindow(contextA.copy(submissionConfiguration = null))
        phone.closeWindow(contextA.copy(submissionConfiguration = null))

        phone.closeWindow(contextB.copy(submissionConfiguration = null))

        waitUntil { accepted(THIRD) && time.planned == 3 }
        assertEquals(listOf(START + BACKOFF), time.pending)
        assertEquals(listOf(EVENT_A, EVENT_B), asked, "the second window of the first event must wait")
        assertEquals(0, serverA.postCount)
    }

    /** Joined from the nearby list, no window has an operator before the drain asks the registry. */
    @Test
    fun aWindowWithoutAnOperatorWaitsBehindTheKnownOperatorOfItsEvent() {
        serverA.unavailable = true
        val asked = mutableListOf<String>()
        val phone = Phone(
            resolver = SubmissionConfigurationResolver { eventId, _, completion ->
                asked += eventId
                completion(resolved(contextA))
            },
        )
        phone.closeWindow(contextA.copy(submissionConfiguration = null))
        waitUntil { serverA.postCount == 1 && time.planned == 1 }

        phone.closeWindow(contextA.copy(submissionConfiguration = null))

        assertEquals(listOf(EVENT_A), asked)
        assertEquals(listOf(START + BACKOFF), waitingTimes())
        serverA.unavailable = false
        time.moveTo(START + BACKOFF)
        waitUntil { accepted(FIRST) && accepted(SECOND) }
        assertEquals(listOf(observation(FIRST), observation(FIRST), observation(SECOND)), serverA.sent())
    }

    /** Only the answer of the registry shows that both events have the same operator. */
    @Test
    fun aReportIsPutBackWhenItsOperatorTurnsOutToHaveAnOlderReportWaiting() {
        serverA.unavailable = true
        val asked = mutableListOf<String>()
        val phone = Phone(
            resolver = SubmissionConfigurationResolver { eventId, _, completion ->
                asked += eventId
                completion(eventBAtServerA())
            },
        )
        phone.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.planned == 1 }

        phone.closeWindow(contextB.copy(submissionConfiguration = null))

        assertEquals(listOf(EVENT_B), asked)
        assertEquals(1, reportRows().size, "the second report must be a closed window again")
        assertEquals(listOf(START + BACKOFF), time.pending)
        assertEquals(1, serverA.postCount)

        serverA.unavailable = false
        time.moveTo(START + BACKOFF)
        waitUntil { accepted(FIRST) && accepted(SECOND) }
        assertEquals(listOf(observation(FIRST), observation(FIRST), observation(SECOND)), serverA.sent())
        assertEquals(1, serverA.getCount, "the report that was put back was never posted, so it asks for no receipt")
        assertEquals(listOf(EVENT_B), asked, "its operator is stored")
    }

    @Test
    fun aReportThatCannotBePutBackIsNotSent() {
        serverA.unavailable = true
        val phone = Phone(
            resolver = SubmissionConfigurationResolver { _, _, completion ->
                ledgerWrites.failing = true
                completion(eventBAtServerA())
            },
        )
        phone.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.planned == 1 }
        time.moveTo(START + 10_000L)

        phone.closeWindow(contextB.copy(submissionConfiguration = null))

        assertEquals(1, inFlightCount(), "the queue file still has the report as it was started")
        assertEquals(listOf(START + 10_000L + BACKOFF), time.pending)
        ledgerWrites.failing = false
        serverA.unavailable = false
        time.moveTo(START + 10_000L + BACKOFF)
        waitUntil { accepted(FIRST) && accepted(SECOND) }
        assertEquals(listOf(observation(FIRST), observation(FIRST), observation(SECOND)), serverA.sent())
    }

    /** The process ends after the operator was stored and before the report was put back. */
    @Test
    fun aResumedReportWaitsBehindAnOlderReportOfItsOperator() {
        serverA.unavailable = true
        val phone = Phone(
            resolver = SubmissionConfigurationResolver { _, _, completion ->
                ledgerWrites.failing = true
                completion(eventBAtServerA())
            },
        )
        phone.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.planned == 1 }
        time.moveTo(START + 10_000L)
        phone.closeWindow(contextB.copy(submissionConfiguration = null))
        assertEquals(1, inFlightCount())
        phone.drain.close()
        ledgerWrites.failing = false

        val relaunched = Phone()
        relaunched.accumulator.recoverAfterRelaunch()
        relaunched.drain.resumeAfterRestore()

        assertEquals(0, inFlightCount())
        assertEquals(listOf(START + BACKOFF, START + 10_000L), waitingTimes())
        assertEquals(listOf(START + BACKOFF), time.pending, "the time of the second report starts nothing")
        assertEquals(listOf(1, 0), listOf(serverA.postCount, serverA.getCount))

        serverA.unavailable = false
        time.moveTo(START + BACKOFF)
        waitUntil { accepted(FIRST) && accepted(SECOND) }
        assertEquals(listOf(observation(FIRST), observation(FIRST), observation(SECOND)), serverA.sent())
        assertEquals(2, serverA.getCount, "after a restart the second report must also ask before its POST")
    }

    /** The registry fails for the second window, but the accepted first one shows the operator of the event. */
    @Test
    fun anAcceptedReportStillNamesTheOperatorOfItsEvent() {
        var registryFails = true
        val resolver = SubmissionConfigurationResolver { _, _, completion ->
            completion(
                if (registryFails) SubmissionConfigurationResolution.RetryableFailure("timeout") else resolved(contextA),
            )
        }
        val previous = Phone(resolver = resolver)
        previous.closeWindow(contextA)
        waitUntil { accepted(FIRST) && inFlightCount() == 0 }
        previous.drain.close()
        // A new process. The old one remembers the operator from its join and would not ask (beid#1150).
        val phone = Phone(resolver = resolver)
        phone.closeWindow(contextA.copy(submissionConfiguration = null))
        waitUntil { waitingTimes() == listOf(START + BACKOFF) && time.pending == listOf(START + BACKOFF) }

        phone.closeWindow(contextB.copy(submissionConfiguration = eventBAtServerA().configuration))

        assertEquals(2, reportRows().size, "the third window must wait behind the second")
        registryFails = false
        time.moveTo(START + BACKOFF)
        waitUntil { accepted(SECOND) && accepted(THIRD) }
        assertEquals(listOf(observation(FIRST), observation(SECOND), observation(THIRD)), serverA.sent())
    }

    /**
     * The last revisions stand for a full queue here. A file at its size limit
     * of 8 MiB gives the same error, but would make the test slow. Opening and
     * closing the second window still fit, and no report can start after that.
     */
    @Test
    fun aFullQueueKeepsTheTimerOfTheWaitingReport() {
        serverA.unavailable = true
        val phone = relaunchedAtRevision(Long.MAX_VALUE - 3)

        phone.closeWindow(contextB)

        val queue = ledgerFile.readText()
        assertEquals("revision\t${Long.MAX_VALUE - 1}", queue.lines()[1])
        assertEquals(2, queue.lines().count { it.startsWith("window\t") })
        assertEquals(listOf(START + BACKOFF), time.pending)

        time.moveTo(START + BACKOFF)

        assertEquals(listOf(START + 2 * BACKOFF), time.pending, "the retry does not fit either and is planned again")
        assertEquals(queue, ledgerFile.readText())
        assertEquals(listOf(1, 0, 0), listOf(serverA.postCount, serverA.getCount, serverB.postCount))
    }

    /** One more change fits: the start of the retry. Its result does not. */
    @Test
    fun aResultWithoutRoomInTheQueueIsKeptAndPlannedAgain() {
        serverA.unavailable = true
        relaunchedAtRevision(Long.MAX_VALUE - 2)

        time.moveTo(START + BACKOFF)

        waitUntil { serverA.getCount == 1 && time.pending == listOf(START + 2 * BACKOFF) }
        assertEquals(1, inFlightCount(), "the queue file still has the report in flight")
        assertEquals(1, serverA.postCount)
    }

    @Test
    fun aWaitingReportIsNotForgottenWhenAnotherOperatorsResultCannotBeSaved() {
        serverA.unavailable = true
        val phone = Phone(beforeReceiptIsSaved = { ledgerWrites.failing = true })
        phone.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.pending == listOf(START + BACKOFF) }
        time.moveTo(START + 10_000L)

        phone.closeWindow(contextB)
        waitUntil { accepted(SECOND) && time.pending == listOf(START + 10_000L + BACKOFF) }
        assertEquals(1, inFlightCount(), "the acceptance must not have reached the queue file")

        ledgerWrites.failing = false
        time.moveTo(START + 10_000L + BACKOFF)
        waitUntil { serverA.getCount == 1 && time.pending == listOf(time.millis + BACKOFF) }
        assertEquals(0, inFlightCount())
        assertEquals(1, serverB.postCount)
        assertEquals(0, serverB.getCount)
    }

    @Test
    fun aRetryThatCannotBeWrittenIsPlannedAgainWithAWait() {
        serverA.unavailable = true
        val phone = Phone()
        phone.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.pending == listOf(START + BACKOFF) }

        ledgerWrites.failing = true
        time.moveTo(START + BACKOFF)
        assertEquals(listOf(START + 2 * BACKOFF), time.pending)
        assertEquals(0, serverA.getCount, "nothing may be sent before it is recorded")

        ledgerWrites.failing = false
        serverA.unavailable = false
        time.moveTo(START + 2 * BACKOFF)
        waitUntil { accepted(FIRST) }
    }

    /** No other report waits, so only this timer can start the queue again. */
    @Test
    fun aFirstReportThatCannotBeWrittenIsPlannedAgainWithAWait() {
        val phone = Phone(beforeDrain = { ledgerWrites.failing = true })
        phone.closeWindow(contextA)
        assertEquals(listOf(START + BACKOFF), time.pending)
        assertEquals(0, serverA.postCount, "nothing may be sent before it is recorded")

        ledgerWrites.failing = false
        time.moveTo(START + BACKOFF)
        waitUntil { accepted(FIRST) }
    }

    @Test
    fun anOperatorIsTheOriginOfItsEndpoint() {
        val origin = submissionOperatorOrigin("https://operator.example")
        assertEquals("https://operator.example:443", origin)
        assertEquals(origin, submissionOperatorOrigin("https://Operator.Example:443/v1/observations"))
        assertNotEquals(origin, submissionOperatorOrigin("https://operator.example:8443"))
        assertNotEquals(origin, submissionOperatorOrigin("https://other.example"))
        assertNull(submissionOperatorOrigin("not an endpoint"))
    }

    /** beid#951. All three windows have one operator, so the new one would otherwise wait behind the earlier ones. */
    @Test
    fun earlierWindowsStayUntilTheSeparateYesAndHoldNothingBack() {
        serverA.unavailable = true
        val earlier = Phone()
        earlier.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.planned == 1 }
        earlier.closeWindow(contextA)
        val phone = relaunchedAfterAnEarlierBuild(earlier)
        assertEquals(emptyList(), time.pending, "a held report sets no timer")
        assertTrue(phone.sending.holdsEarlierObservations.value)

        serverA.unavailable = false
        phone.closeWindow(contextA)
        waitUntil { accepted(THIRD) && inFlightCount() == 0 }
        time.moveTo(START + BACKOFF)
        phone.drain.start()
        assertEquals(listOf(observation(FIRST), observation(THIRD)), serverA.sent())
        assertEquals(0, serverA.getCount)

        val stored = listOf(FIRST, SECOND).map(::observation)
        phone.sending.allowEarlierObservations()

        waitUntil { accepted(FIRST) && accepted(SECOND) && inFlightCount() == 0 }
        assertEquals(stored, serverA.sent().drop(2), "in closing order, with the bytes stored before")
        assertEquals(1, serverA.getCount, "the one sent before asks for its receipt first")
        waitUntil { !phone.sending.holdsEarlierObservations.value }
    }

    @Test
    fun aRestartContactsNobodyForEarlierReportsInFlightOrWaiting() {
        serverA.unavailable = true
        serverB.unavailable = true
        val earlier = Phone()
        earlier.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.planned == 1 }
        earlier.closeWindow(contextB)
        waitUntil { serverB.postCount == 1 && time.planned == 2 }
        serverA.unavailable = false
        serverB.unavailable = false
        val phone = relaunchedAfterAnEarlierBuild(earlier) { inFlightAgain(FIRST) }

        assertEquals(0, inFlightCount(), "it must not block the queue")
        assertEquals(listOf("1", "1"), reportRows().map { it[3] }, "the attempts stay counted")
        assertEquals(emptyList(), time.pending)
        phone.closeWindow(contextA)
        waitUntil { accepted(THIRD) && inFlightCount() == 0 }
        assertEquals(listOf(2, 0, 1, 0), contacts())

        time.moveTo(START + BACKOFF)
        phone.sending.allowEarlierObservations()
        waitUntil { accepted(FIRST) && accepted(SECOND) && inFlightCount() == 0 }
        assertEquals(listOf(3, 1, 2, 1), contacts(), "each asks for its receipt before it is sent again")
    }

    @Test
    fun anEarlierReportInFlightContactsNobodyWhenTheQueueCannotBeWritten() {
        serverA.unavailable = true
        val earlier = Phone()
        earlier.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.planned == 1 }
        serverA.unavailable = false
        val phone = relaunchedAfterAnEarlierBuild(earlier) {
            inFlightAgain(FIRST)
            ledgerWrites.failing = true
        }
        assertEquals(listOf(START + BACKOFF), time.pending, "only the write is tried again")

        ledgerWrites.failing = false
        time.moveTo(START + BACKOFF)

        assertEquals(0, inFlightCount())
        assertEquals(emptyList(), time.pending)
        phone.closeWindow(contextB)
        waitUntil { accepted(SECOND) }
        assertEquals(listOf(1, 0, 1, 0), contacts())
    }

    @Test
    fun anEarlierWindowAsksNeitherThePersonNorTheRegistry() {
        ReportSending(permissionFile, enabled = true).withdraw()
        val earlier = Phone()
        earlier.closeWindow(contextA.copy(submissionConfiguration = null))
        var questions = 0
        val resolver = SubmissionConfigurationResolver { _, _, completion ->
            questions++
            completion(resolved(contextA))
        }
        val phone = relaunchedAfterAnEarlierBuild(earlier, resolver)
        assertFalse(phone.sending.choice.value.isAsking)
        assertTrue(phone.sending.holdsEarlierObservations.value)

        phone.closeWindow(contextB)
        assertTrue(phone.sending.choice.value.isAsking, "a new window does ask")
        phone.sending.answer(allows = true)
        waitUntil { accepted(SECOND) && inFlightCount() == 0 }
        assertEquals(0, questions)
        assertEquals(listOf(0, 0, 1, 0), contacts())

        phone.sending.allowEarlierObservations()
        waitUntil { accepted(FIRST) }
        assertEquals(1, questions)
        assertEquals(listOf(1, 0, 1, 0), contacts())
    }

    /** The app of the earlier build ended while it asked the registry, so the report is in flight without an operator. */
    @Test
    fun aRestartDoesNotAskTheRegistryForAnEarlierReportInFlight() {
        val earlier = Phone(resolver = SubmissionConfigurationResolver { _, _, _ -> })
        earlier.closeWindow(contextA.copy(submissionConfiguration = null))
        assertEquals(1, inFlightCount())
        var questions = 0
        val phone = relaunchedAfterAnEarlierBuild(
            earlier,
            SubmissionConfigurationResolver { _, _, completion ->
                questions++
                completion(resolved(contextA))
            },
        )
        assertEquals(0, questions)
        assertEquals(0, inFlightCount(), "it must not block the queue")
        assertTrue(phone.sending.holdsEarlierObservations.value)

        phone.closeWindow(contextB)
        waitUntil { accepted(SECOND) && inFlightCount() == 0 }
        assertEquals(0, questions)
        assertEquals(listOf(0, 0, 1, 0), contacts())

        phone.sending.allowEarlierObservations()
        waitUntil { accepted(FIRST) }
        assertEquals(1, questions)
        assertEquals(listOf(1, 1, 1, 0), contacts(), "it asks for its receipt before it is sent")
    }

    @Test
    fun afterAWithdrawalANewYesHoldsEarlierWindowsAgain() {
        serverA.unavailable = true
        val earlier = Phone()
        earlier.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.planned == 1 }
        val phone = relaunchedAfterAnEarlierBuild(earlier)
        time.moveTo(START + BACKOFF)
        phone.sending.allowEarlierObservations()
        waitUntil { serverA.getCount == 1 && time.pending == listOf(START + 2 * BACKOFF) }

        phone.sending.withdraw()
        assertTrue(phone.sending.holdsEarlierObservations.value)
        phone.sending.answer(allows = true)
        serverA.unavailable = false
        time.moveTo(START + 2 * BACKOFF)
        phone.drain.start()

        assertEquals(emptyList(), time.pending)
        assertEquals(0, inFlightCount())
        assertEquals(listOf(1, 1, 0, 0), contacts())
    }

    /** The hold looks only at who opened the window. A finished record with an unfinished queue row stays as before. */
    @Test
    fun aWindowOfThisBuildWhoseAcceptanceMissedTheQueueIsNotHeld() {
        val phone = Phone(beforeReceiptIsSaved = { ledgerWrites.failing = true })
        phone.closeWindow(contextA)
        waitUntil { accepted(FIRST) && time.pending == listOf(START + BACKOFF) }
        phone.drain.close()
        assertEquals(1, inFlightCount())
        ledgerWrites.failing = false

        val relaunched = Phone()
        relaunched.accumulator.recoverAfterRelaunch()
        relaunched.drain.resumeAfterRestore()

        waitUntil { serverA.getCount == 1 && inFlightCount() == 0 }
        assertEquals(listOf("acknowledged"), reportRows().map { it[4] })
        assertFalse(relaunched.sending.holdsEarlierObservations.value)
        assertEquals(listOf(1, 1, 0, 0), contacts())
    }

    /** Both permissions end during the lookup, and only the ordinary one comes back before its answer. */
    @Test
    fun noPostFollowsALookupDuringWhichTheSeparateYesEnded() {
        serverA.unavailable = true
        val earlier = Phone()
        earlier.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.planned == 1 }
        val phone = relaunchedAfterAnEarlierBuild(earlier)
        serverA.unavailable = false
        serverA.beforeLookupAnswer = {
            phone.sending.withdraw()
            phone.sending.answer(allows = true)
        }
        time.moveTo(START + BACKOFF)

        phone.sending.allowEarlierObservations()

        waitUntil { serverA.getCount == 1 && inFlightCount() == 0 }
        assertTrue(phone.sending.choice.value.isAllowed)
        assertEquals(listOf(1, 1, 0, 0), contacts())
        assertEquals(emptyList(), time.pending)
    }

    /** One process: new objects over the same files. */
    private inner class Phone(
        beforeReceiptIsSaved: () -> Unit = {},
        private val beforeDrain: () -> Unit = {},
        resolver: SubmissionConfigurationResolver? = null,
    ) {
        private val submissionRecordStore = SubmissionRecordStore(submissionRecordFile)
        val accumulator: WindowObservationAccumulator = WindowObservationAccumulator(
            context = { joined },
            cryptography = Signer(),
            ledgerStore = UnsentWindowLedgerStore(ledgerFile).also { it.serialization = ledgerWrites },
            draftStore = WindowObservationDraftStore(directory.resolve("draft.snapshot")),
            observationDirectory = directory.resolve("observations"),
            nowEpochSeconds = { START / 1_000.0 },
            submissionRecordStore = submissionRecordStore,
            newWindowId = { UUID.fromString(windowIds.removeFirst()) },
            ledgerInstanceId = { "000102030405060708090a0b0c0d0e0f" },
            onSubmissionEmitted = { submission, origin -> receive(submission, origin) },
            onWindowClosed = { startDrain() },
            reportProofLinkStore = null,
            asksBeforeSending = true,
            mayStartEarlierWindows = { mayStartEarlierWindows() },
        )
        val sending = ReportSending(permissionFile, enabled = true).also { it.follow(session) }
        val drain: WindowObservationSubmissionDrain = WindowObservationSubmissionDrain(
            accumulator = accumulator,
            submissionRecordStore = submissionRecordStore,
            client = createSubmissionClient(),
            nowEpochMilliseconds = { time.millis },
            allowInsecureLoopbackForTests = true,
            receiptPersistenceGate = {
                beforeReceiptIsSaved()
                true
            },
            configurationResolver = resolver,
            retryScheduler = time,
            sending = sending,
        )

        init {
            sending.onAllowed = { drain.start() }
        }

        private fun receive(
            submission: UnsentWindowSubmission,
            origin: SubmissionEmissionOrigin,
        ) = drain.receiveEmittedSubmission(submission, origin)

        private fun mayStartEarlierWindows(): Boolean = sending.isEarlierAllowed

        private fun startDrain() {
            beforeDrain()
            drain.drain()
        }

        /** The closing starts the drain, as in the app. */
        fun closeWindow(context: WindowObservationContext) {
            joined = context
            accumulator.observe(ENIN, PEER, REPORTER, recording = true)
            check(accumulator.close())
        }
    }

    /**
     * The process of [earlier] ends, and all its windows become those of a
     * build that never asked: their records have no mark of the opening build.
     */
    private fun relaunchedAfterAnEarlierBuild(
        earlier: Phone,
        resolver: SubmissionConfigurationResolver? = null,
        beforeLaunch: () -> Unit = {},
    ): Phone {
        earlier.drain.close()
        val records = submissionRecordFile.readText()
        check("\"openedByAskingBuild\":true" in records)
        submissionRecordFile.writeText(records.replace(",\"openedByAskingBuild\":true", ""))
        beforeLaunch()
        return Phone(resolver = resolver).also {
            it.accumulator.recoverAfterRelaunch()
            it.drain.resumeAfterRestore()
        }
    }

    /** The first window waits for server A. Then the app starts again with another revision in the queue file. */
    private fun relaunchedAtRevision(revision: Long): Phone {
        val phone = Phone()
        phone.closeWindow(contextA)
        waitUntil { serverA.postCount == 1 && time.planned == 1 }
        phone.drain.close()
        val lines = ledgerFile.readLines().toMutableList()
        check(lines[1].startsWith("revision\t"))
        lines[1] = "revision\t$revision"
        ledgerFile.writeText(lines.joinToString("\n", postfix = "\n"))
        val relaunched = Phone()
        relaunched.accumulator.recoverAfterRelaunch()
        relaunched.drain.resumeAfterRestore()
        assertEquals(listOf(START + BACKOFF), time.pending)
        return relaunched
    }

    private fun eventBAtServerA(): SubmissionConfigurationResolution.Resolved {
        val endpoint = requireNotNull(contextA.submissionConfiguration).submissionEndpoint
        return SubmissionConfigurationResolution.Resolved(configuration(endpoint, EVENT_B, RECEIPT_KEY_A))
    }

    private fun accepted(windowId: String): Boolean =
        SubmissionRecordStore(submissionRecordFile).recordFor(windowId)?.acceptanceReceiptHex != null

    private fun stoppedBecause(windowId: String): String? =
        SubmissionRecordStore(submissionRecordFile).recordFor(windowId)?.terminalErrorCode

    private fun reportRows(): List<List<String>> =
        ledgerFile.readLines().map { it.split('\t') }.filter { it.first() == "report" }

    /** POSTs and questions for a receipt, first those of server A. */
    private fun contacts(): List<Int> = listOf(serverA.postCount, serverA.getCount, serverB.postCount, serverB.getCount)

    /** The state in which a process ends between the choice of a report and its result. */
    private fun inFlightAgain(windowId: String = FIRST) {
        val windowHex = windowId.encodeToByteArray().toLowercaseHex()
        val lines = ledgerFile.readLines().map { line ->
            val fields = line.split('\t').toMutableList()
            if (fields.first() == "report" && fields.last() == windowHex) {
                check(fields[4] == "retryable_failed")
                fields[4] = "in_flight"
                fields[5] = "-"
            }
            fields.joinToString("\t")
        }
        ledgerFile.writeText(lines.joinToString("\n", postfix = "\n"))
    }

    private fun inFlightCount(): Int = reportRows().count { it[4] == "in_flight" }

    private fun waitingTimes(): List<Long> = reportRows().filter { it[4] == "retryable_failed" }.map { it[5].toLong() }

    private fun observation(windowId: String): String =
        directory.resolve("observations").listFiles().orEmpty()
            .single { it.name.startsWith(windowId) }
            .readBytes()
            .toLowercaseHex()

    private fun StubOperatorServer.sent(): List<String> = postBodies.map { it.toLowercaseHex() }

    private fun resolved(context: WindowObservationContext): SubmissionConfigurationResolution =
        SubmissionConfigurationResolution.Resolved(requireNotNull(context.submissionConfiguration))

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "condition not met in time" }
            Thread.sleep(10)
        }
    }

    /** The clock and the retry timer. A task runs only when [moveTo] reaches its time. */
    private class FakeTime : WindowObservationSubmissionDrain.RetryScheduler {
        private class Task(val dueAt: Long, val action: () -> Unit)

        private val tasks = mutableListOf<Task>()

        @Volatile
        var millis = START
            private set

        /** How often a timer was set. Setting it is the last step of a drain that starts nothing. */
        @Volatile
        var planned = 0
            private set

        val pending: List<Long> get() = synchronized(tasks) { tasks.map { it.dueAt } }

        override fun schedule(delayMillis: Long, task: () -> Unit): WindowObservationSubmissionDrain.RetryHandle {
            val scheduled = Task(millis + delayMillis, task)
            synchronized(tasks) {
                tasks.add(scheduled)
                planned++
            }
            return WindowObservationSubmissionDrain.RetryHandle { synchronized(tasks) { tasks.remove(scheduled) } }
        }

        fun moveTo(target: Long) {
            millis = target
            val due = synchronized(tasks) {
                tasks.filter { it.dueAt <= target }.also { tasks.removeAll(it) }
            }
            due.forEach { it.action() }
        }
    }

    private class FaultyWrites : StoreWriteSerialization {
        @Volatile
        var failing = false

        override fun <T> serialized(action: () -> T): T {
            if (failing) throw IOException("no space left on device")
            return action()
        }
    }

    private class Signer : FakeSensingCryptography(eventSigningPublicKeyResult = SIGNING_KEY.hexToByteArray()) {
        override fun signWindowReport(eventCode: String, bytes: ByteArray): SensingRecoverableSignature {
            val (r, s) = TestSecp256k1.sign(MessageDigest.getInstance("SHA-256").digest(bytes), 1)
            return SensingRecoverableSignature(r, s, 0)
        }
    }

    private companion object {
        const val START = 1_800_000_000_000L
        const val BACKOFF = 30_000L
        const val ENIN = 6_000_000L
        const val FIRST = "00112233-4455-6677-8899-aabbccddeeff"
        const val SECOND = "11112233-4455-6677-8899-aabbccddeeff"
        const val THIRD = "22112233-4455-6677-8899-aabbccddeeff"
        val EVENT_A = "21".repeat(32)
        val EVENT_B = "31".repeat(32)
        val DEFINITION_DIGEST = "22".repeat(32)

        /** The public keys of the private keys 1, 2 and 3. */
        const val SIGNING_KEY = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
        const val RECEIPT_KEY_A = "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5"
        const val RECEIPT_KEY_B = "02f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f9"
        const val REPORTER = "0110101010101010101010101010101010"
        const val PEER = "0133333333333333333333333333333333"

        fun server(
            eventId: String,
            receiptKey: String,
            receiptPrivateScalar: Int,
            otherEventId: String? = null,
        ) = StubOperatorServer(
            operatorIdHex = testAcceptanceOperatorIdHex(receiptKey),
            eventIdHex = eventId,
            receiptPublicKeyHex = receiptKey,
            receiptPrivateScalar = receiptPrivateScalar,
            nowEpochSeconds = { START / 1_000L },
            otherEventIdHex = otherEventId,
        )

        fun configuration(endpoint: String, eventId: String, receiptKey: String): SubmissionOperatorConfiguration =
            requireNotNull(
                createSubmissionOperatorConfiguration(
                    endpoint = endpoint,
                    receiptPublicKeyHex = receiptKey,
                    eventIdHex = eventId,
                    eventDefinitionDigestHex = DEFINITION_DIGEST,
                    allowInsecureLoopbackForTests = true,
                ),
            )

        fun joinContext(eventCode: String, eventId: String, configuration: SubmissionOperatorConfiguration) =
            WindowObservationContext(
                eventCode = eventCode,
                eventIdHex = eventId,
                eventDefinitionDigestHex = DEFINITION_DIGEST,
                definitionPeriod = 1_700_000_000L..1_900_000_000L,
                participantCommitmentHex = "ab".repeat(32),
                submissionConfiguration = configuration,
            )
    }
}
