package org.levarac.beid.persistence

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.levarac.beid.shared.aggregation.SessionAggregate
import org.levarac.beid.shared.aggregation.decodeSessionAggregateSnapshot
import org.levarac.beid.shared.aggregation.encodeSessionAggregateSnapshot

/** Only a missing field in an older file can opt into legacy recovery. */
internal sealed interface CheckpointSigningIdentity {
    data object Legacy : CheckpointSigningIdentity
    data object Unavailable : CheckpointSigningIdentity
    data class Captured(val ownerPublicKeyHex: String, val eventSigningPublicKeyHex: String) :
        CheckpointSigningIdentity

    companion object {
        private val publicKeyHex = Regex("[0-9a-f]{66}")

        fun fromPublicKeys(owner: String?, event: String?): CheckpointSigningIdentity =
            if (owner != null && event != null && owner.matches(publicKeyHex) && event.matches(publicKeyHex)) {
                Captured(owner, event)
            } else Unavailable

        fun decode(record: JsonObject): CheckpointSigningIdentity {
            val value = record["signingIdentity"] ?: return Legacy
            if (value !is JsonObject) return Unavailable
            fun field(name: String) = (value[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
            return fromPublicKeys(field("ownerPublicKeyHex"), field("eventSigningPublicKeyHex"))
        }
    }
}

/** Native session metadata; aggregate decisions and snapshot validation remain shared. */
internal data class SessionCheckpoint(
    val proofId: UUID,
    val eventCode: String,
    val eninStart: Long,
    val eninEnd: Long,
    val aggregate: SessionAggregate,
    /** Verified join metadata; checkpoints written before this addition omit it. */
    val eventName: String? = null,
    val eventIdHex: String? = null,
    val firstDetectionMillis: Long? = null,
    val lastDetectionMillis: Long? = null,
    val signingIdentity: CheckpointSigningIdentity = CheckpointSigningIdentity.Legacy,
)

/**
 * Storage adapter over the existing atomic record writer and shared aggregate
 * codec, serialized by the native checkpoint writer including boundary flushes.
 * One file per proof keeps an unrecoverable older session from
 * being overwritten when a new session starts. Window ledger/draft evidence is
 * independent and continues through its existing shared recovery path.
 */
internal class SessionCheckpointStore(private val directory: File) {
    // Shared across coordinators by SessionCheckpointRuntimeOwner. Access only in
    // the checkpoint transaction. A failed write is retried before another attempt.
    private val pendingMismatches = mutableSetOf<UUID>()

    private fun marker(proofId: UUID) = File(directory, "$proofId.key-mismatch")

    fun markKeyMismatch(proofId: UUID) {
        pendingMismatches.add(proofId)
        DurableFiles.replace(marker(proofId), byteArrayOf(1), temporaryPrefix = "mismatch-")
        pendingMismatches.remove(proofId)
    }

    // A marker's presence is enough. A damaged or inaccessible marker cannot
    // grant permission to sign. Its name stays outside the checkpoint JSON list.
    fun mismatchAbsent(proofId: UUID): Boolean {
        if (proofId in pendingMismatches) markKeyMismatch(proofId)
        return Files.notExists(marker(proofId).toPath(), LinkOption.NOFOLLOW_LINKS)
    }

    fun proofIds(): List<UUID> {
        if (!directory.exists()) return emptyList()
        val files = directory.listFiles() ?: throw IOException("Unable to list session checkpoints")
        return files.filter { it.extension == "json" }.mapNotNull {
            runCatching { UUID.fromString(it.nameWithoutExtension) }.getOrNull()
        }.sortedBy(UUID::toString)
    }

    fun persist(checkpoint: SessionCheckpoint) = preparePersist(checkpoint)()

    /** Validate and encode the immutable prefix before entering the commit domain. */
    fun preparePersist(checkpoint: SessionCheckpoint): () -> Unit {
        val bytes = buildJsonObject {
            put("schemaVersion", 1)
            putJsonArray("records") { add(toJson(checkpoint)) }
        }.toString().toByteArray(Charsets.UTF_8)
        return { persistEncoded(checkpoint, bytes) }
    }

    private fun persistEncoded(checkpoint: SessionCheckpoint, bytes: ByteArray) {
        check(mismatchAbsent(checkpoint.proofId))
        // Validate existing bytes before replacing them; unreadable evidence survives.
        val store = open(checkpoint.proofId)
        check(store.records.size <= 1 && store.records.all { it.proofId == checkpoint.proofId })
        if (!directory.exists()) check(directory.mkdirs())
        DurableFiles.replace(file(checkpoint.proofId), bytes, temporaryPrefix = "checkpoint-", temporaryDirectory = directory)
    }

    fun load(proofId: UUID): SessionCheckpoint? {
        if (!file(proofId).exists()) return null
        return open(proofId).records.single().also { check(it.proofId == proofId) }
    }

    fun clear(proofId: UUID) {
        check(mismatchAbsent(proofId))
        // Unknown/corrupt bytes must not be silently discarded on graceful end.
        load(proofId) ?: return
        Files.deleteIfExists(file(proofId).toPath())
    }

    private fun file(proofId: UUID) = File(directory, "$proofId.json")

    private fun open(proofId: UUID) = JsonRecordFileStore(
        file = file(proofId),
        schemaVersion = 1,
        toJson = ::toJson,
        fromJson = ::fromJson,
        logName = "session-checkpoint",
    ).also { check(!it.isPersistenceSuspended) { "session_checkpoint_persistence_suspended" } }

    companion object {
        fun defaultDirectory(filesDir: File) = File(filesDir, "session-checkpoints-v1")

        private fun toJson(checkpoint: SessionCheckpoint): JsonObject {
            require(checkpoint.eninStart >= 0 && checkpoint.eninEnd >= checkpoint.eninStart)
            val encoded = encodeSessionAggregateSnapshot(checkpoint.aggregate)
            check(encoded.isSuccess) { "invalid_session_aggregate" }
            return buildJsonObject {
                put("proofId", checkpoint.proofId.toString())
                put("eventCode", checkpoint.eventCode)
                put("eninStart", checkpoint.eninStart)
                put("eninEnd", checkpoint.eninEnd)
                put("aggregateSnapshot", requireNotNull(encoded.snapshotText))
                checkpoint.eventName?.let { put("eventName", it) }
                checkpoint.eventIdHex?.let { put("eventIdHex", it) }
                checkpoint.lastDetectionMillis?.let { put("lastDetectionMillis", it) }
                checkpoint.firstDetectionMillis?.let { put("firstDetectionMillis", it) }
                when (val identity = checkpoint.signingIdentity) {
                    CheckpointSigningIdentity.Legacy -> Unit
                    CheckpointSigningIdentity.Unavailable -> put("signingIdentity", JsonNull)
                    is CheckpointSigningIdentity.Captured -> put("signingIdentity", buildJsonObject {
                        put("ownerPublicKeyHex", identity.ownerPublicKeyHex)
                        put("eventSigningPublicKeyHex", identity.eventSigningPublicKeyHex)
                    })
                }
            }
        }

        private fun fromJson(json: JsonObject): SessionCheckpoint {
            val start = json.getValue("eninStart").jsonPrimitive.long
            val end = json.getValue("eninEnd").jsonPrimitive.long
            require(start >= 0 && end >= start)
            val eventCode = json.getValue("eventCode").jsonPrimitive.content
            require(eventCode.isNotEmpty())
            val aggregate = decodeSessionAggregateSnapshot(json.getValue("aggregateSnapshot").jsonPrimitive.content)
            require(aggregate.isSuccess)
            return SessionCheckpoint(
                proofId = UUID.fromString(json.getValue("proofId").jsonPrimitive.content),
                eventCode = eventCode,
                eninStart = start,
                eninEnd = end,
                aggregate = requireNotNull(aggregate.aggregate),
                eventName = json["eventName"]?.jsonPrimitive?.contentOrNull,
                eventIdHex = json["eventIdHex"]?.jsonPrimitive?.contentOrNull,
                lastDetectionMillis = json["lastDetectionMillis"]?.jsonPrimitive?.contentOrNull?.toLongOrNull(),
                firstDetectionMillis = json["firstDetectionMillis"]?.jsonPrimitive?.contentOrNull?.toLongOrNull(),
                signingIdentity = CheckpointSigningIdentity.decode(json),
            )
        }
    }
}
