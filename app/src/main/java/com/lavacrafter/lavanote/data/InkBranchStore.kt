package com.lavacrafter.notes.data

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.LinkedHashMap
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

@OptIn(ExperimentalSerializationApi::class)
class InkBranchStore(
    private val fileStore: NoteContentFileStore,
    private val proto: ProtoBuf,
) {
    private companion object {
        const val TAG = "InkBranchStore"
    }
    private val mutexByNote = mutableMapOf<Long, Mutex>()

    private fun mutexFor(noteId: Long): Mutex = synchronized(mutexByNote) {
        mutexByNote.getOrPut(noteId) { Mutex() }
    }

    suspend fun ensureBranches(noteId: Long): List<InkBranchMeta> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            ensureBranchesLocked(noteId)
        }
    }

    suspend fun activeBranchId(noteId: Long): String = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            ensureBranchesLocked(noteId).firstOrNull { it.active }?.branchId ?: DEFAULT_INK_BRANCH_ID
        }
    }

    suspend fun setActiveBranch(noteId: Long, branchId: String): List<InkBranchMeta> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val existingBranches = ensureBranchesLocked(noteId)
            if (existingBranches.none { it.branchId == branchId }) {
                return@withLock existingBranches
            }
            val now = System.currentTimeMillis()
            val updatedBranches = normalizeInkBranches(
                existingBranches.map { branch ->
                    if (branch.branchId == branchId) {
                        branch.copy(active = true, updatedAt = now)
                    } else {
                        branch.copy(active = false)
                    }
                },
                now = now,
            )
            writeInkBranchSnapshotAtomically(
                branchesFile = fileStore.branchesFile(noteId),
                snapshot = InkBranchSnapshot(branches = updatedBranches),
            )
            updatedBranches
        }
    }

    suspend fun createBranchDraft(noteId: Long, name: String): InkBranchMeta = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            createBranchDraftLocked(noteId, name)
        }
    }

    suspend fun commitCreatedBranch(noteId: Long, created: InkBranchMeta): InkBranchMeta = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            commitCreatedBranchLocked(noteId, created)
        }
    }

    suspend fun renameBranch(noteId: Long, branchId: String, name: String): List<InkBranchMeta> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val existingBranches = ensureBranchesLocked(noteId)
            val updatedBranches = renameInkBranches(existingBranches, branchId, name, System.currentTimeMillis())
            if (updatedBranches == existingBranches) {
                return@withLock existingBranches
            }
            writeInkBranchSnapshotAtomically(
                branchesFile = fileStore.branchesFile(noteId),
                snapshot = InkBranchSnapshot(branches = updatedBranches),
            )
            updatedBranches
        }
    }

    suspend fun deleteBranch(noteId: Long, branchId: String): InkBranchDeleteResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val existingBranches = ensureBranchesLocked(noteId)
            val deleteResult = deleteInkBranches(existingBranches, branchId, System.currentTimeMillis())
            if (deleteResult.deletedBranchId == null) {
                return@withLock deleteResult
            }
            writeInkBranchSnapshotAtomically(
                branchesFile = fileStore.branchesFile(noteId),
                snapshot = InkBranchSnapshot(branches = deleteResult.branches),
            )
            deleteResult
        }
    }

    private fun createBranchDraftLocked(noteId: Long, name: String): InkBranchMeta {
        val existingBranches = ensureBranchesLocked(noteId)
        val now = System.currentTimeMillis()
        val resolvedName = name.trim().ifBlank { "Branch ${existingBranches.size + 1}" }
        val created = InkBranchMeta(
            branchId = "branch_${UUID.randomUUID()}",
            name = resolvedName,
            createdAt = now,
            updatedAt = now,
            active = true,
        )
        fileStore.ensureBranchDir(noteId, created.branchId)
        return created
    }

    private fun commitCreatedBranchLocked(noteId: Long, created: InkBranchMeta): InkBranchMeta {
        val existingBranches = ensureBranchesLocked(noteId)
        val now = System.currentTimeMillis()
        val updatedBranches = normalizeInkBranches(
            existingBranches.map { it.copy(active = false) } + created,
            now = now,
        )
        writeInkBranchSnapshotAtomically(
            branchesFile = fileStore.branchesFile(noteId),
            snapshot = InkBranchSnapshot(branches = updatedBranches),
        )
        return updatedBranches.first { it.branchId == created.branchId }
    }

    private fun ensureBranchesLocked(noteId: Long): List<InkBranchMeta> {
        val branchesFile = fileStore.branchesFile(noteId)
        val loadedBranches = readInkBranchSnapshot(noteId)?.branches.orEmpty()
        val now = System.currentTimeMillis()
        val normalizedBranches = normalizeInkBranches(loadedBranches, now)

        if (!branchesFile.exists() || loadedBranches != normalizedBranches) {
            fileStore.ensureNoteDir(noteId)
            writeInkBranchSnapshotAtomically(
                branchesFile = branchesFile,
                snapshot = InkBranchSnapshot(branches = normalizedBranches),
            )
        }

        normalizedBranches.forEach { branch ->
            fileStore.ensureBranchDir(noteId, branch.branchId)
        }
        return normalizedBranches
    }

    private fun readInkBranchSnapshot(noteId: Long): InkBranchSnapshot? {
        val branchesFile = fileStore.branchesFile(noteId)
        if (!branchesFile.exists()) {
            return null
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(branchesFile))).use { input ->
                val bytes = input.readBytes()
                proto.decodeFromByteArray(InkBranchSnapshot.serializer(), bytes)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "readInkBranchSnapshot failed noteId=$noteId", t)
            null
        }
    }

    private fun normalizeInkBranches(
        branches: List<InkBranchMeta>,
        now: Long,
    ): List<InkBranchMeta> {
        val deduped = LinkedHashMap<String, InkBranchMeta>()
        branches.forEach { branch ->
            val id = branch.branchId.trim()
            if (id.isBlank()) {
                return@forEach
            }
            if (!deduped.containsKey(id)) {
                val defaultName = if (id == DEFAULT_INK_BRANCH_ID) "Main" else "Branch ${deduped.size + 1}"
                deduped[id] = branch.copy(
                    branchId = id,
                    name = branch.name.trim().ifBlank { defaultName },
                    createdAt = branch.createdAt.takeIf { it > 0L } ?: now,
                    updatedAt = branch.updatedAt.takeIf { it > 0L } ?: now,
                )
            }
        }

        if (deduped.isEmpty()) {
            return listOf(defaultInkBranch(now))
        }

        val orderedBranches = deduped.values.toList()
        val activeId = orderedBranches.firstOrNull { it.active }?.branchId ?: orderedBranches.first().branchId
        return orderedBranches.map { branch ->
            branch.copy(active = branch.branchId == activeId)
        }
    }

    private fun writeInkBranchSnapshotAtomically(branchesFile: File, snapshot: InkBranchSnapshot) {
        val parentFile = branchesFile.parentFile ?: throw IOException("ink branch file missing parent directory")
        parentFile.mkdirs()
        val tempFile = File(parentFile, "branches.bin.tmp")
        val backupFile = File(parentFile, "branches.bin.bak")

        if (backupFile.exists() && !backupFile.delete()) {
            throw IOException("Unable to clear stale ink branch backup")
        }

        GZIPOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { outputStream ->
            outputStream.write(proto.encodeToByteArray(InkBranchSnapshot.serializer(), snapshot))
            outputStream.flush()
        }

        var replacedSnapshot = false
        try {
            if (branchesFile.exists() && !branchesFile.renameTo(backupFile)) {
                throw IOException("Unable to back up existing ink branch snapshot")
            }
            if (!tempFile.renameTo(branchesFile)) {
                throw IOException("Unable to replace ink branch snapshot")
            }
            replacedSnapshot = true
        } catch (exception: Exception) {
            if (exception is java.util.concurrent.CancellationException) {
                throw exception
            }
            if (replacedSnapshot) {
                branchesFile.delete()
                if (backupFile.exists()) {
                    backupFile.renameTo(branchesFile)
                }
            }
            throw exception
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
            if (backupFile.exists() && replacedSnapshot) {
                backupFile.delete()
            }
        }
    }
}

