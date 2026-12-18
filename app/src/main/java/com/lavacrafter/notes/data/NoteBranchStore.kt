// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.File
import java.io.IOException
import java.util.LinkedHashMap
import java.util.UUID

/**
 * The branch registry, `branches.bin`. Which branch is active is a property of the device: every
 * list this returns takes it from [localActiveBranches] when that names an existing branch. The
 * registry's own `activeBranchId` is still written, as the default for a note without a local entry
 * (a restored backup, a copied note) and for older versions.
 */
@OptIn(ExperimentalSerializationApi::class)
class NoteBranchStore(
    private val fileStore: NoteContentFileStore,
    private val proto: ProtoBuf,
    /** Null: the registry's active branch is the only one. */
    private val localActiveBranches: LocalActiveBranches? = null,
) {
    private companion object {
        const val TAG = "NoteBranchStore"
    }
    private val snapshots = RecoverableCompressedSnapshotStore(proto)
    private val mutexByNote = mutableMapOf<Long, Mutex>()

    private fun mutexFor(noteId: Long): Mutex = synchronized(mutexByNote) {
        mutexByNote.getOrPut(noteId) { Mutex() }
    }

    suspend fun ensureBranches(noteId: Long): List<NoteBranchMeta> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            withLocalActiveBranch(noteId, ensureBranchesLocked(noteId))
        }
    }

    suspend fun activeBranchId(noteId: Long): String = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            withLocalActiveBranch(noteId, ensureBranchesLocked(noteId)).firstOrNull { it.isActive }?.branchId ?: DEFAULT_NOTE_BRANCH_ID
        }
    }

    suspend fun setActiveBranch(noteId: Long, branchId: String): List<NoteBranchMeta> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val existingBranches = ensureBranchesLocked(noteId)
            if (existingBranches.none { it.branchId == branchId }) {
                return@withLock withLocalActiveBranch(noteId, existingBranches)
            }
            // Panes call this on every interaction start: neither file is written when it already agrees.
            if (existingBranches.firstOrNull { it.isActive }?.branchId == branchId) {
                localActiveBranches?.set(noteId, branchId)
                return@withLock existingBranches
            }
            val now = System.currentTimeMillis()
            val updatedBranches = normalizeNoteBranches(
                existingBranches.map { branch ->
                    if (branch.branchId == branchId) {
                        branch.copy(isActive = true, updatedAt = now)
                    } else {
                        branch.copy(isActive = false)
                    }
                },
                now = now,
            )
            writeNoteBranchSnapshotAtomically(
                branchesFile = fileStore.branchesFile(noteId),
                snapshot = NoteBranchSnapshot(activeBranchId = branchId, branches = updatedBranches),
            )
            localActiveBranches?.set(noteId, branchId)
            updatedBranches
        }
    }

    suspend fun createBranchDraft(noteId: Long, displayName: String, sourceBranchId: String? = null): NoteBranchMeta = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            createBranchDraftLocked(noteId, displayName, sourceBranchId)
        }
    }

    suspend fun commitCreatedBranch(noteId: Long, created: NoteBranchMeta): NoteBranchMeta = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            commitCreatedBranchLocked(noteId, created)
        }
    }

    suspend fun renameBranch(noteId: Long, branchId: String, displayName: String): List<NoteBranchMeta> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val existingBranches = ensureBranchesLocked(noteId)
            val updatedBranches = renameNoteBranches(existingBranches, branchId, displayName, System.currentTimeMillis())
            if (updatedBranches == existingBranches) {
                return@withLock withLocalActiveBranch(noteId, existingBranches)
            }
            writeNoteBranchSnapshotAtomically(
                branchesFile = fileStore.branchesFile(noteId),
                snapshot = NoteBranchSnapshot(
                    activeBranchId = updatedBranches.first { it.isActive }.branchId,
                    branches = updatedBranches,
                ),
            )
            withLocalActiveBranch(noteId, updatedBranches)
        }
    }

    suspend fun deleteBranch(noteId: Long, branchId: String): NoteBranchDeleteResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            // The local active branch decides whether the deleted one was active.
            val existingBranches = withLocalActiveBranch(noteId, ensureBranchesLocked(noteId))
            val deleteResult = deleteNoteBranches(existingBranches, branchId, System.currentTimeMillis())
            if (deleteResult.deletedBranchId == null) {
                return@withLock deleteResult
            }
            writeNoteBranchSnapshotAtomically(
                branchesFile = fileStore.branchesFile(noteId),
                snapshot = NoteBranchSnapshot(
                    activeBranchId = deleteResult.activeBranchId,
                    branches = deleteResult.branches,
                ),
            )
            localActiveBranches?.set(noteId, deleteResult.activeBranchId)
            deleteResult
        }
    }

    private fun createBranchDraftLocked(noteId: Long, displayName: String, sourceBranchId: String?): NoteBranchMeta {
        val existingBranches = ensureBranchesLocked(noteId)
        val now = System.currentTimeMillis()
        val resolvedName = displayName.trim().ifBlank { "Branch ${existingBranches.size + 1}" }
        val created = NoteBranchMeta(
            branchId = "branch_${UUID.randomUUID()}",
            displayName = resolvedName,
            createdAt = now,
            updatedAt = now,
            sourceBranchId = sourceBranchId,
            isActive = true,
        )
        fileStore.ensureBranchDir(noteId, created.branchId)
        return created
    }

    private suspend fun commitCreatedBranchLocked(noteId: Long, created: NoteBranchMeta): NoteBranchMeta {
        val existingBranches = ensureBranchesLocked(noteId)
        val now = System.currentTimeMillis()
        val updatedBranches = normalizeNoteBranches(
            existingBranches.map { it.copy(isActive = false) } + created,
            now = now,
        )
        writeNoteBranchSnapshotAtomically(
            branchesFile = fileStore.branchesFile(noteId),
            snapshot = NoteBranchSnapshot(activeBranchId = created.branchId, branches = updatedBranches),
        )
        localActiveBranches?.set(noteId, created.branchId)
        return updatedBranches.first { it.branchId == created.branchId }
    }

    /**
     * The branches [ensureBranches] would return, read without writing; null when it
     * would write: no registry, one that needs normalizing, a missing branch directory, or one it
     * cannot read (then [ensureBranches] reports it).
     */
    suspend fun readBranchesWithoutWrite(noteId: Long): List<NoteBranchMeta>? {
        if (!fileStore.branchesFile(noteId).exists()) return null
        val loaded = try {
            readNoteBranchSnapshot(noteId)
        } catch (failure: IOException) {
            null
        } ?: return null
        val normalized = normalizeNoteBranches(loaded.branches, System.currentTimeMillis(), loaded.activeBranchId)
        if (loaded.branches != normalized) return null
        if (normalized.any { !fileStore.branchDir(noteId, it.branchId).isDirectory }) return null
        return withLocalActiveBranch(noteId, normalized)
    }

    /** Applied to what the registry holds, after normalizing, so it never causes a registry write. */
    private suspend fun withLocalActiveBranch(noteId: Long, branches: List<NoteBranchMeta>): List<NoteBranchMeta> {
        val local = localActiveBranches?.get(noteId) ?: return branches
        if (branches.none { it.branchId == local }) return branches
        return branches.map { it.copy(isActive = it.branchId == local) }
    }

    private fun ensureBranchesLocked(noteId: Long): List<NoteBranchMeta> {
        val branchesFile = fileStore.branchesFile(noteId)
        val loadedSnapshot = readNoteBranchSnapshot(noteId)
        val loadedBranches = loadedSnapshot?.branches.orEmpty()
        val now = System.currentTimeMillis()
        val recoveredBranches = if (loadedSnapshot == null && !branchesFile.exists()) {
            rebuildRegistryFromBranchDirectories(noteId, now)
        } else {
            null
        }
        val normalizedBranches = normalizeNoteBranches(
            branches = recoveredBranches ?: loadedBranches,
            now = now,
            preferredActiveBranchId = loadedSnapshot?.activeBranchId,
        )

        if (!branchesFile.exists() || loadedBranches != normalizedBranches) {
            fileStore.ensureNoteDir(noteId)
            writeNoteBranchSnapshotAtomically(
                branchesFile = branchesFile,
                snapshot = NoteBranchSnapshot(
                    activeBranchId = normalizedBranches.first { it.isActive }.branchId,
                    branches = normalizedBranches,
                ),
            )
        }

        normalizedBranches.forEach { branch ->
            fileStore.ensureBranchDir(noteId, branch.branchId)
        }
        return normalizedBranches
    }

    /** Rebuild only a registry that was lost, never a branch whose content is suspect. */
    private fun rebuildRegistryFromBranchDirectories(noteId: Long, now: Long): List<NoteBranchMeta>? {
        val branchIds = fileStore.existingBranchIds(noteId)
        if (branchIds.isEmpty()) {
            return emptyList()
        }
        branchIds.forEach { branchId ->
            // A page store's manifest says the branch is one; reading it is left to the branch's own reads.
            if (fileStore.branchPageManifestFile(noteId, branchId).isFile) return@forEach
            when (val pages = snapshots.read(
                fileStore.branchPageContentFile(noteId, branchId),
                PageContentSnapshot.serializer(),
                PageContentSnapshot::version,
                setOf(2),
            )) {
                is SnapshotReadResult.Present -> if (pages.value.entries.isEmpty() || pages.value.entries.any { it.pageId <= 0L }) {
                    throw IOException("Invalid page snapshot while rebuilding branch registry noteId=$noteId branchId=$branchId")
                }
                else -> throw IOException("Cannot rebuild branch registry from unreadable page snapshot noteId=$noteId branchId=$branchId")
            }
        }
        return branchIds.mapIndexed { index, branchId ->
            NoteBranchMeta(
                branchId = branchId,
                displayName = if (branchId == DEFAULT_NOTE_BRANCH_ID) "Main" else "Branch ${index + 1}",
                createdAt = now,
                updatedAt = now,
                isActive = index == 0,
            )
        }
    }

    private fun readNoteBranchSnapshot(noteId: Long): NoteBranchSnapshot? {
        val branchesFile = fileStore.branchesFile(noteId)
        return when (val result = snapshots.read(branchesFile, NoteBranchSnapshot.serializer(), NoteBranchSnapshot::version, setOf(2))) {
            is SnapshotReadResult.Present -> result.value
            SnapshotReadResult.Missing -> null
            is SnapshotReadResult.UnsupportedVersion -> throw IOException("Unsupported note branch version=${result.version} noteId=$noteId")
            is SnapshotReadResult.Unreadable -> throw IOException("Unreadable note branch registry noteId=$noteId", result.cause)
        }
    }

    private fun normalizeNoteBranches(
        branches: List<NoteBranchMeta>,
        now: Long,
        preferredActiveBranchId: String? = null,
    ): List<NoteBranchMeta> {
        val deduped = LinkedHashMap<String, NoteBranchMeta>()
        branches.forEach { branch ->
            val id = branch.branchId.trim()
            if (id.isBlank()) {
                return@forEach
            }
            if (!deduped.containsKey(id)) {
                val defaultName = if (id == DEFAULT_NOTE_BRANCH_ID) "Main" else "Branch ${deduped.size + 1}"
                deduped[id] = branch.copy(
                    branchId = id,
                    displayName = branch.displayName.trim().ifBlank { defaultName },
                    createdAt = branch.createdAt.takeIf { it > 0L } ?: now,
                    updatedAt = branch.updatedAt.takeIf { it > 0L } ?: now,
                )
            }
        }

        if (deduped.isEmpty()) {
            return listOf(defaultNoteBranch(now))
        }

        val orderedBranches = deduped.values.toList()
        val activeId = preferredActiveBranchId?.takeIf { id -> orderedBranches.any { it.branchId == id } }
            ?: orderedBranches.firstOrNull { it.isActive }?.branchId
            ?: orderedBranches.first().branchId
        return orderedBranches.map { branch ->
            branch.copy(isActive = branch.branchId == activeId)
        }
    }

    private fun writeNoteBranchSnapshotAtomically(branchesFile: File, snapshot: NoteBranchSnapshot) {
        snapshots.write(branchesFile, NoteBranchSnapshot.serializer(), snapshot)
    }
}

