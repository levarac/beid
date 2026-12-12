package org.levarac.parallax.venue

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import org.levarac.parallax.observation.readVectorResource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The schedule arithmetic iOS reaches through Swift Export already lives here;
 * this proves the shared functions give exactly the verdicts recorded from the
 * iOS app in golden/venue-verification-verdicts-v1.json (beid#999), on every
 * platform the shared tests run on.
 */
class VenueVerificationGoldenFixtureTest {
    private val logic: JsonObject = Json.parseToJsonElement(
        readVectorResource("golden/venue-verification-verdicts-v1.json"),
    ).jsonObject.getValue("logicCases").jsonObject

    private fun cases(section: String): List<JsonObject> = logic.getValue(section).jsonArray.map { it.jsonObject }

    private fun JsonElement.longs(): List<Long> = jsonArray.map { it.jsonPrimitive.long }

    @Test
    fun floorDivAndFloorModMatchTheRecordedVerdicts() {
        val all = cases("floorDivMod")
        assertTrue(all.isNotEmpty())
        for (item in all) {
            val a = item.getValue("a").jsonPrimitive.long
            val b = item.getValue("b").jsonPrimitive.long
            val expected = item.getValue("expected").jsonObject
            assertEquals(expected.getValue("div").jsonPrimitive.long, venueFloorDiv(a, b), "div $a $b")
            assertEquals(expected.getValue("mod").jsonPrimitive.long, venueFloorMod(a, b), "mod $a $b")
        }
    }

    @Test
    fun overlapMatchesTheRecordedVerdicts() {
        for (item in cases("overlap")) {
            val intervals = item.getValue("intervals").jsonArray.map {
                val (start, end, cadence) = it.longs()
                VenueScheduleInterval(start, end, cadence)
            }
            assertEquals(item.getValue("expected").jsonPrimitive.boolean, venueScheduleHasOverlap(intervals), item.toString())
        }
    }

    @Test
    fun definitionEninWindowMatchesTheRecordedVerdicts() {
        for (item in cases("definitionEninWindow")) {
            val window = venueDefinitionEninWindow(
                item.getValue("validFrom").jsonPrimitive.long,
                item.getValue("validUntil").jsonPrimitive.long,
                item.getValue("eninSeconds").jsonPrimitive.long,
            )
            val expected = item.getValue("expected")
            if (expected is JsonNull) {
                assertEquals(null, window, item.toString())
            } else {
                assertEquals(expected.longs(), listOf(window!!.start, window.end), item.toString())
            }
        }
    }

    @Test
    fun coverageGapMatchesTheRecordedVerdicts() {
        for (item in cases("coverageGap")) {
            val candidates = item.getValue("candidates").jsonArray.map {
                val (from, to) = it.longs()
                VenueScheduleInterval(from, to, 1)
            }
            val actual = venueScheduleHasGap(
                candidates,
                item.getValue("requiredStart").jsonPrimitive.long,
                item.getValue("requiredEnd").jsonPrimitive.long,
            )
            assertEquals(item.getValue("expected").jsonPrimitive.boolean, actual, item.toString())
        }
    }

    @Test
    fun coverageOutcomeMatchesTheRecordedVerdicts() {
        for (item in cases("coverageOutcome")) {
            val intervals = (item.getValue("intervals") as JsonArray).map {
                val (from, to) = it.longs()
                VenueScheduleInterval(from, to, 1)
            }
            val actual = venueScheduleCoverageCode(
                item.getValue("referenceEninSeconds").jsonPrimitive.longOrNull,
                item.getValue("validFrom").jsonPrimitive.long,
                item.getValue("validUntil").jsonPrimitive.long,
                intervals,
            )
            assertEquals(item.getValue("expected").jsonPrimitive.content, actual, item.toString())
        }
    }
}
