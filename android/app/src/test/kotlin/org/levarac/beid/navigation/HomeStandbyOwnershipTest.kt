package org.levarac.beid.navigation

import org.levarac.beid.shared.event.HomeStandbyIntervalAction
import org.levarac.beid.shared.event.homeStandbyIntervalAction
import org.levarac.beid.shared.event.homeStandbyOffersCodeEntry
import java.io.DataInputStream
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

                    fun offersCodeEntry(atMillis: Long): Boolean =
                        homeStandbyOffersCodeEntry(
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
            setOf(shared to "homeStandbyIntervalAction", shared to "homeStandbyOffersCodeEntry"),
            methodReferences(HomeStandbyState::class.java).filter { it.second.startsWith("homeStandby") }.toSet(),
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
                            homeStandbyOffersCodeEntry(startedAt != null, elapsed / 1_000.0),
                            after.offersCodeEntry((startedAt ?: 0L) + elapsed),
                            "listening=${startedAt != null} after $elapsed ms",
                        )
                    }
                }
            }
        }
    }

    /** Owner and name of every Methodref in the constant pool (JVM specification, section 4.4). */
    private fun methodReferences(type: Class<*>): List<Pair<String, String>> {
        val text = mutableMapOf<Int, String>()
        val classNameIndex = mutableMapOf<Int, Int>()
        val memberNameIndex = mutableMapOf<Int, Int>()
        val methods = mutableListOf<Pair<Int, Int>>()
        DataInputStream(type.getResourceAsStream("${type.simpleName}.class")!!.buffered()).use { input ->
            assertEquals(0xCAFEBABE.toInt(), input.readInt())
            input.readInt() // minor and major version
            val count = input.readUnsignedShort()
            var index = 1
            while (index < count) {
                val tag = input.readUnsignedByte()
                when (tag) {
                    1 -> text[index] = input.readUTF()
                    3, 4, 9, 11, 17, 18 -> input.readInt()
                    5, 6 -> input.readLong()
                    7 -> classNameIndex[index] = input.readUnsignedShort()
                    8, 16, 19, 20 -> input.readUnsignedShort()
                    10 -> methods += input.readUnsignedShort() to input.readUnsignedShort()
                    12 -> {
                        memberNameIndex[index] = input.readUnsignedShort()
                        input.readUnsignedShort() // descriptor
                    }
                    15 -> {
                        input.readUnsignedByte()
                        input.readUnsignedShort()
                    }
                    else -> error("unknown constant pool tag $tag at $index")
                }
                // Long and Double constants take two entries.
                index += if (tag == 5 || tag == 6) 2 else 1
            }
        }
        return methods.map { (owner, member) ->
            text.getValue(classNameIndex.getValue(owner)) to text.getValue(memberNameIndex.getValue(member))
        }
    }

    private fun normalized(source: String): String =
        source.replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), " ").split(Regex("""\s+""")).filter { it.isNotEmpty() }
            .joinToString(" ")
}
