// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.backup

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.FrozenNoteFiles
import com.lavacrafter.notes.data.NoteFileSnapshots
import com.lavacrafter.notes.data.NoteLastSessionEntity
import com.lavacrafter.notes.data.WorkspaceEntity
import com.lavacrafter.notes.data.newLibraryUuid
import com.lavacrafter.notes.data.tasks.RoomTaskStore
import com.lavacrafter.notes.references.ObjectIdentity
import com.lavacrafter.notes.references.ObjectKinds
import com.lavacrafter.notes.tasks.domain.TaskDefaults
import com.lavacrafter.notes.workspace.WorkspaceBackupRemapper
import com.lavacrafter.notes.workspace.WorkspaceSnapshotCodec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalSerializationApi::class)
class NoteLibraryBackupService(
    private val context: Context,
    private val database: AppDatabase = AppDatabase.getDatabase(context),
    private val fileStore: NoteContentFileStore = NoteContentFileStore(context),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = { System.currentTimeMillis() },
    /** The app passes [com.lavacrafter.notes.data.NoteContentRepository], so notes are captured under their lock. */
    private val noteFiles: NoteFileSnapshots = NoteFileSnapshots.unguarded(fileStore),
) {
    private val noteDao = database.noteDao()
    private val workspaceDao = database.workspaceDao()
    private val taskStore = RoomTaskStore(database)

    fun suggestedFileName(): String {
        val formatter = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT)
        return "lavanote-backup-${formatter.format(Date(clock()))}.zip"
    }

    suspend fun exportTo(uri: Uri): NoteLibraryBackupExportResult = withContext(ioDispatcher) {
        val outputStream = requireNotNull(context.contentResolver.openOutputStream(uri)) {
            "Unable to open backup destination"
        }
        outputStream.use { stream -> exportTo(stream) }
    }

    suspend fun importFrom(uri: Uri): NoteLibraryBackupImportResult = withContext(ioDispatcher) {
        val inputStream = requireNotNull(context.contentResolver.openInputStream(uri)) {
            "Unable to open backup archive"
        }
        inputStream.use { stream -> importFrom(stream) }
    }

    suspend fun exportTo(outputStream: OutputStream): NoteLibraryBackupExportResult {
        // All metadata shares one Room read transaction. ZIP/file I/O happens only after it ends.
        val manifest = database.withTransaction {
            val folders = noteDao.getAllFoldersSnapshot()
            val notes = noteDao.getAllNotesSnapshot()
            val exportedNoteIds = notes.mapTo(hashSetOf()) { it.id }
            val pinnedWorkspaces = workspaceDao.getWorkspacesSnapshot().filter { it.isPinned }
            val noteLastSessions = workspaceDao.getNoteLastSessionsSnapshot().filter { it.noteId in exportedNoteIds }
            NoteLibraryBackupManifest(
                version = NOTE_LIBRARY_BACKUP_VERSION,
                exportedAt = clock(),
                folders = folders.map { folder ->
                    ArchivedFolder(
                        id = folder.id,
                        name = folder.name,
                        parentId = folder.parentId,
                        iconName = folder.iconName,
                        iconColor = folder.iconColor,
                        deletedAt = folder.deletedAt,
                        deletionBatchId = folder.deletionBatchId,
                        uuid = folder.uuid,
                    )
                },
                notes = notes.map { note ->
                    ArchivedNote(
                        id = note.id,
                        title = note.title,
                        folderId = note.folderId,
                        createdAt = note.createdAt,
                        deletedAt = note.deletedAt,
                        previewFileName = fileStore.previewFile(note.id)
                            .takeIf { it.exists() || note.previewPath != null }
                            ?.let { NOTE_LIBRARY_BACKUP_PREVIEW_FILE_NAME },
                        canvasWidth = note.canvasWidth,
                        canvasHeight = note.canvasHeight,
                        canvasPageHeight = note.canvasPageHeight,
                        deletionBatchId = note.deletionBatchId,
                        uuid = note.uuid,
                    )
                },
                pinnedWorkspaces = pinnedWorkspaces.map { ArchivedWorkspace(it.snapshotBlob) },
                noteLastSessions = noteLastSessions.map {
                    ArchivedNoteLastSession(it.noteId, it.stateBlob, it.updatedAtUtcMillis)
                },
                taskLibrary = taskStore.snapshot().toArchive(archivedTarget = archivedTargets(folders, notes)),
            )
        }

        var incompleteNoteCount = 0
        ZipOutputStream(BufferedOutputStream(outputStream)).use { zipOutputStream ->
            zipOutputStream.putNextEntry(ZipEntry(NOTE_LIBRARY_BACKUP_MANIFEST_ENTRY))
            zipOutputStream.write(ProtoBuf.encodeToByteArray(NoteLibraryBackupManifest.serializer(), manifest))
            zipOutputStream.closeEntry()

            // Each note is captured under its lock, then packed without holding it. Notes are
            // independent, so one at a time keeps the scratch space to a single note.
            manifest.notes.forEach { note ->
                // Still archived: when the disk fails, a backup elsewhere matters most.
                if (!noteFiles.trySaveStrokes(note.id)) incompleteNoteCount += 1
                noteFiles.readFrozenNoteFiles(note.id) { frozen ->
                    addFrozenNoteToZip(
                        zipOutputStream = zipOutputStream,
                        frozen = frozen,
                        relativePath = "$NOTE_LIBRARY_BACKUP_NOTES_ROOT/${note.id}",
                    )
                }
            }
        }

        return NoteLibraryBackupExportResult(
            folderCount = manifest.folders.size,
            noteCount = manifest.notes.size,
            taskCount = requireNotNull(manifest.taskLibrary).tasks.size,
            trashedFolderCount = manifest.folders.count { it.deletedAt != null },
            incompleteNoteCount = incompleteNoteCount,
        )
    }

    suspend fun importFrom(inputStream: InputStream): NoteLibraryBackupImportResult {
        val extractionRoot = File(context.cacheDir, "note-library-import-${UUID.randomUUID()}")
        val createdNoteIds = mutableListOf<Long>()
        extractionRoot.mkdirs()

        try {
            val manifest = extractArchive(inputStream = inputStream, extractionRoot = extractionRoot)
            validateLibrary(manifest)
            require(manifest.version < 3 || manifest.taskLibrary != null) { "Version 3 backup is missing task metadata" }
            require(manifest.version >= 3 || manifest.taskLibrary == null) { "Legacy backup contains unsupported task metadata" }
            val sourceTasks = manifest.taskLibrary?.toSnapshot()
            val extractedNotesRoot = File(extractionRoot, NOTE_LIBRARY_BACKUP_NOTES_ROOT)
            var importedFolderCount = 0
            var importedNoteCount = 0

            database.withTransaction {
                val localTasks = taskStore.snapshot()
                val restoreInitialConfiguration = localTasks == TaskDefaults.snapshot() &&
                    noteDao.getAllNotesSnapshot().isEmpty() && noteDao.getAllFoldersSnapshot().isEmpty() &&
                    workspaceDao.getWorkspacesSnapshot().isEmpty()
                val batchIds = (manifest.folders.mapNotNull { it.deletionBatchId } + manifest.notes.mapNotNull { it.deletionBatchId })
                    .distinct().associateWith { UUID.randomUUID().toString() }
                val folderIdMap = mutableMapOf<Long, Long>()
                val folderDepthMap = mutableMapOf<Long, Int>()
                val noteIdMap = mutableMapOf<Long, Long>()
                val targetIdentities = mutableMapOf<ObjectIdentity, ObjectIdentity>()
                val importedUuids = hashSetOf<String>()
                // Identities this device invalidated when their object was deleted for good. They stay invalidated, so
                // an object restored from a backup must not come back under one: its old links could not be reconnected.
                val invalidatedTargets = localTasks.references.filter { it.invalidated }.mapTo(hashSetOf()) { it.target }
                // An archived UUID is kept unless this device (or this import) already has it: importing the same
                // backup twice gives two copies, and the second must not take over the first one's identity.
                suspend fun uuidFor(archived: String?, kind: String, existsLocally: suspend (String) -> Boolean): String =
                    archived?.takeIf {
                        isCanonicalUuid(it) && it !in importedUuids && ObjectIdentity(kind, it) !in invalidatedTargets && !existsLocally(it)
                    }?.also(importedUuids::add) ?: newLibraryUuid()
                val remainingFolders = manifest.folders.associateBy { it.id }.toMutableMap()

                while (remainingFolders.isNotEmpty()) {
                    var insertedAny = false
                    for ((sourceId, folder) in remainingFolders.toMap()) {
                        val remappedParentId = folder.parentId?.let(folderIdMap::get)
                        if (folder.parentId != null && remappedParentId == null) {
                            continue
                        }
                        val folderDepth = folder.parentId?.let { folderDepthMap.getValue(it) + 1 } ?: 1
                        require(folderDepth <= 10) { "Backup folder hierarchy exceeds 10 levels." }
                        val trimmedFolderName = folder.name.trim()
                        require(trimmedFolderName.isNotBlank() && trimmedFolderName.codePointCount(0, trimmedFolderName.length) <= 30) {
                            "Backup folder name must contain 1 to 30 characters."
                        }
                        val uuid = uuidFor(folder.uuid, ObjectKinds.FOLDER, noteDao::folderUuidExists)
                        val newFolderId = noteDao.insertFolder(
                            FolderEntity(
                                uuid = uuid,
                                name = trimmedFolderName,
                                parentId = remappedParentId,
                                iconName = folder.iconName.takeIf { it.isNotBlank() } ?: "folder",
                                iconColor = folder.iconColor.takeIf { it.matches(Regex("#[0-9A-Fa-f]{6}")) } ?: "#1976D2",
                                deletedAt = folder.deletedAt,
                                deletionBatchId = folder.deletionBatchId?.let(batchIds::getValue),
                            )
                        )
                        folderIdMap[sourceId] = newFolderId
                        val identity = ObjectIdentity(ObjectKinds.FOLDER, uuid)
                        targetIdentities[ObjectIdentity(ObjectKinds.LEGACY_FOLDER, sourceId.toString())] = identity
                        folder.uuid?.let { targetIdentities[ObjectIdentity(ObjectKinds.FOLDER, it)] = identity }
                        folderDepthMap[sourceId] = folderDepth
                        remainingFolders.remove(sourceId)
                        importedFolderCount += 1
                        insertedAny = true
                    }

                    check(insertedAny) { "Backup folder hierarchy is invalid." }
                }

                manifest.notes.forEach { archivedNote ->
                    val remappedFolderId = archivedNote.folderId?.let { sourceFolderId ->
                        requireNotNull(folderIdMap[sourceFolderId]) {
                            "Backup note ${archivedNote.id} references missing folder $sourceFolderId."
                        }
                    }
                    val insertedNote = NoteEntity(
                        uuid = uuidFor(archivedNote.uuid, ObjectKinds.NOTE, noteDao::noteUuidExists),
                        title = archivedNote.title,
                        folderId = remappedFolderId,
                        createdAt = archivedNote.createdAt,
                        deletedAt = archivedNote.deletedAt,
                        previewPath = null,
                        canvasWidth = archivedNote.canvasWidth,
                        canvasHeight = archivedNote.canvasHeight,
                        canvasPageHeight = archivedNote.canvasPageHeight,
                        deletionBatchId = archivedNote.deletionBatchId?.let(batchIds::getValue),
                    )
                    val newNoteId = noteDao.insertNote(insertedNote)
                    createdNoteIds += newNoteId
                    noteIdMap[archivedNote.id] = newNoteId
                    val identity = ObjectIdentity(ObjectKinds.NOTE, insertedNote.uuid)
                    targetIdentities[ObjectIdentity(ObjectKinds.LEGACY_NOTE, archivedNote.id.toString())] = identity
                    archivedNote.uuid?.let { targetIdentities[ObjectIdentity(ObjectKinds.NOTE, it)] = identity }

                    val archivedNoteDir = File(extractedNotesRoot, archivedNote.id.toString())
                    if (archivedNoteDir.exists()) {
                        copyDirectoryContents(
                            sourceDir = archivedNoteDir,
                            targetDir = fileStore.ensureNoteDir(newNoteId),
                        )
                    }

                    val previewPath = archivedNote.previewFileName
                        ?.takeIf { it == NOTE_LIBRARY_BACKUP_PREVIEW_FILE_NAME }
                        ?.let { fileStore.previewFile(newNoteId) }
                        ?.takeIf { it.exists() }
                        ?.absolutePath

                    if (previewPath != null) {
                        noteDao.updateNote(insertedNote.copy(id = newNoteId, previewPath = previewPath))
                    }

                    importedNoteCount += 1
                }

                if (sourceTasks != null) taskStore.transaction { current ->
                    // Current target adapters. Future kinds add their identities here without
                    // rewriting task relation merging or interpreting an attachment as a note ID.
                    TaskBackupMerger.merge(current, sourceTasks, restoreInitialConfiguration, targetIdentities) to Unit
                }

                manifest.pinnedWorkspaces.forEach { archived ->
                    val source = WorkspaceSnapshotCodec.decode(archived.snapshotBlob) ?: return@forEach
                    val remapped = WorkspaceBackupRemapper.remap(source, noteIdMap) ?: return@forEach
                    workspaceDao.upsertWorkspace(
                        WorkspaceEntity(
                            workspaceId = remapped.workspaceId.value,
                            name = remapped.metadata.name,
                            isPinned = true,
                            createdAtUtcMillis = remapped.metadata.createdAtUtcMillis,
                            updatedAtUtcMillis = remapped.metadata.updatedAtUtcMillis,
                            lastActivatedAtUtcMillis = remapped.metadata.lastActivatedAtUtcMillis,
                            orderKey = remapped.workspaceOrderKey,
                            snapshotBlob = WorkspaceSnapshotCodec.encode(remapped),
                            foregroundDirty = false,
                        )
                    )
                }
                manifest.noteLastSessions.forEach { archived ->
                    val newNoteId = noteIdMap[archived.noteId] ?: return@forEach
                    workspaceDao.upsertNoteLastSession(
                        NoteLastSessionEntity(newNoteId, archived.updatedAtUtcMillis, archived.stateBlob)
                    )
                }
            }

            return NoteLibraryBackupImportResult(
                folderCount = importedFolderCount,
                noteCount = importedNoteCount,
                taskCount = sourceTasks?.tasks?.size ?: 0,
                trashedFolderCount = manifest.folders.count { it.deletedAt != null },
            )
        } catch (throwable: Throwable) {
            createdNoteIds.forEach { id ->
                runCatching { fileStore.deleteNoteFiles(id) }.exceptionOrNull()?.let(throwable::addSuppressed)
            }
            throw throwable
        } finally {
            extractionRoot.deleteRecursively()
        }
    }

    /**
     * Inside the archive a reference names an exported note or folder by its archive ID as `note.v1` / `folder.v1`,
     * the form every backup version uses; a target that is not exported keeps its identity.
     */
    private fun archivedTargets(folders: List<FolderEntity>, notes: List<NoteEntity>): (ObjectIdentity) -> ObjectIdentity {
        val archived = notes.associate { ObjectIdentity(ObjectKinds.NOTE, it.uuid) to ObjectIdentity(ObjectKinds.LEGACY_NOTE, it.id.toString()) } +
            folders.associate { ObjectIdentity(ObjectKinds.FOLDER, it.uuid) to ObjectIdentity(ObjectKinds.LEGACY_FOLDER, it.id.toString()) }
        return { target -> archived[target] ?: target }
    }

    /** Only the form this app writes; anything else in an archive is replaced by a new UUID on import. */
    private fun isCanonicalUuid(value: String): Boolean =
        runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

    private fun validateLibrary(manifest: NoteLibraryBackupManifest) {
        require(manifest.folders.map { it.id }.distinct().size == manifest.folders.size) { "Duplicate backup folder ID" }
        require(manifest.notes.map { it.id }.distinct().size == manifest.notes.size) { "Duplicate backup note ID" }
        require(manifest.folders.all { it.id > 0 } && manifest.notes.all { it.id > 0 }) { "Invalid backup library ID" }
        val folders = manifest.folders.associateBy { it.id }
        manifest.folders.forEach { folder ->
            require(folder.deletionBatchId == null || (folder.deletedAt != null && folder.deletionBatchId.isNotBlank())) {
                "Invalid folder deletion batch"
            }
            val seen = mutableSetOf<Long>()
            var current: ArchivedFolder? = folder
            while (current != null) {
                require(seen.add(current.id) && seen.size <= 10) { "Backup folder hierarchy is cyclic or exceeds 10 levels" }
                current = current.parentId?.let { requireNotNull(folders[it]) { "Backup folder hierarchy is invalid" } }
            }
            require(folder.deletedAt != null || folder.parentId?.let { folders.getValue(it).deletedAt } == null) {
                "Active folder inside deleted folder"
            }
        }
        manifest.notes.forEach { note ->
            val folder = note.folderId?.let {
                requireNotNull(folders[it]) { "Backup note ${note.id} references missing folder $it." }
            }
            require(note.deletedAt != null || folder?.deletedAt == null) { "Active note inside deleted folder" }
            require(note.deletionBatchId == null || (note.deletedAt != null && note.deletionBatchId.isNotBlank())) {
                "Invalid note deletion batch"
            }
        }
    }

    private fun extractArchive(inputStream: InputStream, extractionRoot: File): NoteLibraryBackupManifest {
        var manifestBytes: ByteArray? = null

        ZipInputStream(BufferedInputStream(inputStream)).use { zipInputStream ->
            while (true) {
                val entry = zipInputStream.nextEntry ?: break
                val entryName = entry.name
                when {
                    entryName == NOTE_LIBRARY_BACKUP_MANIFEST_ENTRY -> {
                        check(manifestBytes == null) { "Backup archive contains multiple manifests." }
                        manifestBytes = zipInputStream.readBytes()
                    }
                    entryName.startsWith("$NOTE_LIBRARY_BACKUP_NOTES_ROOT/") -> {
                        val target = resolveZipTarget(root = extractionRoot, relativeEntryPath = entryName)
                        if (entry.isDirectory) {
                            target.mkdirs()
                        } else {
                            target.parentFile?.mkdirs()
                            FileOutputStream(target).use { fileOutputStream ->
                                zipInputStream.copyTo(fileOutputStream)
                            }
                        }
                    }
                }
                zipInputStream.closeEntry()
            }
        }

        val manifest = requireNotNull(manifestBytes) { "Backup archive is missing a manifest." }
        return ProtoBuf.decodeFromByteArray(NoteLibraryBackupManifest.serializer(), manifest).also {
            require(it.version in 1..NOTE_LIBRARY_BACKUP_VERSION) {
                "Unsupported backup version ${it.version}."
            }
        }
    }

    /** Same entries as the directory tree had: files, plus a `dir/` entry for each empty directory. */
    private fun addFrozenNoteToZip(
        zipOutputStream: ZipOutputStream,
        frozen: FrozenNoteFiles,
        relativePath: String,
    ) {
        if (frozen.entries.isEmpty()) {
            zipOutputStream.putNextEntry(ZipEntry("${relativePath.trimEnd('/')}/"))
            zipOutputStream.closeEntry()
            return
        }
        frozen.entries.sortedBy { it.path }.forEach { entry ->
            if (entry is FrozenNoteFiles.Entry.EmptyDirectory) {
                zipOutputStream.putNextEntry(ZipEntry("$relativePath/${entry.path}/"))
            } else {
                zipOutputStream.putNextEntry(ZipEntry("$relativePath/${entry.path}"))
                frozen.open(entry).use { input -> input.copyTo(zipOutputStream) }
            }
            zipOutputStream.closeEntry()
        }
    }

    private fun copyDirectoryContents(sourceDir: File, targetDir: File) {
        targetDir.mkdirs()
        sourceDir.listFiles().orEmpty().forEach { child ->
            val target = File(targetDir, child.name)
            if (child.isDirectory) {
                copyDirectoryContents(child, target)
            } else {
                child.copyTo(target, overwrite = true)
            }
        }
    }

    private fun resolveZipTarget(root: File, relativeEntryPath: String): File {
        require(!relativeEntryPath.startsWith("/")) { "Invalid archive entry: $relativeEntryPath" }
        require(relativeEntryPath.split('/').none { it == "." || it == ".." }) {
            "Invalid archive entry: $relativeEntryPath"
        }
        val normalizedRoot = root.canonicalFile
        val normalizedTarget = File(normalizedRoot, relativeEntryPath).canonicalFile
        require(
            normalizedTarget.path == normalizedRoot.path ||
                normalizedTarget.path.startsWith(normalizedRoot.path + File.separator)
        ) {
            "Invalid archive entry: $relativeEntryPath"
        }
        return normalizedTarget
    }
}
