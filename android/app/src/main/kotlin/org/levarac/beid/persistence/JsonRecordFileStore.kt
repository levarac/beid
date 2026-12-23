package org.levarac.beid.persistence

import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Native storage boundary for a flat list of records, one JSON file, no
 * server call — the shape [BindingRecordStore]/[SelfProofRecordStore] both
 * need, factored out to keep the atomic-write mechanics in one place.
 * Mirrors the *pattern* of iOS's `BindingRecordStore`/`SelfProofStore`
 * (`RecordSchemaEnvelope`'s `{"schemaVersion":N,"records":[...]}` envelope,
 * flat JSON, `.atomic` write).
 *
 * Opening an existing file judges it in this order:
 * 1. Empty, not valid UTF-8 (the bytes are decoded strictly, so a broken byte
 *    inside a string is damage, not a replacement character), or not valid
 *    JSON: damaged. kotlinx's tree parser accepts unquoted
 *    values of any text (`garbage`, `01`, `NaN`) as primitives, so after parsing
 *    every unquoted primitive must be `true`, `false`, `null` or match the JSON
 *    number grammar. Quoted keys and end of input are enforced by the parser
 *    itself (checked against kotlinx-serialization-json 1.9.0).
 * 2. `schemaVersion` is an integer other than [schemaVersion]: written by
 *    another app version, not damaged, whatever else the file contains.
 * 3. Anything else that does not decode completely (not an object, a missing
 *    or non-integer `schemaVersion`, `records` missing or not an array, one
 *    record that [fromJson] rejects): damaged.
 *
 * A damaged file is moved aside by [CorruptSnapshotQuarantine], as iOS's
 * `CorruptStoreQuarantine` does, and the store starts empty and writable.
 * A file that cannot be read (an I/O error), a file from another version and
 * a damaged file that cannot be moved all stay in place and suspend saving
 * ([isPersistenceSuspended]): overwriting bytes this instance never captured
 * is the data-destruction bug class iOS's own comments describe (beid#135).
 * Only opening moves a file; [readBackRecordMatching] only reads. A store
 * opened with `readOnly` never moves or prunes anything and never saves: it
 * reads what it can, and [isPersistenceSuspended] is always `true`. A file is
 * treated as absent only when reading it failed and `Files.notExists` confirms
 * it; every other failure to read, including a [SecurityException], stops saving.
 *
 * Lock order: the caller's [StoreWriteSerialization] (for checkpoint stores the
 * session file lock), then this instance's own lock, then the path lock. The
 * path lock is the innermost and a leaf: reading, moving a damaged file aside
 * and [save] all run under it, and nothing inside it takes another lock
 * (`fromJson`, `toJson` and the quarantine are pure file work). So another
 * instance on the same path, such as a second store opened only to read, can
 * never move a file that a writer has just replaced with a good one, and two
 * openers cannot both try to move the same damaged file. The lock is chosen by
 * the canonical path of the parent folder plus the file name (the absolute path
 * when that cannot be resolved), so a symbolic link to the folder shares it.
 * Locks are striped by that key, so unrelated files rarely wait for each other;
 * two paths sharing a stripe only wait, they cannot deadlock because no thread
 * holds two.
 *
 * Uses `kotlinx-serialization-json`'s `JsonObject`/`JsonElement` tree API
 * directly (no `@Serializable` data classes, no
 * `kotlin("plugin.serialization")` compiler plugin) — the same style
 * already established in this repo by `shared/`'s `EtherscanRestAdapter.kt`
 * and friends, extended to `:app`.
 */
