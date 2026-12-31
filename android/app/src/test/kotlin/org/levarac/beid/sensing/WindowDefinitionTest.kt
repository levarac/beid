package org.levarac.beid.sensing

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.levarac.beid.persistence.ClosedUnsignedWindowStore
import org.levarac.beid.persistence.StoreWriteSerialization
import org.levarac.beid.persistence.SubmissionRecordStore
import org.levarac.beid.persistence.UnsentWindowLedgerStore
import org.levarac.beid.persistence.WindowObservationDraftStore
import org.levarac.beid.persistence.withFolderSync
import org.levarac.beid.shared.report.ClosedUnsignedWindow
import org.levarac.beid.shared.report.UnsentWindowSubmission
import org.levarac.beid.shared.report.UnsentWindowSubmissionSummary
import org.levarac.beid.ui.screens.readTodaySubmissionStatus
import org.levarac.parallax.registry.EventDefinitionResolution
import org.levarac.parallax.submission.StoredObservationDefinition
import org.levarac.parallax.submission.SubmissionOperatorConfiguration
import org.levarac.parallax.submission.createSubmissionClient
import org.levarac.parallax.submission.createSubmissionOperatorConfiguration
import org.levarac.parallax.submission.restoreStoredObservation
import org.levarac.parallax.submission.storedObservationDefinition

/**
 * beid#1150: a window is signed with the definition in force when it closed.
 *
 * One event with three periods of 15 minutes, each with a definition and an
 * operator of its own. The production accumulator, requests and drain run
 * against three local servers. The clock, the timers and the registry are
 * fakes, so no test waits for time to pass.
 */
class WindowDefinitionTest {
    private val directory: File = Files.createTempDirectory("window-definition").toFile()
    private val draftFile = directory.resolve("draft.snapshot")
    private val recordFile = directory.resolve("submission-records.json")
    private val closedWindowFolder = directory.resolve("closed-unsigned-windows-v1")
    private val recordWrites = FaultyWrites()
    private val observationWrites = FaultyWrites()
    private val ledgerWrites = FaultyWrites()
    private val draftWrites = FaultyWrites()

    @Volatile
    private var now = PERIOD_1.first
    private var thirdPeriod = PERIOD_3
    private val closingTimers = Timers()
    private val retryTimers = Timers()

    private val server1 = server(KEY_2, receiptPrivateScalar = 2) { PERIOD_1.first }
    private val server2 = server(KEY_3, receiptPrivateScalar = 3) { PERIOD_2.first }
    private val server3 = server(KEY_1, receiptPrivateScalar = 1) { thirdPeriod.first }
    private val definition1 = definition(server1.start(), KEY_2, DIGEST_1, PERIOD_1)
    private val definition2 = definition(server2.start(), KEY_3, DIGEST_2, PERIOD_2)
    private val endpoint3 = server3.start()
    private val definition3 get() = definition(endpoint3, KEY_1, DIGEST_3, thirdPeriod)

    private val registry = Registry()
    private val signer = Signer()
    private var joined = join(definition1)
    private var openedWindows = 0

    /** The work of a pass that waits for its thread. */
    private val heldTasks = mutableListOf<Runnable>()
    private var holdsTasks = false

    @AfterTest
    fun stopServers() = listOf(server1, server2, server3).forEach { it.stop() }

    // Criterion 1

    @Test
    fun oneUnreadableWindowDoesNotBlockTheOthersOrLoseItsOwnRetry() {
        registry.error = "timeout"
        val phone = Phone()
        phone.closeWindowAt(CLOSING)
        phone.closeWindowAt(CLOSING + 300)
        val first = closedWindowFolder.resolve("${window(1)}.snapshot")
        check(first.setReadable(false))
        try {
            registry.error = null
            phone.drain.start()
            assertSigned(window(2), CLOSING + 300, definition2)
            assertTrue(first.isFile)
        } finally {
            check(first.setReadable(true))
        }
        phone.drain.start()
        assertSigned(window(1), CLOSING, definition2)
    }

    @Test
    fun aTriggerDuringAFailedQuestionStillStartsAnotherPass() {
        val phone = Phone()
        registry.beforeQuestion = {
            registry.beforeQuestion = null
            phone.drain.start()
            throw IOException("question failed")
        }
        phone.closeWindowAt(CLOSING)
        assertEquals(listOf(CLOSING, CLOSING), registry.asked)
        assertSigned(window(1), CLOSING, definition2)
    }

    @Test
    fun aWindowInThePeriodOfTheJoinIsSignedAndSentWithTheRegistryDown() {
        registry.error = "timeout"
        val phone = Phone()

        phone.closeWindowAt(PERIOD_1.first + 60)
        phone.closeWindowAt(PERIOD_1.last)

        waitUntil { accepted(window(1)) && accepted(window(2)) }
        assertSigned(window(1), PERIOD_1.first + 60, definition1)
        assertSigned(window(2), PERIOD_1.last, definition1)
        assertEquals(2, server1.postCount)
        assertEquals(emptyList(), registry.asked)
    }

    /** Only the address is missing after such a join, so only that is asked for, and for the time of the window. */
    @Test
    fun aWindowWhoseServerIsUnknownIsSignedAtOnceAndItsOperatorIsAskedForTheTimeOfTheObservation() {
        registry.error = "timeout"
        joined = join(definition1).copy(submissionConfiguration = null)
        val phone = Phone()
        val closing = PERIOD_1.first + 300

        phone.closeWindowAt(closing)

        assertEquals(DIGEST_1, observation(window(1)).eventDefinitionDigestHex)
        assertEquals(emptyList(), waiting())
        val unresolved = assertNotNull(record(window(1)))
        assertNull(unresolved.submissionEndpoint)
        assertEquals(DIGEST_1, unresolved.eventDefinitionDigestHex)
        assertEquals(PERIOD_1.first to PERIOD_1.last, unresolved.validFrom to unresolved.validUntil)

        registry.error = null
        moveTo(PERIOD_2.first + 100)

        waitUntil { accepted(window(1)) }
        assertEquals(listOf(closing, closing), registry.operatorAsked)
        assertEquals(emptyList(), registry.asked)
        assertSigned(window(1), closing, definition1)
        assertEquals(listOf(1, 0), listOf(server1.postCount, server2.postCount))
    }

