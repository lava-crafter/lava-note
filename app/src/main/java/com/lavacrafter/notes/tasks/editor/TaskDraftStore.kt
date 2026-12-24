// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks.editor

import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.tasks.domain.TaskLinkRoles
import com.lavacrafter.notes.tasks.domain.TaskSnapshot
import com.lavacrafter.notes.tasks.domain.TextFormat
import com.lavacrafter.notes.tasks.domain.editorPlace

interface TaskDraftStore {
    suspend fun load(sessionId: String): TaskEditorSession?
    /**
     * [excluding] holds sessions owned by live editors, which must never be handed to another editor. With [library], a
     * draft whose board or column is not in it any more is found where its task would be created ([editorPlace]).
     */
    suspend fun recover(taskId: String?, boardId: String?, prefillTarget: ObjectIdentity?,
        columnKey: String? = null, excluding: Set<String> = emptySet(), library: TaskSnapshot? = null): TaskEditorSession?
    suspend fun save(session: TaskEditorSession)
    suspend fun clear(sessionId: String, throughRevision: Long)
    /**
     * Deletes drafts whose files were last modified at or before [cutoffMillis]; returns how many drafts were removed.
     * Sessions held by open editors are kept; [liveSessions] is read under the store lock. Drafts with unsaved edits expire
     * like any other, as Trash does.
     */
    suspend fun purgeOlderThan(cutoffMillis: Long, liveSessions: () -> Set<String> = { emptySet() }): Int
}

/**
 * Atomic, versioned, draft-only files under noBackupFilesDir; never formal queries or library ZIPs.
 *
 * Drafts are not part of the database upgrade, so [upgradeIdentity] brings every target identity read from one
 * (valid links and the prefill target) up to date, as the upgrade did for stored references.
 */
