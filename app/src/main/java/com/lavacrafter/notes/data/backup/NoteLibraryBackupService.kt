package com.lavacrafter.notes.data.backup

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.data.MathSourceSnapshotStore
import com.lavacrafter.notes.data.RecoverableCompressedSnapshotStore
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteEntity
import com.lavacrafter.notes.data.NoteLastSessionEntity
import com.lavacrafter.notes.data.WorkspaceEntity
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
import java.io.FileInputStream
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
                    )
                },
                pinnedWorkspaces = pinnedWorkspaces.map { ArchivedWorkspace(it.snapshotBlob) },
                noteLastSessions = noteLastSessions.map {
                    ArchivedNoteLastSession(it.noteId, it.stateBlob, it.updatedAtUtcMillis)
                },
                taskLibrary = taskStore.snapshot().toArchive(),
            )
        }

        ZipOutputStream(BufferedOutputStream(outputStream)).use { zipOutputStream ->
            zipOutputStream.putNextEntry(ZipEntry(NOTE_LIBRARY_BACKUP_MANIFEST_ENTRY))
            zipOutputStream.write(ProtoBuf.encodeToByteArray(NoteLibraryBackupManifest.serializer(), manifest))
            zipOutputStream.closeEntry()

            manifest.notes.forEach { note ->
                val sourceDir = fileStore.noteDir(note.id)
                if (sourceDir.exists()) {
                    MathSourceSnapshotStore(ProtoBuf).transaction(fileStore.mathSnapshotFile(note.id)) {
                        addFileTreeToZip(
                            zipOutputStream = zipOutputStream,
                            source = sourceDir,
                            relativePath = "$NOTE_LIBRARY_BACKUP_NOTES_ROOT/${note.id}",
                        )
                    }
                }
            }
        }

        return NoteLibraryBackupExportResult(
            folderCount = manifest.folders.size,
            noteCount = manifest.notes.size,
            taskCount = requireNotNull(manifest.taskLibrary).tasks.size,
            trashedFolderCount = manifest.folders.count { it.deletedAt != null },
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
            require(manifest.version == 3 || manifest.taskLibrary == null) { "Legacy backup contains unsupported task metadata" }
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
                        val newFolderId = noteDao.insertFolder(
                            FolderEntity(
                                name = trimmedFolderName,
                                parentId = remappedParentId,
                                iconName = folder.iconName.takeIf { it.isNotBlank() } ?: "folder",
                                iconColor = folder.iconColor.takeIf { it.matches(Regex("#[0-9A-Fa-f]{6}")) } ?: "#1976D2",
                                deletedAt = folder.deletedAt,
                                deletionBatchId = folder.deletionBatchId?.let(batchIds::getValue),
                            )
                        )
                        folderIdMap[sourceId] = newFolderId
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
                    val newNoteId = noteDao.insertNote(
                        NoteEntity(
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
                    )
                    createdNoteIds += newNoteId
                    noteIdMap[archivedNote.id] = newNoteId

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
                        noteDao.updateNote(
                            NoteEntity(
                                id = newNoteId,
                                title = archivedNote.title,
                                folderId = remappedFolderId,
                                createdAt = archivedNote.createdAt,
                                deletedAt = archivedNote.deletedAt,
                                previewPath = previewPath,
                                canvasWidth = archivedNote.canvasWidth,
                                canvasHeight = archivedNote.canvasHeight,
                                canvasPageHeight = archivedNote.canvasPageHeight,
                                deletionBatchId = archivedNote.deletionBatchId?.let(batchIds::getValue),
                            )
                        )
                    }

                    importedNoteCount += 1
                }

                if (sourceTasks != null) taskStore.transaction { current ->
                    // Current target adapters. Future kinds add their identities here without
                    // rewriting task relation merging or interpreting an attachment as a note ID.
                    val targetIdentities = noteIdMap.map { (old, fresh) ->
                        ObjectIdentity(ObjectKinds.NOTE, old.toString()) to ObjectIdentity(ObjectKinds.NOTE, fresh.toString())
                    }.toMap() + folderIdMap.map { (old, fresh) ->
                        ObjectIdentity(ObjectKinds.FOLDER, old.toString()) to ObjectIdentity(ObjectKinds.FOLDER, fresh.toString())
                    }.toMap()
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

    private fun addFileTreeToZip(
        zipOutputStream: ZipOutputStream,
        source: File,
        relativePath: String,
    ) {
        if (source.isDirectory) {
            recoverMathSnapshots(source)
            val children = source.listFiles().orEmpty()
            if (children.isEmpty()) {
                zipOutputStream.putNextEntry(ZipEntry("${relativePath.trimEnd('/')}/"))
                zipOutputStream.closeEntry()
                return
            }
            children.sortedBy { it.name }.forEach { child ->
                addFileTreeToZip(
                    zipOutputStream = zipOutputStream,
                    source = child,
                    relativePath = "$relativePath/${child.name}",
                )
            }
            return
        }

        val mathNames = setOf("math_snapshot.bin", "note_math_embeds.bin")
        val atomicMathNames = mathNames + setOf("math_snapshot.bin.v7-original", "math_snapshot.bin.v8-original")
        if (atomicMathNames.any { source.name in setOf("$it.new", "$it.tmp", "$it.bak") }) return
        fun copyFile() {
            zipOutputStream.putNextEntry(ZipEntry(relativePath))
            FileInputStream(source).use { it.copyTo(zipOutputStream) }
            zipOutputStream.closeEntry()
        }
        if (source.name in mathNames) RecoverableCompressedSnapshotStore(ProtoBuf).transaction(source, ::copyFile)
        else copyFile()
    }

    /**
     * Review H7: recovery copies are not archived (below), so a math snapshot left only as one (a process
     * death in a write) is first restored the way the app's next read would, under the store's lock.
     */
    private fun recoverMathSnapshots(directory: File) {
        val store = RecoverableCompressedSnapshotStore(ProtoBuf)
        for (name in setOf("math_snapshot.bin", "note_math_embeds.bin")) {
            val primary = File(directory, name)
            if (listOf(".new", ".tmp", ".bak").none { File(directory, name + it).isFile }) continue
            store.transaction(primary) {
                store.read(primary, com.lavacrafter.notes.data.MathSnapshot.serializer(),
                    com.lavacrafter.notes.data.MathSnapshot::version, setOf(7, 8, 9, 10, 11, 12))
            }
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
