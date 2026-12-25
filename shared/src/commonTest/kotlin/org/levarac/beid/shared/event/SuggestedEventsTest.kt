package org.levarac.beid.shared.event

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SuggestedEventsTest {
    private val single = """
        {"version": 1, "events": [{"code": "SAMPLE-ONE", "startsAt": 1000, "endsAt": 2000}]}
    """.trimIndent()

    private fun codeAt(epochSeconds: Long, json: String): String? =
        suggestedEventsFromJson(json).eventCodeAt(epochSeconds)

    @Test
    fun anEventIsSuggestedFromItsFirstSecondToTheSecondBeforeItsEnd() {
        assertNull(codeAt(999, single))
        assertEquals("sample-one", codeAt(1000, single))
        assertEquals("sample-one", codeAt(1999, single))
        assertNull(codeAt(2000, single))
    }

    @Test
    fun oneListAnswersDifferentlyAsTimePasses() {
        val events = suggestedEventsFromJson(single)
        assertEquals("sample-one", events.eventCodeAt(1999))
        assertNull(events.eventCodeAt(2000))
    }

    @Test
    fun anEmptyListSuggestsNothing() {
        assertNull(codeAt(1500, """{"version": 1, "events": []}"""))
    }

    @Test
    fun onlyTheIntegerVersionOneIsRead() {
        fun withVersion(field: String) =
            """{$field "events": [{"code": "SAMPLE-ONE", "startsAt": 1000, "endsAt": 2000}]}"""
        assertEquals("sample-one", codeAt(1500, withVersion("\"version\": 1,")))
        for (field in listOf(
            "", "\"version\": 0,", "\"version\": 2,", "\"version\": \"1\",", "\"version\": 1.0,",
            "\"version\": null,", "\"version\": true,", "\"version\": [1],",
        )) {
            assertNull(codeAt(1500, withVersion(field)), "version field: $field")
        }
    }

    @Test
    fun anythingThatIsNotTheExpectedJsonSuggestsNothing() {
        for (body in listOf(
            "", " ", "not json", "null", "1", "[]", "{", "{}",
            """{"version": 1}""",
            """{"version": 1, "events": null}""",
            """{"version": 1, "events": {"code": "SAMPLE-ONE", "startsAt": 1000, "endsAt": 2000}}""",
            // What the site answers, with status 200, when the file is missing.
            "<!DOCTYPE html>\n<html lang=\"en\"><head><title>Levarac</title></head><body></body></html>",
            // A file that was cut off in the middle.
            """{"version": 1, "events": [{"code": "SAMPLE-ONE", "startsAt": 1000, "endsAt": 2000}""",
        )) {
            assertNull(codeAt(1500, body), "body: $body")
        }
    }

    @Test
    fun aMalformedEventIsSkippedAndTheNextOneIsUsed() {
        for (malformed in listOf(
            """null""",
            """"SAMPLE-BAD"""",
            """[]""",
            """{}""",
            """{"startsAt": 1000, "endsAt": 2000}""",
            """{"code": 7, "startsAt": 1000, "endsAt": 2000}""",
            """{"code": null, "startsAt": 1000, "endsAt": 2000}""",
            """{"code": "", "startsAt": 1000, "endsAt": 2000}""",
            """{"code": "   ", "startsAt": 1000, "endsAt": 2000}""",
            """{"code": "SAMPLE-BAD", "endsAt": 2000}""",
            """{"code": "SAMPLE-BAD", "startsAt": 1000}""",
            """{"code": "SAMPLE-BAD", "startsAt": "1000", "endsAt": 2000}""",
            """{"code": "SAMPLE-BAD", "startsAt": 1000, "endsAt": "2000"}""",
            """{"code": "SAMPLE-BAD", "startsAt": 1000.5, "endsAt": 2000}""",
            """{"code": "SAMPLE-BAD", "startsAt": 1000, "endsAt": null}""",
            """{"code": "SAMPLE-BAD", "startsAt": 1000, "endsAt": 99999999999999999999}""",
        )) {
            val json = """
                {"version": 1, "events": [$malformed, {"code": "SAMPLE-TWO", "startsAt": 1000, "endsAt": 2000}]}
            """.trimIndent()
            assertEquals("sample-two", codeAt(1500, json), "malformed event: $malformed")
        }
    }

    @Test
    fun theFirstRunningEventInTheListIsUsed() {
        val json = """
            {"version": 1, "events": [
              {"code": "SAMPLE-ONE", "startsAt": 1000, "endsAt": 2000},
              {"code": "SAMPLE-TWO", "startsAt": 500, "endsAt": 3000}
            ]}
        """.trimIndent()
        assertEquals("sample-two", codeAt(999, json))
        assertEquals("sample-one", codeAt(1500, json))
        assertEquals("sample-two", codeAt(2000, json))
        assertNull(codeAt(3000, json))
    }

    @Test
    fun unknownFieldsAreIgnored() {
        val json = """
            {"version": 1, "note": {"a": [1]}, "events": [
              {"code": "SAMPLE-ONE", "name": "Sample", "startsAt": 1000, "endsAt": 2000, "more": null}
            ]}
        """.trimIndent()
        assertEquals("sample-one", codeAt(1500, json))
    }

    @Test
    fun theCodeHasTheSameFormAsATypedOne() {
        val json = """{"version": 1, "events": [{"code": "  Sample One \n", "startsAt": 1000, "endsAt": 2000}]}"""
        assertEquals("sample one", codeAt(1500, json))
    }
}
