package org.levarac.beid.venue

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.levarac.beid.methodReferences

/**
 * Shared code decides whether a checked pack may be saved. A native copy of the rule, even an
 * equivalent one, must turn one of these tests red.
 */
class VenuePackSaveRuleOwnershipTest {
    /** The whole adapter. It names the answer for shared, and has no group of codes and no rule of its own. */
    @Test fun theAdapterOnlyNamesTheAnswerForShared() {
        val adapter = code("VenueController").substringAfter("internal fun VenueImportOutcome.saveRule(", "")
            .substringBefore(" private fun ")
        assertEquals(
            "broadcastWasStarted: Boolean): VenuePackSaveRule? { " +
                "val code = when (this) { " +
                "is VenueImportOutcome.Ready -> null " +
                "is VenueImportOutcome.NotReady -> reason " +
                "is VenueImportOutcome.VerificationFailed -> failure?.sharedCode " +
                "VenueImportOutcome.LinkPackMismatch -> VenueImportFailure.HANDOFF_MISMATCH.sharedCode " +
                "VenueImportOutcome.LinkUnreadable, " +
                "VenueImportOutcome.BundleAddressMissing, " +
                "VenueImportOutcome.BundleAddressUnsupported, " +
                "VenueImportOutcome.FetchFailed, " +
                "-> return null } " +
                "return venuePackSaveRule( " +
                "canBroadcastNow = this is VenueImportOutcome.Ready, " +
                "code = code, " +
                "broadcastWasStarted = broadcastWasStarted, ) }",
            adapter,
        )
    }

    @Test fun everyCallerTakesTheAnswerOfTheAdapter() {
        val controller = code("VenueController")
        for (line in listOf(
            "fetched?.let { save(input, it, result, broadcastWasStarted = keepsPack) }",
            "val rule = result.saveRule(broadcastWasStarted) if (rule == null || rule == VenuePackSaveRule.NEVER) return",
            "if (rule == VenuePackSaveRule.ALWAYS) store?.store(record) else store?.storeIfNone(record)",
        )) {
            assertEquals(1, controller.occurrencesOf(line), line)
        }
        assertEquals(1, controller.occurrencesOf("val rule ="), "no second rule")
        assertEquals(1, controller.occurrencesOf("venuePackSaveRule("), "one call of shared")

        val screen = code("VenueStatusText")
        for (line in listOf(
            "val rule = refusalOfSavedPack?.outcome?.saveRule(broadcastWasStarted = false) " +
                "return rule != null && rule != VenuePackSaveRule.NEVER }",
            "is VenueImportOutcome.VerificationFailed -> " +
                "if (saveRule(broadcastWasStarted = false) == VenuePackSaveRule.NEVER) { " +
                "R.string.venue_rejected_title } else { R.string.venue_not_checked_title }",
        )) {
            assertEquals(1, screen.occurrencesOf(line), line)
        }
    }

    /** Reads the call from the compiled class with its owner, so a native function of the same name is caught. */
    @Test fun theCompiledAdapterCallsTheSharedModule() {
        val calls = methodReferences(
            checkNotNull(VenueController::class.java.getResourceAsStream("VenueControllerKt.class")),
        )
        assertTrue("org/levarac/parallax/venue/VenuePackSaveRuleKt" to "venuePackSaveRule" in calls, "$calls")
    }

    private fun code(name: String): String =
        File("src/main/kotlin/org/levarac/beid/venue/$name.kt").readText()
            .replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), " ").split(Regex("""\s+""")).filter { it.isNotEmpty() }
            .joinToString(" ")

    private fun String.occurrencesOf(text: String): Int = split(text).size - 1
}