internal fun renameInkBranches(
    branches: List<InkBranchMeta>,
    branchId: String,
    name: String,
    now: Long,
): List<InkBranchMeta> {
    val trimmedName = name.trim()
    if (trimmedName.isBlank()) {
        return branches
    }
    var changed = false
    val updatedBranches = branches.map { branch ->
        if (branch.branchId != branchId) {
            branch
        } else if (branch.name == trimmedName) {
            branch
        } else {
            changed = true
            branch.copy(name = trimmedName, updatedAt = now)
        }
    }
    return if (changed) updatedBranches else branches
}

internal fun deleteInkBranches(
    branches: List<InkBranchMeta>,
    branchId: String,
    now: Long,
): InkBranchDeleteResult {
    val existingIndex = branches.indexOfFirst { it.branchId == branchId }
    val currentActiveBranchId = branches.firstOrNull { it.active }?.branchId ?: DEFAULT_INK_BRANCH_ID
    if (existingIndex < 0 || branches.size <= 1) {
        return InkBranchDeleteResult(
            branches = branches,
            deletedBranchId = null,
            activeBranchId = currentActiveBranchId,
        )
    }

    val deletingActive = branches[existingIndex].active
    val remainingBranches = branches.filterIndexed { index, _ -> index != existingIndex }
    val fallbackActiveBranchId = if (!deletingActive) {
        currentActiveBranchId
    } else {
        remainingBranches.getOrNull(existingIndex - 1)?.branchId
            ?: remainingBranches.getOrNull(existingIndex)?.branchId
            ?: DEFAULT_INK_BRANCH_ID
    }

    val updatedBranches = remainingBranches.map { branch ->
        when {
            branch.branchId == fallbackActiveBranchId && deletingActive -> branch.copy(active = true, updatedAt = now)
            branch.branchId == fallbackActiveBranchId -> branch.copy(active = true)
            else -> branch.copy(active = false)
        }
    }

    return InkBranchDeleteResult(
        branches = updatedBranches,
        deletedBranchId = branchId,
        activeBranchId = fallbackActiveBranchId,
    )
}
