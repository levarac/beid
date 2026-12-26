package org.levarac.beid.shared.event

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The only file version this code reads. A later one counts as no file. */
private const val SUGGESTED_EVENTS_VERSION: Long = 1L

/**
 * Public events that the code entry screen can offer to someone who has no
 * event code (beid#1258).
 *
 * Two rules hold for every caller:
 * - The list only suggests a code. It is not evidence that an event exists or
 *   is valid, so a suggested code takes the same steps as a typed one.
 * - A list that cannot be read is the same as an empty list. The reason is not
 *   passed on, because the screen shows nothing in either case.
 */
public class SuggestedEvents internal constructor(private val events: List<SuggestedEvent>) {
    /**
     * The code of the first listed event that is running at [epochSeconds], or
     * null. The start is inclusive and the end is exclusive. The caller asks
     * when the list arrives and again at the tap, each time with the clock of
     * that moment.
     */
    public fun eventCodeAt(epochSeconds: Long): String? =
        events.firstOrNull { epochSeconds >= it.startsAt && epochSeconds < it.endsAt }?.code
}

internal data class SuggestedEvent(val code: String, val startsAt: Long, val endsAt: Long)

/**
 * Reads the published file. An event with a missing or mistyped field, or with
 * a blank code, is skipped alone. Unknown fields are ignored. The site answers
 * a missing file with an HTML page, which is not JSON and gives an empty list.
 */
public fun suggestedEventsFromJson(json: String): SuggestedEvents {
    val root = try {
        Json.parseToJsonElement(json) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    }
    if (root?.get("version").integerOrNull() != SUGGESTED_EVENTS_VERSION) return SuggestedEvents(emptyList())
    val listed = root?.get("events") as? JsonArray ?: return SuggestedEvents(emptyList())
    return SuggestedEvents(listed.mapNotNull(::suggestedEventOrNull))
}

private fun suggestedEventOrNull(element: JsonElement): SuggestedEvent? {
    val fields = element as? JsonObject ?: return null
    val code = (fields["code"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    return SuggestedEvent(
        code = normalizedEventCodeOrNull(code) ?: return null,
        startsAt = fields["startsAt"].integerOrNull() ?: return null,
        endsAt = fields["endsAt"].integerOrNull() ?: return null,
    )
}

/** A JSON integer. A number in quotes or with a fraction is not one. */
private fun JsonElement?.integerOrNull(): Long? =
    (this as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()
