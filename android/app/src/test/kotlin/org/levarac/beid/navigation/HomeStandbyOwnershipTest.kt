package org.levarac.beid.navigation

import org.levarac.beid.shared.event.HomeStandbyIntervalAction
import org.levarac.beid.shared.event.homeStandbyIntervalAction
import org.levarac.beid.shared.event.homeStandbyCodeEntryStyle
import org.levarac.beid.methodReferences
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Shared code owns Home's 30-second rule. A native copy of the decision, even
 * an equivalent one, must turn one of these tests red.
 */
class HomeStandbyOwnershipTest {
    @Test
    fun adapterOnlyPassesClockReadingsToSharedDecisions() {
        val source = File("src/main/kotlin/org/levarac/beid/navigation/HomeStandbyState.kt").readText()
        val adapter = source.substringAfter("data class HomeStandbyState").substringBefore("enum class HomeTab")
        assertEquals(
            normalized(
                """
                (val listeningStartedAtMillis: Long? = null) {
                    fun update(isEnabled: Boolean, hasJoinableCandidates: Boolean, nowMillis: Long): HomeStandbyState =
                        when (homeStandbyIntervalAction(listeningStartedAtMillis != null, isEnabled, hasJoinableCandidates)) {
                            HomeStandbyIntervalAction.START -> HomeStandbyState(nowMillis)
                            HomeStandbyIntervalAction.KEEP -> this
                            HomeStandbyIntervalAction.RESET -> HomeStandbyState()
                        }

                    fun elapsedMillis(atMillis: Long): Long {
                        val startedAt = listeningStartedAtMillis ?: return 0L
                        return maxOf(0L, atMillis - startedAt)
                    }

                    fun codeEntryStyle(atMillis: Long): HomeStandbyCodeEntryStyle =
                        homeStandbyCodeEntryStyle(
                            isListening = listeningStartedAtMillis != null,
                            elapsedSeconds = elapsedMillis(atMillis) / 1_000.0,
                        )
                }
                """,
            ),
            normalized(adapter),
        )
    }

    /**
     * Reads each call target from the compiled class with its owner, so a
     * native function that takes the name of either shared one is caught.
     */
    @Test
    fun compiledAdapterCallsTheSharedModule() {
        val shared = "org/levarac/beid/shared/event/HomeStandbyCodeEntryKt"
        assertEquals(
            setOf(shared to "homeStandbyIntervalAction", shared to "homeStandbyCodeEntryStyle"),
            methodReferences(checkNotNull(HomeStandbyState::class.java.getResourceAsStream("HomeStandbyState.class")))
                .filter { it.second.startsWith("homeStandby") }.toSet(),
        )
    }

    @Test
    fun adapterAnswersWithTheSharedDecisions() {
        for (isListening in listOf(false, true)) {
            for (isEnabled in listOf(false, true)) {
                for (hasJoinableCandidates in listOf(false, true)) {
                    val before = if (isListening) HomeStandbyState(100_000L) else HomeStandbyState()
                    val after = before.update(isEnabled, hasJoinableCandidates, nowMillis = 110_000L)
                    val expected = when (homeStandbyIntervalAction(isListening, isEnabled, hasJoinableCandidates)) {
                        HomeStandbyIntervalAction.START -> HomeStandbyState(110_000L)
                        HomeStandbyIntervalAction.KEEP -> before
                        HomeStandbyIntervalAction.RESET -> HomeStandbyState()
                    }
                    assertEquals(expected, after)

                    val startedAt = after.listeningStartedAtMillis
                    for (elapsed in listOf(0L, 19_999L, 20_000L, 29_999L, 30_000L, 30_001L, 300_000L)) {
                        assertEquals(
                            homeStandbyCodeEntryStyle(startedAt != null, elapsed / 1_000.0),
                            after.codeEntryStyle((startedAt ?: 0L) + elapsed),
                            "listening=${startedAt != null} after $elapsed ms",
                        )
                    }
                }
            }
        }
    }

    private fun normalized(source: String): String =
        source.replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), " ").split(Regex("""\s+""")).filter { it.isNotEmpty() }
            .joinToString(" ")
}