    // Criterion 2

    @Test
    fun eachWindowGetsTheDefinitionOfItsOwnClosingTimeToTheSecond() {
        val phone = Phone()

        phone.closeWindowAt(PERIOD_1.last)
        // Open across the change: sensed in the first period, closed in the second.
        phone.closeWindowAt(PERIOD_2.first)
        phone.closeWindowAt(PERIOD_2.last)
        phone.closeWindowAt(PERIOD_3.first)

        waitUntil { (1..4).all { accepted(window(it)) } }
        assertSigned(window(1), PERIOD_1.last, definition1)
        assertSigned(window(2), PERIOD_2.first, definition2)
        assertSigned(window(3), PERIOD_2.last, definition2)
        assertSigned(window(4), PERIOD_3.first, definition3)
        assertEquals(listOf(1, 2, 1), listOf(server1.postCount, server2.postCount, server3.postCount))
        assertEquals(listOf(PERIOD_2.first, PERIOD_3.first), registry.asked, "a known definition needs no question")
    }

    /** Until its own operator is known, a window must not be taken for one of the operator of another period. */
    @Test
    fun aWindowOfALaterPeriodIsNotHeldBackByAReportForTheOperatorOfTheFirst() {
        server1.unavailable = true
        val phone = Phone()
        phone.closeWindowAt(PERIOD_1.first + 60)
        waitUntil { retryTimers.planned == 1 }

        joined = join(definition2).copy(submissionConfiguration = null)
        phone.closeWindowAt(CLOSING)

        waitUntil { accepted(window(2)) }
        assertFalse(accepted(window(1)))
        assertSigned(window(2), CLOSING, definition2)
        assertEquals(1, server2.postCount)
    }

    @Test
    fun aWindowOfALaterPeriodIsNotHeldBackWhileNeitherOperatorIsKnown() {
        registry.unanswered = PERIOD_1
        val phone = Phone()
        joined = join(definition1).copy(submissionConfiguration = null)
        phone.closeWindowAt(PERIOD_1.first + 60)
        waitUntil { retryTimers.planned == 1 }

        joined = join(definition2).copy(submissionConfiguration = null)
        phone.closeWindowAt(CLOSING)

        waitUntil { accepted(window(2)) }
        assertFalse(accepted(window(1)))
        assertEquals(listOf(0, 1), listOf(server1.postCount, server2.postCount))
    }

    /** Two periods with one operator: its older report goes first, although the later address is learned late. */
    @Test
    fun aReportWhoseOperatorIsLearnedLateWaitsBehindTheOlderReportOfThatOperator() {
        val sameOperator = definition(definition1.submissionEndpoint, KEY_2, DIGEST_2, PERIOD_2)
        registry.definitions = listOf(definition1, sameOperator)
        server1.unavailable = true
        val phone = Phone()
        phone.closeWindowAt(PERIOD_1.first + 60)
        waitUntil { retryTimers.planned == 1 }

        joined = join(sameOperator).copy(submissionConfiguration = null)
        phone.closeWindowAt(CLOSING)

        waitUntil { retryTimers.planned == 2 }
        assertEquals(listOf(CLOSING), registry.operatorAsked)
        assertSigned(window(2), CLOSING, sameOperator)
        assertEquals(UnsentWindowSubmissionSummary(queued = 1, retrying = 1), today())
        assertEquals(1, server1.postCount, "only the first report was ever posted")
    }

    // Criterion 3

    @Test
    fun aWindowOfThePeriodBeforeIsSignedAfterARestartWithItsOwnTimeAndDefinitionAndSentOnce() {
        registry.error = "timeout"
        val first = Phone()
        first.closeWindowAt(CLOSING)
        assertEquals(listOf(window(1)), waiting())
        assertEquals(emptyMap(), observations())
        assertEquals(0, signer.signatureCount)
        first.drain.close()

        now = PERIOD_3.first + 10
        registry.error = null
        Phone().recover()

        waitUntil { today() == UnsentWindowSubmissionSummary(accepted = 1) }
        assertSigned(window(1), CLOSING, definition2)
        assertEquals(emptyList(), waiting())
        assertEquals(listOf(CLOSING, CLOSING), registry.asked)
        Phone().recover()
        assertEquals(1, signer.signatureCount)
        assertEquals(UnsentWindowSubmissionSummary(accepted = 1), today())
        assertEquals(listOf(0, 1, 0), listOf(server1.postCount, server2.postCount, server3.postCount))
    }

    @Test
    fun theRegistryIsAskedWhenAWindowClosesWhenAReportIsRetriedInTheForegroundAndAtTheStart() {
        registry.error = "timeout"
        server1.unavailable = true
        val phone = Phone()
        phone.closeWindowAt(PERIOD_1.first + 60)
        waitUntil { retryTimers.planned == 1 }
        assertEquals(0, registry.asked.size)

        phone.closeWindowAt(CLOSING)
        assertEquals(1, registry.asked.size, "a window has closed")

        // The first report was due again at once and has failed again.
        waitUntil { retryTimers.planned == 2 }
        moveTo(now + 30)
        assertEquals(2, registry.asked.size, "a report is retried")
        waitUntil { retryTimers.planned == 3 }

        WindowObservationRuntime(phone.accumulator, phone.drain, WindowObservationContextState(), allowedReportSending())
            .drainPendingSubmissions()
        assertEquals(3, registry.asked.size, "the app comes to the foreground")

        phone.drain.close()
        Phone().recover()
        assertEquals(List(4) { CLOSING }, registry.asked, "the app starts")
    }

