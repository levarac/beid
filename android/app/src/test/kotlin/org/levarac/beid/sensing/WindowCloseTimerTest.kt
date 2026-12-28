package org.levarac.beid.sensing

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.levarac.beid.persistence.StoreWriteSerialization
import org.levarac.beid.persistence.SubmissionRecordStore
import org.levarac.beid.persistence.UnsentWindowLedgerStore
import org.levarac.beid.persistence.WindowObservationDraftStore
import org.levarac.parallax.submission.createSubmissionClient
import org.levarac.parallax.submission.createSubmissionOperatorConfiguration

/**
 * beid#1121: a window closes 30 seconds after its five minutes, also when
 * nothing more is sensed.
 *
 * Every test starts at [WINDOW_START], the "18:00" of the issue, so the first
 * window ends 300 seconds later and closes after 330.
 */
class WindowCloseTimerTest {
    private val directory: File = Files.createTempDirectory("window-close-timer").toFile()
    private val draftFile = directory.resolve("draft.snapshot")
    private val submissionRecordFile = directory.resolve("submission-records.json")
    private val submissionRecordWrites = FaultyWrites()
    private val submissionRecordStore = SubmissionRecordStore(submissionRecordFile).also {
        it.serialization = submissionRecordWrites
    }
    private val time = FakeTime()
    private val signer = Signer()
    private var joinContext: WindowObservationContext? = CONTEXT
    private var drainTriggers = 0

    /** The issue's example. Its event ends at 18:30, and the app stays open without sensing anyone. */
    @Test
    fun aWindowClosesShortlyAfterItsEndWithoutAnotherDetectionAndIsSent() {
        val server = StubOperatorServer(
            operatorIdHex = testAcceptanceOperatorIdHex(RECEIPT_PUBLIC_KEY),
            eventIdHex = EVENT_ID,
            receiptPublicKeyHex = RECEIPT_PUBLIC_KEY,
            receiptPrivateScalar = 2,
            nowEpochSeconds = { FIRST_CLOSING },
            // The client refuses a receipt that reaches beyond the event.
            mergeWithinSeconds = 600L,
        )
        val endpoint = server.start()
        try {
            joinContext = CONTEXT.copy(
                definitionPeriod = EVENT_START..EVENT_END,
                submissionConfiguration = requireNotNull(
                    createSubmissionOperatorConfiguration(
                        endpoint = endpoint,
                        receiptPublicKeyHex = RECEIPT_PUBLIC_KEY,
                        eventIdHex = EVENT_ID,
                        eventDefinitionDigestHex = DEFINITION_DIGEST,
                        validFrom = EVENT_START,
                        validUntil = EVENT_END,
                        allowInsecureLoopbackForTests = true,
                    ),
                ),
            )
            lateinit var drain: WindowObservationSubmissionDrain
            val accumulator = accumulator(onWindowClosed = { drain.drain() })
            drain = WindowObservationSubmissionDrain(
                accumulator = accumulator,
                submissionRecordStore = submissionRecordStore,
                client = createSubmissionClient(),
                nowEpochMilliseconds = { time.wallMillis },
                allowInsecureLoopbackForTests = true,
                sending = allowedReportSending(),
            )

            time.advance(60)
            accumulator.detect(FIRST_ENIN, PEER_ONE)
            time.advance(269)
            assertEquals(emptyList(), savedWindows(), "18:05:29 is too early")
            time.advance(1)

            assertEquals(listOf(FIRST_WINDOW), savedWindows())
            waitUntil { server.postCount == 1 }
            val sent = server.postBodies.single()
            assertContentEquals(observations().single().readBytes(), sent)
            assertTrue(closedAt(FIRST_CLOSING) in sent.toLowercaseHex(), "the closing time must be 18:05:30")
            assertTrue(DEFINITION_DIGEST in sent.toLowercaseHex(), "the window must name the definition of the join")
            waitUntil {
                SubmissionRecordStore(submissionRecordFile).recordFor(FIRST_WINDOW)?.acceptanceReceiptHex != null
            }
            val record = assertNotNull(SubmissionRecordStore(submissionRecordFile).recordFor(FIRST_WINDOW))
            assertEquals(DEFINITION_DIGEST, record.eventDefinitionDigestHex)
            val validity = assertNotNull(record.validFrom)..assertNotNull(record.validUntil)
            assertEquals(EVENT_START..EVENT_END, validity)
            assertTrue(FIRST_CLOSING in validity, "the definition must be valid at the closing time")
        } finally {
            server.stop()
        }
    }

