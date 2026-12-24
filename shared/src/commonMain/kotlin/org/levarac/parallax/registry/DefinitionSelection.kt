package org.levarac.parallax.registry

/** Pure use-time selection over immutable anchor metadata. */
internal object DefinitionSelection {
    internal fun select(
        context: RegistryEventContext,
        useTimeEpochSeconds: Long,
    ): RegistryDefinitionRecord? = context.definitions.firstOrNull { definition ->
        useTimeEpochSeconds >= definition.validFrom && useTimeEpochSeconds <= definition.validUntil
    }
}

/**
 * Last covered second of this event, starting with the verified definition.
 * Anchors are in registry sequence order. Only an anchor that covers the next
 * second can extend coverage. A later period beyond a gap needs a new join.
 */
internal fun recordingPeriodEnd(initialEnd: Long, records: List<RegistryDefinitionRecord>): Long {
    var end = initialEnd
    for (record in records) {
        if (end == Long.MAX_VALUE) break
        if (end + 1 in record.validFrom..record.validUntil) end = record.validUntil
    }
    return end
}