internal class JsonRecordFileStore<T>(
    private val file: File,
    private val schemaVersion: Int,
    private val toJson: (T) -> JsonObject,
    private val fromJson: (JsonObject) -> T,
    /** Moves a damaged file aside; replaced only by tests to simulate a failed rename. */
    private val quarantine: (File) -> File = CorruptSnapshotQuarantine::quarantine,
    /** Names the store in log lines; a file name that carries a proof id must not be passed here. */
    private val logName: String = file.name,
    /** Reads only: never moves or prunes a file and never saves. For observers that must not change what they observe. */
    private val readOnly: Boolean = false,
) {
    internal var serialization: StoreWriteSerialization = DirectStoreWrites
    private val lock = Any()

    var records: List<T> = emptyList()
        private set

    /**
     * Set when an existing file could not be read, is from another version,
     * or is damaged and could not be moved aside. [addRecord] becomes a no-op
     * while this is `true` — saving would overwrite bytes this instance never
     * actually captured into [records].
     */
    var isPersistenceSuspended: Boolean = false
        private set

    private val pathLock: Any = pathLockFor(file)

    init {
        synchronized(lock) { load() }
    }

    fun addRecord(record: T) = serialization.serialized {
        synchronized(lock) {
            if (isPersistenceSuspended) return@synchronized
            val updated = records + record
            save(updated)
            records = updated
        }
    }

    fun recordMatching(predicate: (T) -> Boolean): T? = records.firstOrNull(predicate)

    /**
     * Replaces the first record matching [predicate] with [transform]'s
     * result and persists it. No-op (returns `false`) if no record matches,
     * or if [isPersistenceSuspended] — saving would overwrite bytes this
     * instance never actually captured.
     */
    fun updateRecord(predicate: (T) -> Boolean, transform: (T) -> T): Boolean = serialization.serialized {
        synchronized(lock) {
            if (isPersistenceSuspended) return@synchronized false
            val index = records.indexOfFirst(predicate)
            if (index == -1) return@synchronized false
            val updated = records.toMutableList().also { it[index] = transform(it[index]) }
            save(updated)
            records = updated
            true
        }
    }

    /** Reads durable bytes without replacing this process owner's cached records. */
    fun readBackRecordMatching(predicate: (T) -> Boolean): T? = synchronized(lock) {
        if (isPersistenceSuspended) {
            null
        } else {
            (readFile() as? FileRead.Loaded<T>)?.records?.singleOrNull(predicate)
        }
    }

    private fun load() {
        synchronized(pathLock) { open() }
    }

    private fun open() {
        val read = readFile()
        if (readOnly) {
            records = (read as? FileRead.Loaded<T>)?.records.orEmpty()
            isPersistenceSuspended = true
            return
        }
        when (read) {
            is FileRead.Loaded -> {
                records = read.records
            }
            is FileRead.Damaged -> {
                records = emptyList()
                try {
                    quarantine(file)
                    log("Moved aside a damaged record file (${read.reason}): $logName")
                } catch (error: Exception) {
                    isPersistenceSuspended = true
                    log(
                        "Stopped saving: a damaged record file could not be moved aside " +
                            "(${error.javaClass.simpleName}): $logName",
                    )
                }
            }
            is FileRead.OtherVersion -> {
                isPersistenceSuspended = true
                log("Stopped saving: the record file is from another version: $logName")
            }
            is FileRead.Unreadable -> {
                isPersistenceSuspended = true
                log(
                    "Stopped saving: the record file could not be read " +
                        "(${read.error.javaClass.simpleName}): $logName",
                )
            }
        }
    }

    /** Reads and judges the file without changing it. */
    private fun readFile(): FileRead<T> {
        val bytes = try {
            file.readBytes()
        } catch (error: IOException) {
            // Only a confirmed absence is a missing file. A failed check, a
            // permission error or a directory is not damage and never leads to a move.
            return if (isConfirmedMissing()) FileRead.Loaded(emptyList()) else FileRead.Unreadable(error)
        } catch (error: SecurityException) {
            return FileRead.Unreadable(error)
        }
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            return FileRead.Damaged("not valid UTF-8")
        }
        val root = try {
            Json.parseToJsonElement(text)
        } catch (_: IllegalArgumentException) {
            return FileRead.Damaged("empty or not valid JSON")
        }
        if (!hasOnlyStrictJsonText(text)) {
            return FileRead.Damaged("not valid JSON")
        }
        val envelope = root as? JsonObject
        val version = (envelope?.get("schemaVersion") as? JsonPrimitive)
            ?.takeIf { !it.isString && INTEGER_LITERAL.matches(it.content) }
        if (version != null && BigInteger(version.content) != BigInteger.valueOf(schemaVersion.toLong())) {
            return FileRead.OtherVersion
        }
        if (envelope == null || version == null) {
            return FileRead.Damaged("not an object with an integer schemaVersion")
        }
        val rows = envelope["records"] as? JsonArray
            ?: return FileRead.Damaged("records missing or not an array")
        val decoded = try {
            rows.map { fromJson(it.jsonObject) }
        } catch (_: Exception) {
            return FileRead.Damaged("a record could not be decoded")
        }
        return FileRead.Loaded(decoded)
    }

    private fun isConfirmedMissing(): Boolean = try {
        Files.notExists(file.toPath())
    } catch (_: Exception) {
        false
    }

    /**
     * The parser is more lenient than JSON. It accepts any unquoted text as a
     * value, hides it when the same name follows again, reads on after the end of
     * an array, and accepts a raw control character inside a string. The last one
     * matters after a power loss: a block of zero bytes that starts inside one
     * string and ends inside another is taken as one string, the records in
     * between are gone, and the rest still decodes.
     * This only looks at what the parser lets through, so call it after parsing.
     */
    private fun hasOnlyStrictJsonText(text: String): Boolean {
        var index = 0
        // The last character or value that is not white space. The text starts like after a comma.
        var before = ','
        while (index < text.length) {
            val character = text[index]
            if (character !in "}]:, \t\n\r" && before !in "{[:,") return false
            if (character !in " \t\n\r") before = character
            when (character) {
                '"' -> {
                    index++
                    while (index < text.length && text[index] != '"') {
                        if (text[index] < ' ') return false
                        // The escaped character never ends the string.
                        index += if (text[index] == '\\') 2 else 1
                    }
                    index++
                }
                in JSON_BETWEEN_VALUES -> index++
                else -> {
                    val start = index
                    while (index < text.length && text[index] != '"' && text[index] !in JSON_BETWEEN_VALUES) index++
                    if (!JSON_LITERAL.matches(text.substring(start, index))) return false
                }
            }
        }
        return true
    }

    private fun log(message: String) {
        try {
            Log.w(LOG_TAG, message)
        } catch (_: RuntimeException) {
            // android.util.Log is unavailable in plain JVM tests.
        }
    }

    private sealed interface FileRead<out R> {
        class Loaded<R>(val records: List<R>) : FileRead<R>
        class Damaged(val reason: String) : FileRead<Nothing>
        object OtherVersion : FileRead<Nothing>
        class Unreadable(val error: Exception) : FileRead<Nothing>
    }

    // Publish memory only after the atomic durable write succeeds. A failed
    // write must leave retries reading the last persisted state.
    private fun save(updated: List<T>) {
        synchronized(pathLock) { saveLocked(updated) }
    }

    private fun saveLocked(updated: List<T>) {
        val root = buildJsonObject {
            put("schemaVersion", schemaVersion)
            putJsonArray("records") { updated.forEach { record -> add(toJson(record)) } }
        }
        val text = root.toString()

        val parent = file.absoluteFile.parentFile
            ?: throw IOException("No parent directory for ${file.path}")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Unable to create directory ${parent.path}")
        }

        val temporary = File.createTempFile("${file.name}.", ".tmp", parent)
        try {
            FileOutputStream(temporary).use { output ->
                output.write(text.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            try {
                Files.move(
                    temporary.toPath(),
                    file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (error: AtomicMoveNotSupportedException) {
                throw IOException("Record store does not support atomic replacement", error)
            }
        } finally {
            if (temporary.exists()) {
                temporary.delete()
            }
        }
    }

    private companion object {
        const val LOG_TAG = "BeidRecordStore"
        const val JSON_BETWEEN_VALUES = "{}[]:, \t\n\r"
        val INTEGER_LITERAL = Regex("-?(0|[1-9][0-9]*)")
        val JSON_LITERAL = Regex("true|false|null|-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

        private val pathLocks = Array(64) { Any() }

        fun pathLockFor(file: File): Any {
            val absolute = file.absoluteFile
            val key = try {
                File(requireNotNull(absolute.parentFile).canonicalFile, absolute.name).path
            } catch (_: Exception) {
                absolute.normalize().path
            }
            return pathLocks[(key.hashCode() and Int.MAX_VALUE) % pathLocks.size]
        }
    }
}