    @Test
    fun aWindowWithoutThisPhonesOwnIdIsLeftForALaterDetectionAndThenCloses() {
        val accumulator = accumulator()
        time.advance(60)
        accumulator.observe(FIRST_ENIN, PEER_ONE, reporterRpid = null, recording = true)
        assertEquals(1, time.pendingCount)

        time.advance(340)
        assertEquals(0, time.pendingCount, "the timer must have run")
        assertEquals(emptyList(), signer.signed)
        assertEquals(emptyList(), savedWindows())
        assertFalse(draftFile.exists())
        assertEquals(0, drainTriggers)

        accumulator.detect(FIRST_ENIN, PEER_TWO)
        assertTrue(draftFile.exists(), "the late detection must have opened the window")
        time.advance(29)
        assertEquals(emptyList(), savedWindows())
        time.advance(1)

        assertEquals(listOf(FIRST_WINDOW), savedWindows())
        val signed = signer.signed.single()
        assertTrue(PEER_ONE in signed && PEER_TWO in signed, "nothing sensed before the timer may be dropped")
        assertEquals(1, drainTriggers)
    }

    /** The shared rule, as on iOS: exactly at the closing time is too late for it. */
    @Test
    fun anOwnIdThatArrivesExactlyAtTheClosingTimeMovesTheClosingByThirtySeconds() {
        val accumulator = accumulator()
        time.advance(60)
        accumulator.observe(FIRST_ENIN, PEER_ONE, reporterRpid = null, recording = true)
        time.advance(270)
        accumulator.detect(FIRST_ENIN, PEER_TWO)

        time.advance(29)
        assertEquals(emptyList(), savedWindows())
        time.advance(1)

        assertEquals(listOf(FIRST_WINDOW), savedWindows())
        assertTrue(closedAt(WINDOW_START + 360L) in signer.signed.single())
    }

    @Test
    fun aWindowThatBecameReadyWithoutAnotherDetectionIsClosed() {
        joinContext = null
        val accumulator = accumulator()
        time.advance(60)
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        joinContext = CONTEXT
        assertEquals(1, time.pendingCount)

        time.advance(270)

        assertEquals(listOf(FIRST_WINDOW), savedWindows())
        assertEquals(0, time.pendingCount)
    }

    @Test
    fun theTimerOfAWindowTheNextOneReplacedDoesNothing() {
        val accumulator = accumulator()
        time.advance(60)
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        time.advance(250)
        val replaced = time.tasks.last()
        assertTrue(replaced.pending)
        accumulator.detect(NEXT_ENIN, PEER_TWO)
        assertFalse(replaced.pending)
        assertEquals(listOf(FIRST_WINDOW), savedWindows())
        assertEquals(1, time.pendingCount)

        replaced.action()
        time.advance(319)
        assertEquals(listOf(FIRST_WINDOW), savedWindows(), "the next window closes at its own time")
        time.advance(1)

        assertEquals(listOf(FIRST_WINDOW, NEXT_WINDOW), savedWindows())
        assertEquals(2, signer.signed.size)
        assertEquals(2, drainTriggers)
    }

    @Test
    fun aClockSetBackBeforeTheTimerRunsMovesTheClosing() {
        val accumulator = accumulator()
        time.advance(60)
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        time.wallMillis -= 100_000

        time.advance(270)
        assertEquals(emptyList(), savedWindows(), "the clock shows a time before the end of the window")
        time.advance(99)
        assertEquals(emptyList(), savedWindows())
        time.advance(1)

        assertEquals(listOf(FIRST_WINDOW), savedWindows())
        assertTrue(closedAt(FIRST_CLOSING) in signer.signed.single())
    }

    /** A sleeping phone looks the same to the timer: the clock went on and the wait did not. */
    @Test
    fun aClockSetForwardPastTheClosingTimeClosesTheWindowWithinThirtySeconds() {
        val accumulator = accumulator()
        time.advance(60)
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        time.wallMillis += 300_000

        time.advance(29)
        assertEquals(emptyList(), savedWindows())
        time.advance(1)

        assertEquals(listOf(FIRST_WINDOW), savedWindows())
        assertTrue(closedAt(WINDOW_START + 390L) in signer.signed.single(), "the closing time must be the actual one")
        assertEquals(1, drainTriggers)
    }

    /** The second window here has the ENIN of the first, so only the timer itself tells them apart. */
    @Test
    fun closingTheSessionCancelsTheTimer() {
        val accumulator = accumulator()
        time.advance(60)
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        val cancelled = time.tasks.single()
        assertTrue(cancelled.pending)
        assertTrue(accumulator.close())
        assertEquals(0, time.pendingCount)

        time.advance(10)
        accumulator.detect(FIRST_ENIN, PEER_TWO)
        cancelled.action()
        assertEquals(1, time.pendingCount, "the cancelled timer must not start another one")
        time.advance(259)
        assertEquals(listOf(FIRST_WINDOW), savedWindows())
        time.advance(1)

        assertEquals(listOf(FIRST_WINDOW, NEXT_WINDOW), savedWindows())
    }

    @Test
    fun aGivenUpWindowIsNotTouchedByTheTimer() {
        val accumulator = accumulator()
        time.advance(60)
        submissionRecordWrites.failNext = true
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        val draft = draftFile.readBytes()
        assertEquals(1, time.pendingCount)

        time.advance(300)
        assertEquals(0, time.pendingCount, "the timer must have run")
        accumulator.detect(FIRST_ENIN, PEER_TWO)
        assertContentEquals(draft, draftFile.readBytes(), "the window must still be given up, with its draft kept")
        assertEquals(emptyList(), signer.signed)

        accumulator.detect(NEXT_ENIN, PEER_TWO)
        time.advance(270)

        assertEquals(listOf(NEXT_WINDOW), savedWindows())
        assertFalse(PEER_ONE in signer.signed.single(), "the next window must start without the given-up one's people")
    }