class FileTaskDraftStore(
    private val directory: File,
    private val upgradeIdentity: suspend (ObjectIdentity) -> ObjectIdentity = { it },
) : TaskDraftStore {
    private class Coordination {
        val mutex = Mutex()
        val clearedThrough = mutableMapOf<String, Long>()
    }
    companion object {
        private val coordinators = mutableMapOf<String, Coordination>()
    }
    private val coordination = synchronized(coordinators) { coordinators.getOrPut(directory.canonicalPath) { Coordination() } }
    private val mutex get() = coordination.mutex
    private val clearedThrough get() = coordination.clearedThrough
    private val json = Json { encodeDefaults = true }
    private fun legacyValues(element: JsonElement): JsonElement {
        if (element == JsonNull) return element
        val fields = element.jsonObject
        fields["descriptionFormat"]?.jsonPrimitive?.content?.let { TextFormat.valueOf(it) }
        val enabled = fields["materialsEnabled"] ?: JsonPrimitive(
            fields["materials"]?.jsonPrimitive?.content.orEmpty().isNotEmpty() ||
                fields["links"]?.jsonArray.orEmpty().any { it.jsonObject["role"]?.jsonPrimitive?.content == TaskLinkRoles.MATERIAL },
        )
        return JsonObject(fields + ("materialsEnabled" to enabled) + ("descriptionFormat" to JsonPrimitive(TextFormat.MARKDOWN.name)))
    }
    private fun file(id: String): File {
        require(id.isNotBlank())
        val name = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
        return File(directory, "$name.json")
    }
    private suspend fun read(id: String): TaskEditorSession? {
        val file = file(id)
        return decode(file, missingIsNull = true)?.also {
            require(it.sessionId == id && it.creationId.isNotBlank() && it.revision >= 0) { "Invalid task draft identity/revision" }
        }
    }
    private suspend fun decode(file: File, missingIsNull: Boolean): TaskEditorSession? {
        val text = try { AtomicFile(file).openRead().bufferedReader().use { it.readText() } }
            catch (missing: FileNotFoundException) {
                if (missingIsNull && !file.exists() && !File(file.path + ".bak").exists()) return null
                throw missing
            }
        val fields = json.parseToJsonElement(text).jsonObject
        val compatible = JsonObject(fields + ("value" to legacyValues(fields.getValue("value"))) +
            fields["baseline"]?.let { mapOf("baseline" to legacyValues(it)) }.orEmpty())
        return json.decodeFromJsonElement<TaskEditorSession>(compatible).also {
            require(it.schemaVersion == 1) { "Unsupported task draft version: ${it.schemaVersion}" }
        }.withCurrentIdentities()
    }
    private suspend fun TaskEditorSession.withCurrentIdentities(): TaskEditorSession {
        // Like the upgrade, an invalidated link is left alone: its local ID may belong to another object by now.
        suspend fun TaskEditValues.upgraded() = copy(links = links.map { if (it.invalidated) it else it.copy(target = upgradeIdentity(it.target)) })
        return copy(baseline = baseline?.upgraded(), value = value.upgraded(), prefillTarget = prefillTarget?.let { upgradeIdentity(it) })
    }
    /** An uncreated task has no baseline, so any draft of it counts; an existing task's draft counts once it differs from the baseline. */
    private val TaskEditorSession.isDirty get() = baseline == null || value != baseline
    override suspend fun load(sessionId: String) = withContext(Dispatchers.IO) { mutex.withLock { read(sessionId) } }
    override suspend fun recover(taskId: String?, boardId: String?, prefillTarget: ObjectIdentity?,
        columnKey: String?, excluding: Set<String>, library: TaskSnapshot?) = withContext(Dispatchers.IO) {
        fun place(board: String?, column: String?) = library?.editorPlace(board, column) ?: (board to column)
        mutex.withLock {
            directory.listFiles().orEmpty().map { File(it.path.removeSuffix(".bak")) }
                .filter { it.extension == "json" }.distinctBy { it.path }
                .sortedByDescending { maxOf(it.lastModified(), File(it.path + ".bak").lastModified()) }
                .firstNotNullOfOrNull { candidate ->
                    // An unreadable draft of some other context must not block every editor; load() still reports it to its owner.
                    val candidateSession = try {
                        val fields = AtomicFile(candidate).openRead().bufferedReader().use { json.parseToJsonElement(it.readText()).jsonObject }
                        fun text(key: String) = fields[key]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content
                        val candidatePrefill = fields["prefillTarget"]?.takeUnless { it == JsonNull }
                            ?.let { upgradeIdentity(json.decodeFromJsonElement<ObjectIdentity>(it)) }
                        text("sessionId")?.takeIf { text("taskId") == taskId && (taskId != null ||
                            (place(text("boardId"), text("columnKey")) == place(boardId, columnKey) && candidatePrefill == prefillTarget)) }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                    if (candidateSession != null && candidateSession !in excluding)
                        read(candidateSession)?.takeIf { it.isDirty } else null
                }
        }
    }
    override suspend fun save(session: TaskEditorSession) = withContext(NonCancellable + Dispatchers.IO) {
        mutex.withLock {
            require(session.schemaVersion == 1 && session.revision >= 0 && session.creationId.isNotBlank()) { "Invalid task draft version/identity/revision" }
            if (session.revision <= (clearedThrough[session.sessionId] ?: -1)) return@withLock
            if ((read(session.sessionId)?.revision ?: -1) > session.revision) return@withLock
            if (!directory.exists() && !directory.mkdirs()) throw IOException("Cannot create task draft directory")
            val atomic = AtomicFile(file(session.sessionId))
            val output = atomic.startWrite()
            try {
                val normalized = session.copy(
                    baseline = session.baseline?.copy(descriptionFormat = TextFormat.MARKDOWN),
                    value = session.value.copy(descriptionFormat = TextFormat.MARKDOWN),
                )
                output.write(json.encodeToString(normalized).toByteArray(Charsets.UTF_8))
                atomic.finishWrite(output)
            } catch (failure: Throwable) { atomic.failWrite(output); throw failure }
        }
    }
    override suspend fun clear(sessionId: String, throughRevision: Long) = withContext(NonCancellable + Dispatchers.IO) {
        mutex.withLock {
            clearedThrough[sessionId] = maxOf(clearedThrough[sessionId] ?: -1, throughRevision)
            // Don't erase an edit that raced a completed save/discard of an older revision.
            val file = file(sessionId)
            val latest = try { read(sessionId) } catch (failure: Exception) {
                if (throughRevision != Long.MAX_VALUE) throw failure else null
            }
            if (latest != null && latest.revision > throughRevision) return@withLock
            AtomicFile(file).delete()
            if (listOf(file, File(file.path + ".bak"), File(file.path + ".new")).any { it.exists() })
                throw IOException("Task draft could not be removed")
        }
    }
    override suspend fun purgeOlderThan(cutoffMillis: Long, liveSessions: () -> Set<String>) = withContext(NonCancellable + Dispatchers.IO) {
        mutex.withLock {
            val live = liveSessions().mapTo(mutableSetOf()) { file(it).path }
            directory.listFiles().orEmpty().groupBy { it.path.removeSuffix(".bak").removeSuffix(".new") }
                .filter { (path, files) -> path !in live && files.maxOf { it.lastModified() } <= cutoffMillis }
                .count { (_, files) -> files.map { it.delete() || !it.exists() }.all { it } }
        }
    }
}