    @Test
    fun aReportThatIsSentAgainAsksOnceWhateverStartedIt() {
        registry.error = "timeout"
        server1.unavailable = true
        val phone = Phone()
        phone.closeWindowAt(PERIOD_1.first + 60)
        waitUntil { retryTimers.planned == 1 }
        phone.closeWindowAt(CLOSING)
        waitUntil { retryTimers.planned == 2 }
        assertEquals(1, registry.asked.size)

        phone.drain.drain()
        assertEquals(1, registry.asked.size, "no report is due")

        now += 30
        // As after the result of another report, without the timer.
        phone.drain.drain()
        assertEquals(2, registry.asked.size, "a report is sent again")
        waitUntil { retryTimers.planned == 4 }

        now += 30
        phone.drain.start()
        assertEquals(3, registry.asked.size, "the start has asked already")
        waitUntil { retryTimers.planned == 5 }
    }

    @Test
    fun anOccasionDuringAPassThatCannotReachTheRegistryStartsOneNewPass() {
        registry.error = "timeout"
        registry.holdsAnswers = true
        val phone = Phone()
        phone.closeWindowAt(CLOSING)
        phone.closeWindowAt(CLOSING + 300)
        assertEquals(listOf(CLOSING), registry.asked)

        registry.releaseAnswers()

        assertEquals(listOf(CLOSING, CLOSING), registry.asked, "one new pass, which ends in the same way")
        assertEquals(listOf(window(1), window(2)), waiting())
    }

    @Test
    fun triggersDuringAQuestionSendNoSecondOneAndItsAnswerSignsEveryWindowOfThePeriod() {
        registry.holdsAnswers = true
        val phone = Phone()
        phone.closeWindowAt(CLOSING)
        repeat(2) { phone.drain.start() }
        phone.closeWindowAt(CLOSING + 300)
        assertEquals(listOf(CLOSING), registry.asked)
        assertEquals(listOf(window(1), window(2)), waiting())

        registry.releaseAnswers()

        assertSigned(window(1), CLOSING, definition2)
        assertSigned(window(2), CLOSING + 300, definition2)
        assertEquals(listOf(CLOSING), registry.asked)
    }

    @Test
    fun aWindowClosedByTheTimerByNewFiveMinutesOrByTheEndOfTheSessionKeepsItsOwnTime() {
        registry.error = "timeout"
        val phone = Phone(closesByTimer = true)
        now = PERIOD_2.first + 10
        phone.detect()
        moveTo(PERIOD_2.first + 330)
        assertEquals(listOf(window(1)), waiting(), "the timer must have closed the window")
        phone.detect()
        now = PERIOD_2.first + 610
        phone.detect()
        assertEquals(listOf(window(1), window(2)), waiting(), "a new five minutes must have closed the window")
        now = PERIOD_2.first + 615
        assertTrue(phone.accumulator.close())

        registry.error = null
        now = PERIOD_3.first + 10
        phone.drain.start()

        assertSigned(window(1), PERIOD_2.first + 330, definition2)
        assertSigned(window(2), PERIOD_2.first + 610, definition2)
        assertSigned(window(3), PERIOD_2.first + 615, definition2)
        assertEquals(emptyList(), waiting())
    }

    @Test
    fun aWindowLeftByACrashIsSignedAtTheStartInsideThePeriodOfAJoinWithoutAServer() {
        registry.error = "timeout"
        joined = join(definition1).copy(submissionConfiguration = null)
        now = PERIOD_1.first + 60
        Phone().detect()

        now = PERIOD_1.first + 500
        Phone().recover()

        val recovered = observation(window(1))
        assertEquals(PERIOD_1.first + 500, recovered.observedAtEpochSeconds)
        assertEquals(DIGEST_1, recovered.eventDefinitionDigestHex)
        assertEquals(emptyList(), registry.asked)
        assertFalse(draftFile.exists())
    }

    @Test
    fun aWindowLeftByACrashWaitsForTheDefinitionOfTheTimeOfItsRecovery() {
        registry.error = "timeout"
        now = PERIOD_1.first + 60
        Phone().detect()

        now = PERIOD_2.first + 100
        val phone = Phone()
        phone.recover()
        assertEquals(emptyMap(), observations())
        assertEquals(listOf(window(1)), waiting())
        assertFalse(draftFile.exists())

        registry.error = null
        now = PERIOD_3.first + 10
        phone.drain.start()
        assertSigned(window(1), PERIOD_2.first + 100, definition2)
    }

    @Test
    fun aRegistryThatCannotBeReachedIsNotAskedForTheNextWindowButAFailedDownloadIsNoReasonToStop() {
        registry.error = "timeout"
        val phone = Phone()
        phone.closeWindowAt(CLOSING)
        phone.closeWindowAt(PERIOD_3.first + 60)
        assertEquals(listOf(CLOSING, CLOSING), registry.asked)

        registry.asked.clear()
        registry.error = "definition_http_error"
        phone.drain.start()
        assertEquals(listOf(CLOSING, PERIOD_3.first + 60), registry.asked)
    }

    // Criterion 4

    @Test
    fun withoutADefinitionTheWindowIsKeptOutOfTheQueueAndSignedOnceThereIsOne() {
        registry.definitions = listOf(definition1)
        val phone = Phone()
        phone.closeWindowAt(CLOSING)
        assertEquals(emptyMap(), observations())
        assertEquals(UnsentWindowSubmissionSummary(), today(), "it must not be counted as waiting to be sent")

        now = CLOSING + HOUR
        phone.drain.start()
        assertEquals(listOf(CLOSING, CLOSING), registry.asked, "nothing else waits, and it must be asked again")
        assertNull(closedWindow().finalReason)

        registry.definitions = listOf(definition1, definition2)
        now = CLOSING + 2 * HOUR
        phone.drain.start()
        waitUntil { today() == UnsentWindowSubmissionSummary(accepted = 1) }
        assertSigned(window(1), CLOSING, definition2)
    }