internal fun renameNoteBranches(
    branches: List<NoteBranchMeta>,
    branchId: String,
    name: String,
    now: Long,
): List<NoteBranchMeta> {
    val trimmedName = name.trim()
    if (trimmedName.isBlank()) {
        return branches
    }
    var changed = false
    val updatedBranches = branches.map { branch ->
        if (branch.branchId != branchId) {
            branch
        } else if (branch.displayName == trimmedName) {
            branch
        } else {
            changed = true
            branch.copy(displayName = trimmedName, updatedAt = now)
        }
    }
    return if (changed) updatedBranches else branches
}

internal fun deleteNoteBranches(
    branches: List<NoteBranchMeta>,
    branchId: String,
    now: Long,
): NoteBranchDeleteResult {
    val existingIndex = branches.indexOfFirst { it.branchId == branchId }
    val currentActiveBranchId = branches.firstOrNull { it.isActive }?.branchId ?: DEFAULT_NOTE_BRANCH_ID
    if (existingIndex < 0 || branches.size <= 1) {
        return NoteBranchDeleteResult(
            branches = branches,
            deletedBranchId = null,
            activeBranchId = currentActiveBranchId,
        )
    }

    val deletingActive = branches[existingIndex].isActive
    val remainingBranches = branches.filterIndexed { index, _ -> index != existingIndex }
    val fallbackActiveBranchId = if (!deletingActive) {
        currentActiveBranchId
    } else {
        remainingBranches.getOrNull(existingIndex - 1)?.branchId
            ?: remainingBranches.getOrNull(existingIndex)?.branchId
            ?: DEFAULT_NOTE_BRANCH_ID
    }

    val updatedBranches = remainingBranches.map { branch ->
        when {
            branch.branchId == fallbackActiveBranchId && deletingActive -> branch.copy(isActive = true, updatedAt = now)
            branch.branchId == fallbackActiveBranchId -> branch.copy(isActive = true)
            else -> branch.copy(isActive = false)
        }
    }

    return NoteBranchDeleteResult(
        branches = updatedBranches,
        deletedBranchId = branchId,
        activeBranchId = fallbackActiveBranchId,
    )
}
