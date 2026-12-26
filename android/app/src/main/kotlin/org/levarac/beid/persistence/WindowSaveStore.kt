package org.levarac.beid.persistence

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.levarac.beid.shared.report.WindowSaveTally

/** Owned by the process's accumulator. A missing file means no known counts. */
internal class WindowSaveStore(private val directory: File) {
    private class Recording {
        val tally = WindowSaveTally()
        var pending: String? = null
    }

    private val recordings = mutableMapOf<UUID, Recording>()
    private val unreadable = mutableSetOf<UUID>()
    private val dirty = mutableSetOf<UUID>()

    private fun file(proofId: UUID) = directory.resolve("$proofId.json")

    private fun load(proofId: UUID): Recording? {
        recordings[proofId]?.let { return it }
        val file = file(proofId)
        if (!directory.isDirectory || Files.notExists(file.toPath())) return null
        return try {
            val row = Json.parseToJsonElement(file.readText()).jsonObject
            Recording().also { recording ->
                for (key in listOf("saved", "failed")) {
                    row.getValue(key).jsonArray.forEach {
                        recording.tally.record(UUID.fromString(it.jsonPrimitive.content).toString(), saved = key == "saved")
                    }
                }
                recording.pending = row["pending"]?.let { UUID.fromString(it.jsonPrimitive.content).toString() }
                recordings[proofId] = recording
            }
        } catch (_: Exception) {
            unreadable.add(proofId)
            null
        }
    }

    @Synchronized
    fun counts(proofId: UUID): Pair<Int, Int>? = load(proofId)?.tally?.let { it.savedCount to it.failedCount }

    /** Bind the window before the first artifact write. A pending ID counts as neither outcome. */
    @Synchronized
    fun begin(proofId: UUID, windowId: UUID) {
        val recording = load(proofId) ?: Recording().also { recordings[proofId] = it }
        recording.pending = windowId.toString()
        persist(proofId, recording)
    }

    @Synchronized
    fun record(proofId: UUID, windowId: UUID, saved: Boolean) {
        val recording = load(proofId) ?: Recording().also { recordings[proofId] = it }
        recording.tally.record(windowId.toString(), saved)
        if (recording.pending == windowId.toString()) recording.pending = null
        persist(proofId, recording)
    }

    /**
     * Only repair an ID already associated with this recording in the tally.
     * This works without a report link and never assigns partial counts to an
     * older recording. Only launch recovery reads past sessions from disk.
     */
    @Synchronized
    fun recover(saved: Set<String>, onLaunch: Boolean = false) {
        if (saved.isEmpty()) return
        val ids = recordings.keys.toMutableSet()
        if (onLaunch) {
            directory.listFiles().orEmpty().filter { it.extension == "json" }.mapNotNullTo(ids) {
                runCatching { UUID.fromString(it.nameWithoutExtension) }.getOrNull()
            }
        }
        for (proofId in ids) {
            val cached = proofId in recordings
            val recording = load(proofId) ?: continue
            val tally = recording.tally
            val recovered = (0 until tally.failedCount).mapNotNull(tally::failedAt).filter { it in saved }.toMutableList()
            recording.pending?.takeIf { it in saved }?.let {
                recovered.add(it)
                recording.pending = null
            }
            if (recovered.isNotEmpty()) {
                recovered.forEach { tally.record(it, saved = true) }
                persist(proofId, recording)
            }
            if (!cached && proofId !in dirty) recordings.remove(proofId)
        }
    }

    @Synchronized
    fun retryWrites() {
        dirty.toList().forEach { id -> recordings[id]?.let { persist(id, it) } }
    }

    private fun persist(proofId: UUID, recording: Recording) {
        if (proofId in unreadable) return
        val tally = recording.tally
        val row = buildJsonObject {
            putJsonArray("saved") { repeat(tally.savedCount) { add(tally.savedAt(it)) } }
            putJsonArray("failed") { repeat(tally.failedCount) { add(tally.failedAt(it)) } }
            recording.pending?.let { put("pending", it) }
        }
        try {
            directory.mkdirs()
            DurableFiles.replace(file(proofId), row.toString().encodeToByteArray())
            dirty.remove(proofId)
        } catch (_: IOException) {
            dirty.add(proofId)
        }
    }

    companion object {
        fun defaultDirectory(filesDir: File): File = filesDir.resolve("window-saves-v1")
    }
}