    @Test
    fun aWindowWithoutADefinitionIsAskedForEveryTenMinutesThenEveryHourAndAtOnceByANewProcess() {
        registry.definitions = listOf(definition1)
        val phone = Phone()
        phone.closeWindowAt(CLOSING)
        // Seconds after the closing, and how often the window was asked for by then.
        listOf(
            0L to 1, 599L to 1, 600L to 2, 600L to 2,
            3_000L to 3, 3_599L to 3, 3_600L to 3, 6_599L to 3, 6_600L to 4,
        ).forEach { (seconds, questions) ->
            now = CLOSING + seconds
            phone.drain.start()
            assertEquals(questions, registry.asked.size, "$seconds seconds after the closing")
        }

        Phone().recover()
        assertEquals(List(5) { CLOSING }, registry.asked, "a new process")
    }

    @Test
    fun aFailedQuestionDoesNotEndTheLimitOfAWindowWithoutADefinition() {
        registry.definitions = listOf(definition1)
        val phone = Phone()
        phone.closeWindowAt(CLOSING)
        assertEquals(1, registry.asked.size)

        registry.error = "timeout"
        listOf(600L to 2, 630L to 2, 1_200L to 3).forEach { (seconds, questions) ->
            now = CLOSING + seconds
            phone.drain.start()
            assertEquals(questions, registry.asked.size, "$seconds seconds after the closing")
        }
    }

    @Test
    fun aWindowThatClosesShortlyAfterAnotherIsAskedForInTheSamePass() {
        registry.definitions = listOf(definition1)
        registry.holdsAnswers = true
        val phone = Phone()
        phone.closeWindowAt(CLOSING)
        phone.closeWindowAt(CLOSING + 100)
        assertEquals(listOf(CLOSING), registry.asked)
        registry.releaseAnswers()
        assertEquals(listOf(CLOSING, CLOSING + 100), registry.asked, "the pass must look for new windows before it ends")

        registry.definitions = listOf(definition1, definition2)
        phone.closeWindowAt(CLOSING + 200)

        assertEquals(listOf(CLOSING, CLOSING + 100, CLOSING + 200), registry.asked, "only the new window is asked for")
        assertEquals(emptyList(), waiting(), "its answer must sign the others without a question")
        assertSigned(window(1), CLOSING, definition2)
        assertSigned(window(2), CLOSING + 100, definition2)
    }

    @Test
    fun noDefinitionIsFinalMoreThan24HoursAfterTheClosingAndTheNextWindowIsSent() {
        thirdPeriod = CLOSING + DAY..CLOSING + DAY + 899
        registry.definitions = listOf(definition1, definition3)
        val phone = Phone()
        phone.closeWindowAt(CLOSING)
        now = CLOSING + DAY
        phone.drain.start()
        assertNull(closedWindow().finalReason, "24 hours are not more than 24 hours")
        now = CLOSING + DAY + 1
        // Within the hour of the last answer, so only a new process asks.
        Phone().recover()
        assertEquals("no_definition", closedWindow().finalReason)
        assertEquals(3, registry.asked.size)

        registry.definitions += definition2
        phone.drain.start()
        val relaunched = Phone()
        relaunched.recover()
        assertEquals(3, registry.asked.size, "a final window must not be asked for again")
        assertEquals(emptyMap(), observations())

        joined = join(definition3)
        relaunched.closeWindowAt(CLOSING + DAY + 100)
        waitUntil { today() == UnsentWindowSubmissionSummary(accepted = 1) }
        assertSigned(window(2), CLOSING + DAY + 100, definition3)
        assertEquals("no_definition", closedWindow().finalReason, "the final window must be kept")
    }

    @Test
    fun anAnswerCountsForTheTimeItArrivedAndNotForTheTimeItWasWorkedOn() {
        registry.definitions = listOf(definition1)
        registry.holdsAnswers = true
        Phone().closeWindowAt(CLOSING)

        holdsTasks = true
        now = CLOSING + DAY
        registry.releaseAnswers()
        now = CLOSING + DAY + 1
        runHeldTasks()

        assertEquals(listOf(CLOSING), registry.asked)
        assertNull(closedWindow().finalReason, "the answer arrived 24 hours after the closing, not later")
    }

    @Test
    fun aRegistryThatCannotBeReadIsNoAnswerAlsoAfter24Hours() {
        registry.error = "timeout"
        val phone = Phone()
        phone.closeWindowAt(CLOSING)
        now = CLOSING + 3 * DAY
        listOf("timeout", "definition_http_error", "a_code_of_tomorrow").forEach {
            registry.error = it
            phone.drain.start()
            assertNull(closedWindow().finalReason, it)
        }

        registry.error = null
        phone.drain.start()
        assertSigned(window(1), CLOSING, definition2)
    }

    // Criterion 5

