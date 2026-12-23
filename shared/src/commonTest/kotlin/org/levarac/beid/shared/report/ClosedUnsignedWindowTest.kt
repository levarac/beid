package org.levarac.beid.shared.report

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ClosedUnsignedWindowTest {
    @Test
    fun canonicalTextIsTheDocumentedGoldenVector() {
        assertEquals(
            "beid-closed-window\t1\n" +
                "observed-at\t1800000299\n" +
                "final\t-\n" +
                encodeWindowObservationDraftSnapshot(draft()),
            encodeClosedUnsignedWindow(window()),
        )
        assertEquals(
            "beid-closed-window\t1\n" +
                "observed-at\t1800000299\n" +
                "final\tno_definition\n" +
                encodeWindowObservationDraftSnapshot(draft()),
            encodeClosedUnsignedWindow(assertNotNull(finalClosedUnsignedWindow(window(), "no_definition"))),
        )
    }

    @Test
    fun everythingALaterSignatureNeedsComesBack() {
        val restored = assertNotNull(decodeClosedUnsignedWindow(encodeClosedUnsignedWindow(window())))

        assertEquals(OBSERVED_AT, restored.observedAtEpochSeconds)
        assertNull(restored.finalReason)
        assertEquals(WINDOW_ID, restored.draft.windowId)
        assertEquals(ENIN, restored.draft.enin)
        assertEquals("event", restored.draft.eventCode)
        assertEquals("21".repeat(32), restored.draft.eventIdHex)
        assertEquals("ab".repeat(32), restored.draft.participantCommitmentHex)
        assertEquals("01" + "10".repeat(16), restored.draft.reporterRpidHex)
        assertEquals(SIGNING_PUBLIC_KEY, restored.draft.eventSigningPublicKeyHex)
        assertEquals(1, restored.draft.observedRpidCount)
        assertEquals("01" + "11".repeat(16), restored.draft.observedRpidAt(0))
    }

    @Test
    fun theFinalReasonComesBack() {
        val final = assertNotNull(finalClosedUnsignedWindow(window(), "signing_key_changed"))

        assertEquals(
            "signing_key_changed",
            assertNotNull(decodeClosedUnsignedWindow(encodeClosedUnsignedWindow(final))).finalReason,
        )
    }

    @Test
    fun aWindowWithoutASigningKeyOrWithAnImpossibleTimeIsRefused() {
        assertNull(createClosedUnsignedWindow(draft(signingPublicKey = null), OBSERVED_AT))
        assertNull(createClosedUnsignedWindow(draft(), -1L))
        assertNull(
            decodeClosedUnsignedWindow(
                "beid-closed-window\t1\nobserved-at\t$OBSERVED_AT\nfinal\t-\n" +
                    encodeWindowObservationDraftSnapshot(draft(signingPublicKey = null)),
            ),
        )
    }

    @Test
    fun aReasonThatWouldBreakTheTextIsRefused() {
        listOf("", "-", "two words", "line\nbreak", "tab\tstop", "Upper", "a".repeat(65)).forEach {
            assertNull(finalClosedUnsignedWindow(window(), it), it)
        }
    }

    @Test
    fun everyDamagedOrReorderedTextIsRefused() {
        val encoded = encodeClosedUnsignedWindow(window())
        listOf(
            "",
            encodeWindowObservationDraftSnapshot(draft()),
            encoded.replace("beid-closed-window\t1", "beid-closed-window\t2"),
            encoded.replace("observed-at\t1800000299\n", ""),
            encoded.replace("observed-at\t1800000299", "observed-at\t01800000299"),
            encoded.replace("observed-at\t1800000299", "observed-at\t1800000299.5"),
            encoded.replace("observed-at\t1800000299\nfinal\t-\n", "final\t-\nobserved-at\t1800000299\n"),
            encoded.replace("final\t-", "final\t"),
            encoded.replace("final\t-", "final\tNO"),
            encoded.dropLast(1),
            encoded + "x",
        ).forEach { assertNull(decodeClosedUnsignedWindow(it), it) }
    }

    private fun window(): ClosedUnsignedWindow = assertNotNull(createClosedUnsignedWindow(draft(), OBSERVED_AT))

    private fun draft(signingPublicKey: String? = SIGNING_PUBLIC_KEY): WindowObservationDraft {
        val created = assertNotNull(
            createWindowObservationDraft(
                windowId = WINDOW_ID,
                enin = ENIN,
                eventCode = "event",
                eventIdHex = "21".repeat(32),
                eventDefinitionDigestHex = "22".repeat(32),
                participantCommitmentHex = "ab".repeat(32),
                reporterRpidHex = "01" + "10".repeat(16),
                eventSigningPublicKeyHex = signingPublicKey,
            ).draft,
        )
        return assertNotNull(addWindowObservationDraftRpid(created, "01" + "11".repeat(16)).draft)
    }

    private companion object {
        const val WINDOW_ID = "00112233-4455-6677-8899-aabbccddeeff"
        const val ENIN = 6_000_000L
        const val OBSERVED_AT = 1_800_000_299L
        const val SIGNING_PUBLIC_KEY = "0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
    }
}