    private fun WindowObservationAccumulator.detect(enin: Long, peer: String) =
        observe(enin, peer, REPORTER, recording = true)

    private fun accumulator(onWindowClosed: () -> Unit = { drainTriggers++ }): WindowObservationAccumulator {
        val ids = ArrayDeque(listOf(FIRST_WINDOW, NEXT_WINDOW))
        return WindowObservationAccumulator(
            context = { joinContext },
            cryptography = signer,
            ledgerStore = UnsentWindowLedgerStore(directory.resolve("ledger.snapshot")),
            draftStore = WindowObservationDraftStore(draftFile),
            observationDirectory = directory.resolve("observations"),
            nowEpochSeconds = { time.wallMillis / 1_000.0 },
            submissionRecordStore = submissionRecordStore,
            newWindowId = { UUID.fromString(ids.removeFirst()) },
            ledgerInstanceId = { "000102030405060708090a0b0c0d0e0f" },
            onWindowClosed = onWindowClosed,
            reportProofLinkStore = null,
            windowCloseScheduler = time,
            asksBeforeSending = true,
        )
    }

    private fun observations(): List<File> =
        directory.resolve("observations").listFiles().orEmpty().sortedBy { it.name }

    private fun savedWindows(): List<String> = observations().map { it.name.substringBefore("--") }

    /** The closing time as the signed observation contains it. */
    private fun closedAt(epochSeconds: Long): String = TestCanonicalCbor.uint(epochSeconds).toLowercaseHex()

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "condition not met in time" }
            Thread.sleep(10)
        }
    }

    /** Runs due tasks as time passes. Setting [wallMillis] changes the clock without letting time pass. */
    private class FakeTime : WindowCloseScheduler {
        class Task(val dueAtMillis: Long, val action: () -> Unit) {
            var pending = true
        }

        var wallMillis = WINDOW_START * 1_000L
        val tasks = mutableListOf<Task>()
        val pendingCount get() = tasks.count { it.pending }
        private var elapsedMillis = 0L

        override fun schedule(delayMillis: Long, task: () -> Unit): () -> Unit {
            val scheduled = Task(elapsedMillis + delayMillis, task)
            tasks += scheduled
            return { scheduled.pending = false }
        }

        fun advance(seconds: Long) {
            val end = elapsedMillis + seconds * 1_000L
            while (true) {
                val next = tasks.filter { it.pending && it.dueAtMillis <= end }.minByOrNull { it.dueAtMillis } ?: break
                moveTo(next.dueAtMillis)
                next.pending = false
                next.action()
            }
            moveTo(end)
        }

        private fun moveTo(millis: Long) {
            wallMillis += millis - elapsedMillis
            elapsedMillis = millis
        }
    }

    private class FaultyWrites : StoreWriteSerialization {
        var failNext = false

        override fun <T> serialized(action: () -> T): T {
            if (failNext) {
                failNext = false
                throw IOException("no space left on device")
            }
            return action()
        }
    }

    private class Signer : FakeSensingCryptography(eventSigningPublicKeyResult = PUBLIC_KEY.hexToByteArray()) {
        val signed = mutableListOf<String>()

        override fun signWindowReport(eventCode: String, bytes: ByteArray): SensingRecoverableSignature {
            signed += bytes.toLowercaseHex()
            val (r, s) = TestSecp256k1.sign(MessageDigest.getInstance("SHA-256").digest(bytes), 1)
            return SensingRecoverableSignature(r, s, 0)
        }
    }

    private companion object {
        const val FIRST_ENIN = 6_000_000L
        const val NEXT_ENIN = 6_000_001L
        const val WINDOW_START = 1_800_000_000L
        const val FIRST_CLOSING = WINDOW_START + 330L

        /** The event of the issue, which ends at 18:30. */
        const val EVENT_START = WINDOW_START - 3_600L
        const val EVENT_END = WINDOW_START + 1_800L
        const val FIRST_WINDOW = "00112233-4455-6677-8899-aabbccddeeff"
        const val NEXT_WINDOW = "11112233-4455-6677-8899-aabbccddeeff"
        val EVENT_ID = "21".repeat(32)
        val DEFINITION_DIGEST = "22".repeat(32)
        val CONTEXT = WindowObservationContext("event", EVENT_ID, DEFINITION_DIGEST, 1_700_000_000L..1_900_000_000L, "ab".repeat(32))

        /** The public keys of the private keys 1 and 2. */
        const val PUBLIC_KEY = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
        const val RECEIPT_PUBLIC_KEY = "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5"
        const val REPORTER = "0110101010101010101010101010101010"
        const val PEER_ONE = "0133333333333333333333333333333333"
        const val PEER_TWO = "0144444444444444444444444444444444"
    }
}