    /** An earlier version signed with the definition of the join also after its period, and stored no period. */
    @Test
    fun anObservationOfAnEarlierVersionKeepsItsBytesAndIsNotSentToTheOperatorOfAnotherDefinition() {
        registry.error = "timeout"
        joined = join(definition1).copy(definitionPeriod = PERIOD_1.first..PERIOD_3.last, submissionConfiguration = null)
        val earlier = Phone()
        earlier.closeWindowAt(CLOSING)
        earlier.drain.close()
        assertEquals(DIGEST_1, observation(window(1)).eventDefinitionDigestHex)
        val record = assertNotNull(record(window(1)))
        SubmissionRecordStore(recordFile).replaceBeforeSigning(
            record.copy(eventDefinitionDigestHex = null, validFrom = null, validUntil = null),
        )
        val file = observationFiles().single()
        val bytes = file.readBytes()

        joined = join(definition2)
        registry.error = null
        now = CLOSING + 60
        Phone().recover()

        assertEquals(listOf(CLOSING, CLOSING), registry.operatorAsked)
        assertEquals("invalid_configuration", record(window(1))?.terminalErrorCode)
        assertEquals(UnsentWindowSubmissionSummary(stopped = 1), today())
        assertEquals(listOf(file), observationFiles())
        assertContentEquals(bytes, file.readBytes())
        assertEquals(1, signer.signatureCount)
        assertEquals(listOf(0, 0), listOf(server1.postCount, server2.postCount))
    }

    // A crash or a failed write between two steps

    @Test
    fun aFailedRecordWriteLeavesTheWindowUnsignedUntilTheNextStart() =
        aLateSignatureSurvives(recordWrites, observationIsStored = false, signatures = 0 to 1)

    @Test
    fun aFailedObservationWriteLeavesTheWindowUnsignedUntilTheNextStart() =
        aLateSignatureSurvives(observationWrites, observationIsStored = false, signatures = 1 to 2)

    @Test
    fun aFailedLedgerWriteLeavesTheWindowSignedUntilTheNextStart() =
        aLateSignatureSurvives(ledgerWrites, observationIsStored = true, signatures = 1 to 1)

    @Test
    fun aFailedLedgerWriteIsMadeUpForInTheSameProcess() =
        aLateSignatureSurvives(ledgerWrites, observationIsStored = true, signatures = 1 to 1, restarts = false)

    /** [signatures] counts them after the failed write and at the end. One that was never stored is made again. */
    private fun aLateSignatureSurvives(
        writes: FaultyWrites,
        observationIsStored: Boolean,
        signatures: Pair<Int, Int>,
        restarts: Boolean = true,
    ) {
        registry.error = "timeout"
        val phone = Phone()
        phone.closeWindowAt(CLOSING)
        registry.error = null
        writes.failNext = true
        phone.drain.start()
        assertFalse(writes.failNext, "the write must have failed")
        assertEquals(signatures.first, signer.signatureCount)
        assertEquals(if (observationIsStored) setOf(window(1)) else emptySet(), observations().keys)
        assertEquals(listOf(window(1)), waiting(), "the stored window goes last")
        assertEquals(UnsentWindowSubmissionSummary(), today())

        now = PERIOD_3.first + 10
        if (restarts) {
            phone.drain.close()
            Phone().recover()
        } else {
            phone.drain.start()
        }

        waitUntil { today() == UnsentWindowSubmissionSummary(accepted = 1) }
        assertSigned(window(1), CLOSING, definition2)
        assertEquals(1, observationFiles().size)
        assertEquals(emptyList(), waiting())
        assertEquals(1, server2.postCount)
        assertEquals(signatures.second, signer.signatureCount)
    }

    @Test
    fun aStoredWindowThatCannotBeDeletedIsSentOnceAndDoesNotStopTheRecoveryOfTheNextOne() {
        registry.error = "timeout"
        val phone = Phone()
        phone.closeWindowAt(CLOSING)
        registry.error = null
        assertTrue(closedWindowFolder.setWritable(false))
        try {
            phone.drain.start()
            waitUntil { today() == UnsentWindowSubmissionSummary(accepted = 1) }
            assertEquals(listOf(window(1)), waiting(), "the deletion must have failed")
            phone.drain.start()

            // The process ends with the next window open.
            now = CLOSING + 300
            phone.detect()
            phone.drain.close()
            now = CLOSING + 360
            Phone().recover()

            waitUntil { today() == UnsentWindowSubmissionSummary(accepted = 2) }
            assertSigned(window(1), CLOSING, definition2)
            assertSigned(window(2), CLOSING + 360, definition2)
            assertEquals(2, signer.signatureCount)
            assertEquals(2, server2.postCount)
        } finally {
            closedWindowFolder.setWritable(true)
        }
    }

    @Test
    fun aCrashBeforeTheDraftIsDroppedLeavesOneWindowWithItsClosingTime() {
        registry.error = "timeout"
        val phone = Phone()
        now = CLOSING - 20
        phone.detect()
        now = CLOSING
        draftWrites.failNext = true
        assertTrue(phone.accumulator.close())
        assertTrue(draftFile.exists())
        phone.drain.close()

        now = PERIOD_3.first + 10
        registry.error = null
        Phone().recover()

        assertFalse(draftFile.exists())
        assertSigned(window(1), CLOSING, definition2)
        assertEquals(1, observationFiles().size)
        assertEquals(1, signer.signatureCount)
    }

    /** beid#1164: until then, a power loss could take the stored window back. */
    @Test
    fun theDraftOfAStoredWindowIsDroppedOnlyAfterItsFolderIsWritten() {
        registry.error = "timeout"
        val phone = Phone()
        withFolderSync({ if (it == closedWindowFolder) throw IOException("folder not written") }) {
            phone.closeWindowAt(CLOSING)
            assertEquals(listOf(window(1)), waiting(), "the renamed file stays")
            phone.drain.close()

            assertFailsWith<IOException> { Phone().recover() }
            assertTrue(draftFile.exists())
        }

        Phone().recover()

        assertFalse(draftFile.exists())
        assertEquals(CLOSING, closedWindow().observedAtEpochSeconds)
    }

