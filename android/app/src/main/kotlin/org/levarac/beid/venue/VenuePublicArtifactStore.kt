package org.levarac.beid.venue

import java.io.File
import java.util.Base64
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.levarac.beid.persistence.CorruptSnapshotQuarantine
import org.levarac.beid.persistence.JsonRecordFileStore

/** Where a link said to get its pack. The handoff is the link's own, never one made from fetched bytes. */
internal class VenueRefreshSource(val bundleUrl: String, val handoffBytes: ByteArray)

/**
 * The public inputs a venue device was last given, so a restart can offer them again.
 *
 * It has no field for an import receipt, a permit, a display name, a verdict or a deadline,
 * and must not get one. With a stored verdict a device could broadcast on the checks of an
 * earlier run, although the period they were made for may be over. Everything loaded from
 * here must be verified again before it allows anything.
 */
internal class VenuePublicArtifactRecord(
    val bundleBytes: ByteArray,
    val handoffBytes: ByteArray,
    /** Shown to the person, such as the host of the bundle. Never fetched and never trusted. */
    val sourceDescription: String,
    val storedAtEpochMillis: Long,
    val refreshSource: VenueRefreshSource? = null,
)

/** Whether a pack is on this device. Says nothing about whether it still verifies. */
internal sealed interface SavedPackState {
    data object None : SavedPackState

    /** A file exists that could not be read, whether it was set aside or left in place. */
    data object Unreadable : SavedPackState

    data class Saved(val source: String, val storedAtEpochMillis: Long) : SavedPackState

    /** The pack is in memory and will be gone after a restart. */
    data class NotSaved(val source: String) : SavedPackState

    val hasPack: Boolean get() = this is Saved || this is NotSaved

    companion object {
        /**
         * A failed write still has a record, so NotSaved comes before Saved. Checked the
         * other way round, it would claim a save that did not happen.
         */
        fun resolve(
            record: VenuePublicArtifactRecord?,
            writeFailed: Boolean,
            writingSuspended: Boolean,
            quarantined: Boolean,
        ): SavedPackState = when {
            record != null && (writeFailed || writingSuspended) -> NotSaved(record.sourceDescription)
            record != null -> Saved(record.sourceDescription, record.storedAtEpochMillis)
            quarantined || writingSuspended -> Unreadable
            else -> None
        }
    }
}

/**
 * Keeps at most one [VenuePublicArtifactRecord], in one JSON file. A venue device broadcasts
 * one event at a time, and a history would invite restoring an older pack.
 *
 * [JsonRecordFileStore] judges, sets aside and replaces the file. It changes its records only
 * after a successful write, so this store holds the current pack itself: the person can still
 * use a pack that could not be saved, and [savedPack] says that it is not saved.
 *
 * Creating a store and [store] read and write the file, so call them off the main thread.
 * [record] and [savedPack] only read memory and can be called on any thread. Keep one store
 * for the life of the process: what is only in memory, and that writing stopped, is lost
 * with the instance.
 */
internal class VenuePublicArtifactStore(
    file: File,
    /** Replaced only by tests, to simulate a failed rename. */
    quarantine: (File) -> File = CorruptSnapshotQuarantine::quarantine,
) {
    private class Current(val record: VenuePublicArtifactRecord?, val writeFailed: Boolean)

    // Set while `files` opens the file, so it must be declared before it.
    private var quarantined = false
    private val files = JsonRecordFileStore(
        file = file,
        schemaVersion = SCHEMA_VERSION,
        toJson = ::toJson,
        fromJson = ::fromJson,
        quarantine = { damaged -> quarantine(damaged).also { quarantined = true } },
    )

    @Volatile
    private var current = Current(files.records.firstOrNull(), writeFailed = false)

    val record: VenuePublicArtifactRecord? get() = current.record

    val savedPack: SavedPackState
        get() = current.let {
            SavedPackState.resolve(it.record, it.writeFailed, files.isPersistenceSuspended, quarantined)
        }

    /** Replaces the pack in memory in any case, and in the file if it can. [savedPack] tells which. */
    @Synchronized
    fun store(record: VenuePublicArtifactRecord) {
        val writeFailed = try {
            // Does nothing while writing is suspended, which savedPack reports as well.
            if (files.records.isEmpty()) files.addRecord(record) else files.updateRecord({ true }) { record }
            false
        } catch (_: Exception) {
            true
        }
        current = Current(record, writeFailed)
    }

    companion object {
        private const val SCHEMA_VERSION = 1

        private val stores = mutableMapOf<File, VenuePublicArtifactStore>()

        /** One at a time and in order, so a screen that is opened anew sees what the last one saved. */
        val fileWork: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

        /** The one store of this process for [file]. The first call reads it, so call this on [fileWork]. */
        fun shared(file: File): VenuePublicArtifactStore = synchronized(stores) {
            stores.getOrPut(file.absoluteFile) { VenuePublicArtifactStore(file) }
        }

        fun defaultFile(filesDir: File): File = File(filesDir, "venue-public-artifact.json")

        private fun toJson(record: VenuePublicArtifactRecord): JsonObject = buildJsonObject {
            put("bundleBytes", record.bundleBytes.toBase64())
            put("handoffBytes", record.handoffBytes.toBase64())
            put("sourceDescription", record.sourceDescription)
            put("storedAt", record.storedAtEpochMillis)
            record.refreshSource?.let { source ->
                putJsonObject("refreshSource") {
                    put("bundleUrl", source.bundleUrl)
                    put("handoffBytes", source.handoffBytes.toBase64())
                }
            }
        }

        private fun fromJson(json: JsonObject) = VenuePublicArtifactRecord(
            bundleBytes = json.bytes("bundleBytes"),
            handoffBytes = json.bytes("handoffBytes"),
            sourceDescription = json.text("sourceDescription"),
            storedAtEpochMillis = json.getValue("storedAt").jsonPrimitive.long,
            refreshSource = json["refreshSource"]?.jsonObject?.let { source ->
                VenueRefreshSource(source.text("bundleUrl"), source.bytes("handoffBytes"))
            },
        )

        private fun ByteArray.toBase64(): String = Base64.getEncoder().encodeToString(this)

        private fun JsonObject.bytes(key: String): ByteArray = Base64.getDecoder().decode(text(key))

        /** Without the check, null would be read as the text "null", which is also valid base64. */
        private fun JsonObject.text(key: String): String {
            val value = getValue(key).jsonPrimitive
            require(value.isString)
            return value.content
        }
    }
}
