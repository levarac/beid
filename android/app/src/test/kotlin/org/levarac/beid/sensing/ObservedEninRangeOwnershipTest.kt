package org.levarac.beid.sensing

import org.levarac.beid.methodReferences
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Shared code owns the two ends of the windows a session observed. A native
 * copy of the rule, even an equivalent one, must turn one of these tests red.
 */
class ObservedEninRangeOwnershipTest {
    @Test
    fun accountingOnlyPassesWindowsToTheSharedRange() {
        val source = code("ScanDeviceAccounting")
        for (line in listOf(
            "private var windowEninRange: ObservedEninRange? = null",
            "val firstWindowEnin: Long? get() = windowEninRange?.lowest",
            "val lastWindowEnin: Long? get() = windowEninRange?.highest",
            "windowEninRange = windowEninRange?.including(enin) ?: ObservedEninRange(enin, enin)",
        )) {
            assertEquals(1, source.occurrencesOf(line), line)
        }
        assertEquals(2, source.occurrencesOf(" windowEninRange = "), "the shared step and the reset")
    }

    @Test
    fun checkpointTakesBothEndsFromTheAccounting() {
        val source = code("EventJoinCoordinator")
        for (line in listOf(
            "val eninStart = accounting.firstWindowEnin ?: return null " +
                "val eninEnd = accounting.lastWindowEnin ?: return null",
            "SessionCheckpoint(proofId, session.eventCode, eninStart, eninEnd,",
            "previousEninStart != accounting.firstWindowEnin || previousEninEnd != accounting.lastWindowEnin",
        )) {
            assertEquals(1, source.occurrencesOf(line), line)
        }
        assertEquals(1, source.occurrencesOf("val eninStart ="), "no second start")
        assertEquals(1, source.occurrencesOf("val eninEnd ="), "no second end")
    }

    /** Reads each call target from the compiled class with its owner, so a native type of the same name is caught. */
    @Test
    fun compiledAccountingCallsTheSharedModule() {
        val shared = "org/levarac/beid/shared/sensing/ObservedEninRange"
        val calls = methodReferences(
            checkNotNull(ScanDeviceAccounting::class.java.getResourceAsStream("ScanDeviceAccounting.class")),
        )
        assertEquals(
            setOf("<init>", "including", "getLowest", "getHighest"),
            calls.filter { it.first == shared }.map { it.second }.toSet(),
        )
        assertTrue(calls.none { it.first == "java/lang/Math" }, "no native minimum or maximum")
    }

    private fun code(name: String): String =
        File("src/main/kotlin/org/levarac/beid/sensing/$name.kt").readText()
            .replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), " ").split(Regex("""\s+""")).filter { it.isNotEmpty() }
            .joinToString(" ")

    private fun String.occurrencesOf(text: String): Int = split(text).size - 1
}