    @Test
    fun aClosedWindowThatCannotBeStoredGetsTheTimeOfTheNextStart() {
        registry.error = "timeout"
        closedWindowFolder.writeText("a file where a folder is needed")
        val phone = Phone()
        phone.closeWindowAt(CLOSING)
        assertTrue(draftFile.exists())
        assertEquals(emptyMap(), observations())
        assertTrue(closedWindowFolder.delete())
        phone.drain.close()

        registry.error = null
        now = CLOSING + 60
        Phone().recover()

        assertSigned(window(1), CLOSING + 60, definition2)
        assertFalse(draftFile.exists())
        assertEquals(1, signer.signatureCount)
    }

    /** There is one draft. Without a start in between, the next window replaces the one given up (beid#1114). */
    @Test
    fun aClosedWindowThatCannotBeStoredIsGivenUpAndTheNextOneIsNotAffected() {
        closedWindowFolder.writeText("a file where a folder is needed")
        val phone = Phone()
        phone.closeWindowAt(CLOSING)
        assertTrue(closedWindowFolder.delete())

        phone.closeWindowAt(CLOSING + 300)

        waitUntil { today() == UnsentWindowSubmissionSummary(accepted = 1) }
        assertSigned(window(2), CLOSING + 300, definition2)
        assertEquals(setOf(window(2)), observations().keys)
        assertEquals(emptyList(), waiting())
        assertFalse(draftFile.exists())
        assertEquals(1, signer.signatureCount)
    }

    /** Signed at the closing, it would be sent with the address of the definition it was opened with. */
    @Test
    fun aRecordThatCannotBeReplacedAtTheClosingDelaysTheSignature() {
        val phone = Phone()
        phone.closeWindowAt(CLOSING)
        assertSigned(window(1), CLOSING, definition2)
        // Its acceptance also writes the records, so the failure below must come after it.
        waitUntil { today() == UnsentWindowSubmissionSummary(accepted = 1) }
        // Opened in the period of the join again, because the clock was set back.
        now = PERIOD_1.first + 60
        phone.detect()
        now = CLOSING + 60
        registry.asked.clear()
        recordWrites.failNext = true
        assertTrue(phone.accumulator.close())

        assertFalse(recordWrites.failNext, "the write must have failed")
        assertEquals(emptyList(), registry.asked)
        assertSigned(window(2), CLOSING + 60, definition2)
        assertEquals(emptyList(), waiting())
        assertEquals(2, signer.signatureCount)
    }

    @Test
    fun aSignatureDeferredAcrossARestartKeepsTheFirstClosingTimeAndOperatorOffline() {
        val closing = PERIOD_1.first + 300
        val nextPeer = "0144444444444444444444444444444444"
        registry.error = "timeout"
        val phone = Phone()
        now = closing - 20
        phone.detect()
        signer.canSign = false
        now = closing
        phone.accumulator.observe(now / 300, nextPeer, REPORTER, recording = true)
        assertEquals(window(2), WindowObservationDraftStore(draftFile).load()?.windowId)
        assertEquals(window(1), closedWindow().draft.windowId)
        assertEquals(closing, closedWindow().observedAtEpochSeconds)
        phone.drain.close()

        val recovery = closing + 60
        now = recovery
        val restarted = Phone()
        restarted.recover()
        assertTrue(observations().isEmpty())
        assertEquals(listOf(window(1), window(2)), waiting())

        now = PERIOD_2.first
        signer.canSign = true
        restarted.drain.start()
        restarted.drain.start()
        assertSigned(window(1), closing, definition1)
        assertSigned(window(2), recovery, definition1)
        val (first, second) = observationFiles().map { it.readBytes().toLowercaseHex() }
        assertTrue(PEER in first && nextPeer !in first)
        assertTrue(nextPeer in second && PEER !in second)
        assertEquals(2, signer.signatureCount)
        assertTrue(waiting().isEmpty())
        assertTrue(registry.asked.isEmpty())
    }

    @Test
    fun aWindowWhoseSigningKeyHasChangedIsNeverSigned() {
        registry.error = "timeout"
        val phone = Phone()
        phone.closeWindowAt(CLOSING)
        signer.key = 2
        registry.error = null

        repeat(2) { phone.drain.start() }

        assertEquals("signing_key_changed", closedWindow().finalReason)
        assertEquals(listOf(CLOSING, CLOSING), registry.asked)
        assertEquals(0, signer.signatureCount)
        assertEquals(emptyMap(), observations())
    }

    @Test
    fun aSigningKeyThatCannotBeReadNowIsTriedAgain() {
        registry.error = "timeout"
        val phone = Phone()
        phone.closeWindowAt(CLOSING)
        signer.readable = false
        registry.error = null
        phone.drain.start()
        assertNull(closedWindow().finalReason)

        signer.readable = true
        phone.drain.start()

        assertSigned(window(1), CLOSING, definition2)
        assertEquals(listOf(CLOSING, CLOSING), registry.asked, "the definition was known already")
    }

    @Test
    fun theProcessWideRuntimeAsksTheRegistryOfTheJoinForTheClosingTime() {
        val asked = CopyOnWriteArrayList<Pair<String, Long>>()
        val joinRegistry = object : EventJoinRegistry {
            override fun resolveEventId(code: String, completion: (String?, String?) -> Unit) =
                error("a closed window already has its event ID")

            override fun resolveEventDefinition(
                eventIdHex: String,
                useTimeEpochSeconds: Long,
                completion: (EventDefinitionResolution?, String?) -> Unit,
            ) {
                asked += eventIdHex to useTimeEpochSeconds
                completion(null, "timeout")
            }
        }
        val runtime = WindowObservationRuntimeOwner()
            .acquire(directory, signer, { now.toDouble() }, eventJoinRegistry = joinRegistry)
        try {
            runtime.updateContext(joined)
            now = CLOSING - 20
            runtime.accumulator.observe(now / 300, PEER, REPORTER, recording = true)
            now = CLOSING
            assertTrue(runtime.accumulator.close())

            waitUntil { asked == listOf(EVENT_ID to CLOSING) }
            assertEquals(1, waiting().size)
        } finally {
            runtime.submissionDrain.close()
        }
    }

