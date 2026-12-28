package org.levarac.beid.sensing

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.levarac.beid.persistence.UnsentWindowLedgerStore
import org.levarac.beid.persistence.WindowObservationDraftStore

/**
 * beid#1117: a window is signed only under the event signing key that was in
 * use when it was opened, in the same process and after a restart.
 *
 * The phone's device secret, and with it every event key, can be lost and
 * created again while the window's draft is still on disk. The signers here
 * hold one of two real keys and sign with it, so a window signed by the wrong
 * key would be a valid observation that names the wrong observer.
 */
class WindowSigningKeyContinuityTest {
    private val directory: File = Files.createTempDirectory("window-signing-key").toFile()
    private val ledgerFile = directory.resolve("ledger.snapshot")
    private val draftFile = directory.resolve("draft.snapshot")

    @Test
    fun aWindowOpenedUnderAnotherKeyIsNeitherSignedNorSentNorTriedAgain() {
        accumulator(Signer(KEY_ONE)).detect(FIRST_ENIN, PEER_ONE)
        val evidence = draftFile.readText()

        val otherKey = Signer(KEY_TWO)
        val relaunched = accumulator(otherKey)
        relaunched.recoverAfterRelaunch()

        assertEquals(0, otherKey.signatureCount)
        assertEquals(emptyList(), savedWindows())
        assertNull(relaunched.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS), "there must be nothing to send")
        assertFalse(draftFile.exists())
        assertEquals(listOf(evidence), setAsideDrafts(), "the evidence must be kept aside as it was")

        // Even the right key coming back does not bring the window back.
        val firstKey = Signer(KEY_ONE)
        accumulator(firstKey).recoverAfterRelaunch()

