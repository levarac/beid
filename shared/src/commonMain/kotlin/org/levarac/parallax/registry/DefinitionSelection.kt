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
 * The codec checks chronological order for registry responses. Keep this
 * calculation independent of input order for callers combining periods.
 * A later period beyond a gap needs a new join.
 */
internal fun recordingPeriodEnd(initialEnd: Long, records: List<RegistryDefinitionRecord>): Long {
    var end = initialEnd
    for (record in records.sortedBy { it.validFrom }) {
        if (end == Long.MAX_VALUE) break
        if (end + 1 in record.validFrom..record.validUntil) end = record.validUntil
    }
    return end
}
