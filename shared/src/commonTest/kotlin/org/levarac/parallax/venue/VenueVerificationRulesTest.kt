package org.levarac.parallax.venue

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.levarac.parallax.observation.readVectorResource
import org.levarac.parallax.registry.EventJoinMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VenueVerificationRulesTest {
    private val logic = Json.parseToJsonElement(
        readVectorResource("golden/venue-verification-verdicts-v1.json"),
    ).jsonObject.getValue("logicCases").jsonObject

    @Test
    fun barnardJoinModeMatchesTheRecordedVerdicts() {
        for (item in cases("barnardJoinMode")) {
            val mode = item.getValue("mode").jsonPrimitive.contentOrNull?.let { EventJoinMode.valueOf(it) }
            val expected = item.getValue("expected").takeUnless { it is JsonNull }?.jsonPrimitive?.int
            assertEquals(expected, venueBarnardJoinMode(mode), item.toString())
        }
    }

    @Test
    fun importRefusalMatchesTheRecordedProjections() {
        for (item in cases("importFailureForProjection")) {
            val classification = when (val projection = item.getValue("projection").jsonPrimitive.content) {
                "open" -> VenueDefinitionClassification.OPEN_WITH_EVENT_CODE_HASH
                "gatedUnsupported" -> VenueDefinitionClassification.GATED_REQUIRES_EXTERNAL_HASH
                "unusable" -> VenueDefinitionClassification.NO_USABLE_JOIN_DECLARATION
                else -> error("Unknown definition projection: $projection")
            }
            val expected = when (val failure = item.getValue("expected").jsonPrimitive.contentOrNull) {
                "gatedEventUnsupported" -> true
                null -> false
                else -> error("Unknown import failure: $failure")
            }
            assertEquals(expected, venueRejectsImport(classification), item.toString())
        }
    }

    @Test
    fun servingRejectionPairingMatchesTheRecordedVerdicts() {
        for (item in cases("servingRejectionPairing")) {
            val reason = item.getValue("reason").jsonPrimitive.content
            val recheckAtUnixSeconds = item.getValue("recheckAtUnixSeconds")
                .takeUnless { it is JsonNull }?.jsonPrimitive?.long
            val expected = item.getValue("expected").jsonPrimitive.boolean
            assertEquals(expected, venueServingRejectionIsValid(reason, recheckAtUnixSeconds), item.toString())
        }
    }

    private fun cases(section: String): List<JsonObject> {
        val cases = logic.getValue(section).jsonArray.map { it.jsonObject }
        assertTrue(cases.isNotEmpty(), "No fixture cases for $section")
        return cases
    }
}
