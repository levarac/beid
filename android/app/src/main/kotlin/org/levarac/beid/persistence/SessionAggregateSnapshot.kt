package org.levarac.beid.persistence

import java.io.File
import java.util.UUID
import org.levarac.beid.shared.aggregation.SessionAggregate
import org.levarac.beid.shared.aggregation.decodeSessionAggregateSnapshot
import org.levarac.beid.shared.aggregation.encodeSessionAggregateSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class SessionAggregateSnapshotRecord(
    val proofId: UUID,
    val snapshotText: String,
)

internal class ConflictingSessionAggregateSnapshotException : IllegalStateException("conflicting_snapshot")

/** Durable one-snapshot-per-proof store using the shared canonical codec. */
class SessionAggregateSnapshotStore(internal val file: File) {
    internal var serialization: StoreWriteSerialization
        get() = store.serialization
        set(value) { store.serialization = value }

    private val store = JsonRecordFileStore(
        file = file,
        schemaVersion = SCHEMA_VERSION,
        toJson = ::toJson,
        fromJson = ::fromJson,
    )

    val records: List<SessionAggregateSnapshotRecord> get() = store.records
    val isPersistenceSuspended: Boolean get() = store.isPersistenceSuspended

    /** Keeps the write and its publication together, as in [ProofRecordStore]. */
    private val lock = Any()
    private val _recordsFlow = MutableStateFlow(store.records)
    internal val recordsFlow: StateFlow<List<SessionAggregateSnapshotRecord>> = _recordsFlow.asStateFlow()

    fun persist(proofId: UUID, aggregate: SessionAggregate) = persistPrepared(prepare(proofId, aggregate))

    internal fun prepare(proofId: UUID, aggregate: SessionAggregate): SessionAggregateSnapshotRecord {
        val encoded = encodeSessionAggregateSnapshot(aggregate)
        check(encoded.isSuccess && encoded.snapshotText != null) { "aggregate_not_successful" }
        return SessionAggregateSnapshotRecord(proofId, encoded.snapshotText!!)
    }

    internal fun persistPrepared(record: SessionAggregateSnapshotRecord): Unit = serialization.serialized {
        synchronized(lock) {
            check(!store.isPersistenceSuspended) { "persistence_suspended" }
            val existing = store.recordMatching { it.proofId == record.proofId }
            if (existing != null) {
                if (existing.snapshotText != record.snapshotText) throw ConflictingSessionAggregateSnapshotException()
                return@synchronized
            }
            try {
                store.addRecord(record)
            } finally {
                // Also when only the folder could not be written: the store then has the row.
                _recordsFlow.value = store.records
            }
        }
    }

    fun snapshot(proofId: UUID): SessionAggregate? {
        val record = store.recordMatching { it.proofId == proofId } ?: return null
        return decodeSessionAggregateSnapshot(record.snapshotText).aggregate
    }

    internal fun readBackRecordForProofId(id: UUID): SessionAggregateSnapshotRecord? =
        store.readBackRecordMatching { it.proofId == id }

    companion object {
        const val SCHEMA_VERSION = 1
        fun defaultFile(filesDir: File): File = File(filesDir, "session-aggregate-snapshots-v1.json")
        private fun toJson(record: SessionAggregateSnapshotRecord): JsonObject = buildJsonObject {
            put("proofId", record.proofId.toString())
            put("snapshotText", record.snapshotText)
        }
        private fun fromJson(json: JsonObject) = SessionAggregateSnapshotRecord(
            proofId = UUID.fromString(json.getValue("proofId").jsonPrimitive.content),
            snapshotText = json.getValue("snapshotText").jsonPrimitive.content,
        )
    }
}