    /** One process: new objects over the same files. */
    private inner class Phone(closesByTimer: Boolean = false) {
        private val records = SubmissionRecordStore(recordFile).also { it.serialization = recordWrites }
        val accumulator: WindowObservationAccumulator = WindowObservationAccumulator(
            context = { joined },
            cryptography = signer,
            ledgerStore = UnsentWindowLedgerStore(UnsentWindowLedgerStore.defaultFile(directory))
                .also { it.serialization = ledgerWrites },
            draftStore = WindowObservationDraftStore(draftFile).also { it.serialization = draftWrites },
            observationDirectory = directory.resolve("observations"),
            nowEpochSeconds = { now + 0.75 },
            artifactSerialization = observationWrites,
            submissionRecordStore = records,
            newWindowId = { UUID.fromString(window(++openedWindows)) },
            ledgerInstanceId = { "000102030405060708090a0b0c0d0e0f" },
            onSubmissionEmitted = { submission, origin -> receive(submission, origin) },
            onWindowClosed = { start() },
            reportProofLinkStore = null,
            windowCloseScheduler = if (closesByTimer) WindowCloseScheduler(closingTimers::plan) else null,
            asksBeforeSending = true,
        )
        private val requests: WindowDefinitionRequests = WindowDefinitionRequests(
            accumulator = accumulator,
            source = registry,
            executor = Executor { if (holdsTasks) heldTasks.add(it) else it.run() },
            onSigned = { sendNext() },
        )
        val drain: WindowObservationSubmissionDrain = WindowObservationSubmissionDrain(
            accumulator = accumulator,
            submissionRecordStore = records,
            client = createSubmissionClient(),
            nowEpochMilliseconds = { now * 1_000L },
            allowInsecureLoopbackForTests = true,
            configurationResolver = WindowObservationSubmissionDrain.SubmissionConfigurationResolver { _, time, completion ->
                registry.operatorAsked += time
                val (configuration, error) = registry.answerFor(time)
                completion(submissionConfigurationResolutionForRegistryResult(configuration, error))
            },
            retryScheduler = WindowObservationSubmissionDrain.RetryScheduler { delayMillis, task ->
                WindowObservationSubmissionDrain.RetryHandle(retryTimers.plan(delayMillis, task))
            },
            askForDefinitions = { requests.ask() },
            sending = allowedReportSending(),
        )

        private fun receive(
            submission: UnsentWindowSubmission,
            origin: SubmissionEmissionOrigin,
        ) = drain.receiveEmittedSubmission(submission, origin)

        private fun start() = drain.start()

        private fun sendNext() = drain.drain()

        fun recover() {
            accumulator.recoverAfterRelaunch()
            drain.resumeAfterRestore()
        }

        fun detect() = accumulator.observe(now / 300, PEER, REPORTER, recording = true)

        /** Senses one person 20 seconds before [closing] and ends the recording at [closing]. */
        fun closeWindowAt(closing: Long) {
            now = closing - 20
            detect()
            now = closing
            check(accumulator.close())
        }
    }

    private inner class Registry : WindowDefinitionRequests.DefinitionSource {
        @Volatile
        var error: String? = null

        /** Questions for these times get no answer. */
        var unanswered: LongRange? = null
        var definitions: List<SubmissionOperatorConfiguration> = listOf(definition1, definition2, definition3)
        var beforeQuestion: (() -> Unit)? = null
        var holdsAnswers = false
        val asked = CopyOnWriteArrayList<Long>()

        /** The questions of the drain, for the address of a signed window. */
        val operatorAsked = CopyOnWriteArrayList<Long>()
        private val heldAnswers = mutableListOf<() -> Unit>()

        fun answerFor(time: Long): Pair<SubmissionOperatorConfiguration?, String?> {
            error?.let { return null to it }
            if (unanswered?.contains(time) == true) return null to "timeout"
            val definition = definitions.firstOrNull { time in requireNotNull(it.validFrom)..requireNotNull(it.validUntil) }
            return definition to (if (definition == null) "definition_validity_mismatch" else null)
        }

        override fun definitionAt(
            eventIdHex: String,
            observedAtEpochSeconds: Long,
            completion: (configuration: SubmissionOperatorConfiguration?, errorCode: String?) -> Unit,
        ) {
            assertEquals(EVENT_ID, eventIdHex)
            asked += observedAtEpochSeconds
            beforeQuestion?.invoke()
            val answer = {
                val (configuration, code) = answerFor(observedAtEpochSeconds)
                completion(configuration, code)
            }
            if (holdsAnswers) heldAnswers += answer else answer()
        }

        fun releaseAnswers() {
            holdsAnswers = false
            heldAnswers.toList().also { heldAnswers.clear() }.forEach { it() }
        }
    }

    private inner class Timers {
        private inner class Task(val dueAtMillis: Long, val action: () -> Unit)

        private val tasks = mutableListOf<Task>()

        /** How often a timer was set. Setting it is the last step of a drain that starts nothing. */
        @Volatile
        var planned = 0
            private set

        fun plan(delayMillis: Long, action: () -> Unit): () -> Unit {
            val task = Task(now * 1_000L + delayMillis, action)
            synchronized(tasks) {
                tasks.add(task)
                planned++
            }
            return { synchronized(tasks) { tasks.remove(task) } }
        }

        fun runDue() {
            val due = synchronized(tasks) {
                tasks.filter { it.dueAtMillis <= now * 1_000L }.also { tasks.removeAll(it) }
            }
            due.forEach { it.action() }
        }
    }

