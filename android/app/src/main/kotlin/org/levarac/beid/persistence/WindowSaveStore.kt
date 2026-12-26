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
import kotlinx.serialization.json.putJsonArray
import org.levarac.beid.shared.report.WindowSaveTally

/** Owned by the process's accumulator. A missing file means no known counts. */
internal class WindowSaveStore(private val directory: File) {
    private val recordings = mutableMapOf<UUID, WindowSaveTally>()
    private val unreadable = mutableSetOf<UUID>()

    private fun file(proofId: UUID) = directory.resolve("$proofId.json")

    private fun load(proofId: UUID): WindowSaveTally? {
        recordings[proofId]?.let { return it }
        val file = file(proofId)
        if (!directory.isDirectory || Files.notExists(file.toPath())) return null
        return try {
            val row = Json.parseToJsonElement(file.readText()).jsonObject
            WindowSaveTally().also { tally ->
                for (key in listOf("saved", "failed")) {
                    row.getValue(key).jsonArray.forEach {
                        tally.record(UUID.fromString(it.jsonPrimitive.content).toString(), saved = key == "saved")
                    }
                }
                recordings[proofId] = tally
            }
        } catch (_: Exception) {
            unreadable.add(proofId)
            null
        }
    }

    @Synchronized
    fun counts(proofId: UUID): Pair<Int, Int>? = load(proofId)?.let { it.savedCount to it.failedCount }

    @Synchronized
    fun record(proofId: UUID, windowId: UUID, saved: Boolean) {
        val tally = load(proofId) ?: WindowSaveTally().also { recordings[proofId] = it }
        tally.record(windowId.toString(), saved)
        if (proofId in unreadable) return
        val row = buildJsonObject {
            putJsonArray("saved") { repeat(tally.savedCount) { add(tally.savedAt(it)) } }
            putJsonArray("failed") { repeat(tally.failedCount) { add(tally.failedAt(it)) } }
        }
        try {
            directory.mkdirs()
            DurableFiles.replace(file(proofId), row.toString().encodeToByteArray())
        } catch (_: IOException) {
            // Keep the counts in memory. The next update writes the whole recording.
        }
    }

    companion object {
        fun defaultDirectory(filesDir: File): File = filesDir.resolve("window-saves-v1")
    }
}