        assertEquals(0, firstKey.signatureCount)
        assertEquals(emptyList(), savedWindows())
        assertEquals(listOf(evidence), setAsideDrafts())
    }

    @Test
    fun aDraftFromAnOlderVersionWithoutAKeyIsSetAsideWithoutReadingTheCurrentKey() {
        draftFile.writeText(DRAFT_WITHOUT_A_KEY)
        val signer = Signer(KEY_ONE)

        accumulator(signer).recoverAfterRelaunch()

        assertEquals(0, signer.signatureCount)
        assertEquals(emptyList(), savedWindows())
        assertFalse(draftFile.exists())
        assertEquals(listOf(DRAFT_WITHOUT_A_KEY), setAsideDrafts())
        assertTrue(signer.calls.isEmpty(), "asking for the key can create a device secret, and nothing needs it here")
    }

    @Test
    fun aWindowOpenedUnderTheSameKeyIsSignedOnce() {
        val dying = accumulator(Signer(KEY_ONE))
        dying.detect(FIRST_ENIN, PEER_ONE)
        dying.detect(FIRST_ENIN, PEER_TWO)
        assertEquals(PUBLIC_KEYS.getValue(KEY_ONE), draftKey(), "the draft must name the key")

        val sameKey = Signer(KEY_ONE)
        val relaunched = accumulator(sameKey)
        relaunched.recoverAfterRelaunch()

        assertEquals(1, sameKey.signatureCount)
        assertEquals(listOf(FIRST_WINDOW), savedWindows())
        assertEquals(emptyList(), setAsideDrafts())
        assertFalse(draftFile.exists())
        assertEquals(FIRST_WINDOW, relaunched.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS)?.windowIdAt(0))
    }

    /** Every detection writes the whole draft again. None of them may replace the key. */
    @Test
    fun theDraftKeepsTheKeyOfTheOpeningWhenTheKeyChangesLater() {
        val signer = Signer(KEY_ONE)
        val dying = accumulator(signer)
        dying.detect(FIRST_ENIN, PEER_ONE)
        signer.key = KEY_TWO
        dying.detect(FIRST_ENIN, PEER_TWO)
        assertTrue(PEER_TWO in draftFile.readText(), "the later detection must have written the draft again")
        assertEquals(PUBLIC_KEYS.getValue(KEY_ONE), draftKey())

        val otherKey = Signer(KEY_TWO)
        accumulator(otherKey).recoverAfterRelaunch()

        assertEquals(0, otherKey.signatureCount)
        assertEquals(emptyList(), savedWindows())
    }

    @Test
    fun theLedgerRowOfASetAsideDraftIsDroppedAndTheNextWindowIsSent() {
        accumulator(Signer(KEY_ONE)).detect(FIRST_ENIN, PEER_ONE)
        val firstRow = FIRST_WINDOW.encodeToByteArray().toHex()
        assertTrue(firstRow in ledgerFile.readText(), "the window's row must be open")

        val relaunched = accumulator(Signer(KEY_TWO), NEXT_WINDOW)
        relaunched.recoverAfterRelaunch()
        assertFalse(firstRow in ledgerFile.readText(), "a row with neither draft nor observation must be dropped")
        relaunched.detect(NEXT_ENIN, PEER_TWO)
        assertTrue(relaunched.close())

        assertEquals(listOf(NEXT_WINDOW), savedWindows())
        val submission = assertNotNull(relaunched.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS))
        assertEquals(NEXT_WINDOW, submission.windowIdAt(0))
        relaunched.completeSubmissionAcceptance(submission.submissionKey, NEXT_WINDOW)
        assertNull(relaunched.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS))
    }

    @Test
    fun aWindowIsSignedWithTheKeyOfItsOpeningWhenTheKeyCannotBeReadLater() {
        val signer = Signer(KEY_ONE)
        val accumulator = accumulator(signer)
        accumulator.detect(FIRST_ENIN, PEER_ONE)

        signer.publicKeyReadable = false
        accumulator.detect(FIRST_ENIN, PEER_TWO)
        accumulator.detect(NEXT_ENIN, PEER_ONE)

        assertEquals(listOf(FIRST_WINDOW), savedWindows())
        val saved = observation(FIRST_WINDOW)
        assertTrue(PUBLIC_KEYS.getValue(KEY_ONE) in saved)
        assertTrue(PEER_ONE in saved && PEER_TWO in saved)

        signer.publicKeyReadable = true
        accumulator.detect(NEXT_ENIN, PEER_TWO)
        assertTrue(accumulator.close())
        assertEquals(listOf(FIRST_WINDOW, NEXT_WINDOW), savedWindows(), "the recording must go on")
    }

    @Test
    fun aKeyThatChangesWhileAWindowIsOpenSignsOnlyTheNextWindow() {
        val signer = Signer(KEY_ONE)
        val accumulator = accumulator(signer)
        accumulator.detect(FIRST_ENIN, PEER_ONE)

        signer.key = KEY_TWO
        accumulator.detect(NEXT_ENIN, PEER_TWO)
        assertEquals(1, signer.signatureCount, "the window must have been closed")
        assertTrue(accumulator.closedUnsignedWindowIds().isEmpty(), "a different key cannot sign the old window")
        assertEquals(emptyList(), savedWindows())
        assertNull(accumulator.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS), "there must be nothing to send")
        assertTrue(accumulator.close())

        assertEquals(listOf(NEXT_WINDOW), savedWindows())
        val saved = observation(NEXT_WINDOW)
        assertTrue(PUBLIC_KEYS.getValue(KEY_TWO) in saved)
        assertFalse(PEER_ONE in saved)
        assertEquals(NEXT_WINDOW, accumulator.beginNextSubmissionAttempt(NOW_EPOCH_MILLIS)?.windowIdAt(0))
    }

    @Test
    fun aKeyThatCannotBeReadAtTheOpeningIsReadAgainAtTheNextDetection() {
        val signer = Signer(KEY_ONE)
        val accumulator = accumulator(signer)

        signer.publicKeyReadable = false
        accumulator.detect(FIRST_ENIN, PEER_ONE)
        assertFalse(draftFile.exists(), "the window must not be open yet")
        assertFalse(ledgerFile.exists())

        signer.publicKeyReadable = true
        accumulator.detect(FIRST_ENIN, PEER_TWO)
        assertTrue(accumulator.close())

        assertEquals(listOf(FIRST_WINDOW), savedWindows())
        val saved = observation(FIRST_WINDOW)
        assertTrue(PEER_ONE in saved && PEER_TWO in saved, "what was sensed before must not be lost")
    }

    private fun WindowObservationAccumulator.detect(enin: Long, peer: String) =
        observe(enin, peer, REPORTER, recording = true)

    /** A new accumulator over the same files is what the next launch of the app builds. */
    private fun accumulator(
        signer: Signer,
        vararg windowIds: String = arrayOf(FIRST_WINDOW, NEXT_WINDOW),
    ): WindowObservationAccumulator {
        val ids = ArrayDeque(windowIds.toList())
        return WindowObservationAccumulator(
            context = { WindowObservationContext("event", "21".repeat(32), "22".repeat(32), 1_700_000_000L..1_900_000_000L, "ab".repeat(32)) },
            cryptography = signer,
            ledgerStore = UnsentWindowLedgerStore(ledgerFile),
            draftStore = WindowObservationDraftStore(draftFile),
            observationDirectory = directory.resolve("observations"),
            nowEpochSeconds = { 1_800_000_000.75 },
            newWindowId = { UUID.fromString(ids.removeFirst()) },
            ledgerInstanceId = { "000102030405060708090a0b0c0d0e0f" },
            reportProofLinkStore = null,
            asksBeforeSending = true,
        )
    }

    private fun observations(): List<File> =
        directory.resolve("observations").listFiles().orEmpty().sortedBy { it.name }

    private fun savedWindows(): List<String> = observations().map { it.name.substringBefore("--") }

    private fun observation(windowId: String): String =
        observations().single { it.name.startsWith(windowId) }.readBytes().toHex()

    private fun setAsideDrafts(): List<String> =
        directory.listFiles().orEmpty().filter { it.name.startsWith("draft.snapshot.corrupt-") }.map { it.readText() }

    private fun draftKey(): String? = draftFile.readLines()
        .singleOrNull { it.startsWith("event-signing-public-key\t") }
        ?.substringAfter('\t')

    private class Signer(var key: Int) : FakeSensingCryptography() {
        var signatureCount = 0
        var publicKeyReadable = true

        override fun eventSigningPublicKey(eventCode: String): ByteArray {
            super.eventSigningPublicKey(eventCode)
            check(publicKeyReadable) { "event signing key is unavailable" }
            return PUBLIC_KEYS.getValue(key).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        }

        override fun signWindowReport(eventCode: String, bytes: ByteArray): SensingRecoverableSignature {
            super.signWindowReport(eventCode, bytes)
            signatureCount++
            val (r, s) = TestSecp256k1.sign(MessageDigest.getInstance("SHA-256").digest(bytes), key)
            return SensingRecoverableSignature(r, s, 0)
        }
    }

    private companion object {
        /** The private keys 1 and 2, and their public keys. */
        const val KEY_ONE = 1
        const val KEY_TWO = 2
        val PUBLIC_KEYS = mapOf(
            KEY_ONE to "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798",
            KEY_TWO to "02c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5",
        )
        const val FIRST_ENIN = 6_000_000L
        const val NEXT_ENIN = 6_000_001L
        const val NOW_EPOCH_MILLIS = 1_800_000_000_750L
        const val FIRST_WINDOW = "00112233-4455-6677-8899-aabbccddeeff"
        const val NEXT_WINDOW = "11112233-4455-6677-8899-aabbccddeeff"
        const val REPORTER = "0110101010101010101010101010101010"
        const val PEER_ONE = "0133333333333333333333333333333333"
        const val PEER_TWO = "0144444444444444444444444444444444"

        /** Written out, not encoded, because this is what app versions before beid#1117 left on disk. */
        val DRAFT_WITHOUT_A_KEY = "beid-window-observation-draft\t1\n" +
            "window\t30303131323233332d343435352d363637372d383839392d616162626363646465656666\n" +
            "enin\t6000000\n" +
            "event-code\t6576656e74\n" +
            "event-id\t${"21".repeat(32)}\n" +
            "event-definition-digest\t${"22".repeat(32)}\n" +
            "participant-commitment\t${"ab".repeat(32)}\n" +
            "reporter-rpid\t$REPORTER\n" +
            "observed-rpids\t1\n" +
            "rpid\t$PEER_ONE\n" +
            "end\n"
    }
}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