    private fun runHeldTasks() {
        holdsTasks = false
        heldTasks.toList().also { heldTasks.clear() }.forEach { it.run() }
    }

    private fun moveTo(time: Long) {
        now = time
        closingTimers.runDue()
        retryTimers.runDue()
    }

    private fun assertSigned(windowId: String, observedAt: Long, definition: SubmissionOperatorConfiguration) {
        val observation = observation(windowId)
        assertEquals(observedAt, observation.observedAtEpochSeconds, "the closing time must be signed")
        val digest = requireNotNull(definition.eventDefinitionDigest).toByteArray().toLowercaseHex()
        assertEquals(digest, observation.eventDefinitionDigestHex)
        val record = assertNotNull(record(windowId))
        assertEquals(digest, record.eventDefinitionDigestHex)
        assertEquals(definition.submissionEndpoint, record.submissionEndpoint)
        assertEquals(definition.receiptPublicKey.toByteArray().toLowercaseHex(), record.receiptPublicKeyHex)
        assertEquals(definition.validFrom to definition.validUntil, record.validFrom to record.validUntil)
    }

    private fun observationFiles(): List<File> =
        directory.resolve("observations").listFiles().orEmpty().sortedBy { it.name }

    private fun observations(): Map<String, StoredObservationDefinition> = observationFiles().associate {
        val stored = assertNotNull(restoreStoredObservation(it.readBytes().toLowercaseHex()))
        it.name.substringBefore("--") to assertNotNull(storedObservationDefinition(stored))
    }

    private fun observation(windowId: String): StoredObservationDefinition = observations().getValue(windowId)

    private fun closedWindows(): List<ClosedUnsignedWindow> = ClosedUnsignedWindowStore(closedWindowFolder).loadAll()

    private fun closedWindow(): ClosedUnsignedWindow = closedWindows().single()

    private fun waiting(): List<String> = closedWindows().map { it.draft.windowId }

    private fun record(windowId: String) = SubmissionRecordStore(recordFile).recordFor(windowId)

    private fun accepted(windowId: String): Boolean = record(windowId)?.acceptanceReceiptHex != null

    /** What the Today summary shows, read as the screen reads it. */
    private fun today(): UnsentWindowSubmissionSummary? = readTodaySubmissionStatus(directory)

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "condition not met in time" }
            Thread.sleep(10)
        }
    }

    private class FaultyWrites : StoreWriteSerialization {
        @Volatile
        var failNext = false

        override fun <T> serialized(action: () -> T): T {
            if (failNext) {
                failNext = false
                throw IOException("no space left on device")
            }
            return action()
        }
    }

    private class Signer : FakeSensingCryptography() {
        var key = 1
        var readable = true
        var canSign = true
        var signatureCount = 0

        override fun eventSigningPublicKey(eventCode: String): ByteArray {
            check(readable) { "event signing key is unavailable" }
            return (if (key == 1) KEY_1 else KEY_2).hexToByteArray()
        }

        override fun signWindowReport(eventCode: String, bytes: ByteArray): SensingRecoverableSignature {
            check(canSign) { "signing temporarily unavailable" }
            signatureCount++
            val (r, s) = TestSecp256k1.sign(MessageDigest.getInstance("SHA-256").digest(bytes), key)
            return SensingRecoverableSignature(r, s, 0)
        }
    }

    private companion object {
        val PERIOD_1 = 1_800_000_000L..1_800_000_899L
        val PERIOD_2 = 1_800_000_900L..1_800_001_799L
        val PERIOD_3 = 1_800_001_800L..1_800_002_699L

        /** In the second period, after a join in the first. */
        val CLOSING = PERIOD_2.first + 400
        const val DAY = 86_400L
        const val HOUR = 3_600L
        val EVENT_ID = "21".repeat(32)
        val DIGEST_1 = "a1".repeat(32)
        val DIGEST_2 = "a2".repeat(32)
        val DIGEST_3 = "a3".repeat(32)

        /** The public keys of the private keys 1, 2 and 3. */
        const val KEY_1 = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
        const val KEY_2 = "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5"
        const val KEY_3 = "02f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f9"
        const val REPORTER = "0110101010101010101010101010101010"
        const val PEER = "0133333333333333333333333333333333"

        fun window(number: Int): String = "%08d-2233-4455-6677-8899aabbccdd".format(number)

        /** The client refuses a receipt outside the period, so the server's clock stands in its own period. */
        fun server(receiptKey: String, receiptPrivateScalar: Int, clock: () -> Long) = StubOperatorServer(
            operatorIdHex = testAcceptanceOperatorIdHex(receiptKey),
            eventIdHex = EVENT_ID,
            receiptPublicKeyHex = receiptKey,
            receiptPrivateScalar = receiptPrivateScalar,
            nowEpochSeconds = clock,
            mergeWithinSeconds = 60L,
        )

        fun definition(endpoint: String, receiptKey: String, digest: String, period: LongRange): SubmissionOperatorConfiguration =
            requireNotNull(
                createSubmissionOperatorConfiguration(
                    endpoint = endpoint,
                    receiptPublicKeyHex = receiptKey,
                    eventIdHex = EVENT_ID,
                    eventDefinitionDigestHex = digest,
                    validFrom = period.first,
                    validUntil = period.last,
                    allowInsecureLoopbackForTests = true,
                ),
            )

        fun join(definition: SubmissionOperatorConfiguration) = WindowObservationContext(
            eventCode = "event",
            eventIdHex = EVENT_ID,
            eventDefinitionDigestHex = requireNotNull(definition.eventDefinitionDigest).toByteArray().toLowercaseHex(),
            definitionPeriod = requireNotNull(definition.validFrom)..requireNotNull(definition.validUntil),
            participantCommitmentHex = "ab".repeat(32),
            submissionConfiguration = definition,
        )
    }
}
