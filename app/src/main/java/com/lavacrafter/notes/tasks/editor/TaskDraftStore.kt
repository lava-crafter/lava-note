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
import kotlinx.serialization.json.Json

interface TaskDraftStore {
    suspend fun load(sessionId: String): TaskEditorSession?
    suspend fun save(session: TaskEditorSession)
    suspend fun clear(sessionId: String, throughRevision: Long)
}

/** Atomic, versioned, draft-only files under noBackupFilesDir; never formal queries or library ZIPs. */
class FileTaskDraftStore(private val directory: File) : TaskDraftStore {
    private class Coordination {
        val mutex = Mutex()
        val clearedThrough = mutableMapOf<String, Long>()
    }
    companion object {
        // AppContainer is recreated with an Activity. Accepted old writes must share the new store's clear fence.
        private val coordinators = mutableMapOf<String, Coordination>()
    }
    private val coordination = synchronized(coordinators) { coordinators.getOrPut(directory.canonicalPath) { Coordination() } }
    private val mutex get() = coordination.mutex
    private val clearedThrough get() = coordination.clearedThrough
    private val json = Json { encodeDefaults = true }
    private fun file(id: String): File {
        require(id.isNotBlank())
        val name = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
        return File(directory, "$name.json")
    }
    private fun read(id: String): TaskEditorSession? {
        val file = file(id)
        val text = try { AtomicFile(file).openRead().bufferedReader().use { it.readText() } }
            catch (missing: FileNotFoundException) {
                if (file.exists() || File(file.path + ".bak").exists()) throw missing
                return null
            }
        return json.decodeFromString<TaskEditorSession>(text).also {
            require(it.schemaVersion == 1) { "Unsupported task draft version: ${it.schemaVersion}" }
            require(it.sessionId == id && it.creationId.isNotBlank() && it.revision >= 0) { "Invalid task draft identity/revision" }
        }
    }
    override suspend fun load(sessionId: String) = withContext(Dispatchers.IO) { mutex.withLock { read(sessionId) } }
    override suspend fun save(session: TaskEditorSession) = withContext(NonCancellable + Dispatchers.IO) {
        mutex.withLock {
            require(session.schemaVersion == 1 && session.revision >= 0 && session.creationId.isNotBlank()) { "Invalid task draft version/identity/revision" }
            if (session.revision <= (clearedThrough[session.sessionId] ?: -1)) return@withLock
            if ((read(session.sessionId)?.revision ?: -1) > session.revision) return@withLock
            if (!directory.exists() && !directory.mkdirs()) throw IOException("Cannot create task draft directory")
            val atomic = AtomicFile(file(session.sessionId))
            val output = atomic.startWrite()
            try {
                output.write(json.encodeToString(session).toByteArray(Charsets.UTF_8))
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
}
