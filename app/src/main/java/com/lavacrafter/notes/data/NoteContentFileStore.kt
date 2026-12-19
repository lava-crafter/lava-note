// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import java.io.File
import java.io.IOException

class NoteContentFileStore(
    private val context: Context,
    private val notesRootOverride: File? = null,
) {
    private val notesRoot: File
        get() = notesRootOverride ?: File(context.filesDir, "notes")

    fun noteDir(noteId: Long): File = File(notesRoot, noteId.toString())

    fun branchesFile(noteId: Long): File = File(noteDir(noteId), "branches.bin")

    fun branchesDir(noteId: Long): File = File(noteDir(noteId), "branches")

    /** Existing branch directories are data, not a request to create a branch. */
    fun existingBranchIds(noteId: Long): List<String> {
        return branchesDir(noteId).listFiles().orEmpty()
            .filter { it.isDirectory }
            .map { it.name }
            .sorted()
    }

    fun branchDir(noteId: Long, branchId: String): File {
        return File(branchesDir(noteId), branchId.sanitizePathSegment())
    }

    fun branchSnapshotFile(noteId: Long, branchId: String): File {
        return File(branchDir(noteId, branchId), "snapshot.bin")
    }

    fun branchOperationFile(noteId: Long, branchId: String): File {
        return File(branchDir(noteId, branchId), "operation.bin")
    }

    fun mathDir(noteId: Long): File = File(noteDir(noteId), "math")

    fun mathSnapshotFile(noteId: Long): File = File(mathDir(noteId), "math_snapshot.bin")

    fun pluginDocumentsDir(noteId: Long, pluginId: String): File {
        require(pluginId.matches(Regex("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+")))
        return File(File(noteDir(noteId), "plugins"), pluginId)
    }

    fun pageIdAllocatorFile(noteId: Long): File = File(noteDir(noteId), "page_id_allocator.bin")

    fun pageDefaultsFile(noteId: Long): File = File(noteDir(noteId), "page_defaults.bin")

    fun branchImageObjectFile(noteId: Long, branchId: String): File {
        return File(branchDir(noteId, branchId), "image_objects.bin")
    }

    fun branchPageContentFile(noteId: Long, branchId: String): File {
        return File(branchDir(noteId, branchId), "page_content.bin")
    }

    fun branchMathEmbedFile(noteId: Long, branchId: String): File {
        return File(branchDir(noteId, branchId), "note_math_embeds.bin")
    }

    fun branchPageManifestFile(noteId: Long, branchId: String): File =
        File(branchDir(noteId, branchId), "manifest.bin")

    fun branchPageShardsDir(noteId: Long, branchId: String): File =
        File(branchDir(noteId, branchId), "pages")

    fun branchGlobalShardDir(noteId: Long, branchId: String): File =
        File(branchDir(noteId, branchId), "global")

    /** Transaction files of the page store before `commit.log`; converted when the branch is opened. */
    fun branchPageTransactionsDir(noteId: Long, branchId: String): File =
        File(branchDir(noteId, branchId), "page_transactions")

    fun branchPageCommitLogFile(noteId: Long, branchId: String): File =
        File(branchDir(noteId, branchId), "commit.log")

    /**
     * Where a branch's legacy files go once its page store stands alone: kept as they were then,
     * neither read nor written, as a fallback until they are deleted.
     */
    fun branchLegacyRetiredDir(noteId: Long, branchId: String): File =
        File(branchDir(noteId, branchId), LEGACY_RETIRED_DIR)

    /** A branch's legacy files: strokes (snapshot and log), page list, images and math. */
    fun branchLegacyFiles(noteId: Long, branchId: String): List<File> = listOf(
        branchSnapshotFile(noteId, branchId),
        branchOperationFile(noteId, branchId),
        branchPageContentFile(noteId, branchId),
        branchImageObjectFile(noteId, branchId),
        branchMathEmbedFile(noteId, branchId),
    )

    /** Durable handoff from legacy stroke writes to the page-store mirror. */
    fun branchPageLegacySyncFile(noteId: Long, branchId: String): File =
        File(branchDir(noteId, branchId), "page_legacy_sync.pending")

    /** Crash recovery for a legacy snapshot/log compaction interrupted between its two writes. */
    fun branchLegacyCompactionFile(noteId: Long, branchId: String): File =
        File(branchDir(noteId, branchId), "legacy_compaction.pending")

    /** Content that a repair or reconciliation would otherwise have deleted. */
    fun quarantineDir(noteId: Long): File = File(noteDir(noteId), "quarantine")

    fun previewFile(noteId: Long): File = File(noteDir(noteId), "preview.png")

    /** Exists while saved content may be newer than [previewFile]; survives process restart. */
    fun previewStaleMarkerFile(noteId: Long): File = File(noteDir(noteId), "preview.stale")

    /** Present while an asset may have lost its last reference; not fsynced, losing it only keeps files. */
    fun assetGcPendingFile(noteId: Long): File = File(noteDir(noteId), "asset_gc.pending")

    fun pdfAssetsDir(noteId: Long): File = File(noteDir(noteId), "pdf")

    fun imageAssetsDir(noteId: Long): File = File(noteDir(noteId), "images")

    fun ensurePdfAssetsDir(noteId: Long): File {
        val directory = pdfAssetsDir(noteId)
        directory.mkdirs()
        return directory
    }

    /**
     * PDFs copied for the import page-selection screen before a note owns them. `noBackupFilesDir`
     * keeps them out of Android Auto Backup; with an overridden root (tests) it sits beside that root,
     * named after it, so test roots do not share it. It is on the same file system as the notes, so
     * adopting a copy is a rename.
     */
    fun pdfImportPreviewDir(): File =
        if (notesRootOverride == null) File(context.noBackupFilesDir, "pdf-import-preview")
        else notesRoot.absoluteFile.let { root -> File(root.parentFile, "${root.name}-pdf-import-preview") }

    fun ensurePdfImportPreviewDir(): File = pdfImportPreviewDir().also { it.mkdirs() }

    /** The directory holding every note directory. */
    fun notesRootDir(): File = notesRoot

    /**
     * Note directories written before their note row exists ([NoteDirStaging]). On the same file system as the
     * notes, so putting one in place is a rename; with an overridden root (tests) it sits beside that root.
     */
    fun noteStagingRoot(): File = besideNotesRoot("note-staging")

    /** Note directories found where a new note was about to be created, kept until retention removes them. */
    fun noteOrphansRoot(): File = besideNotesRoot("note-orphans")

    /**
     * The storage format marker ([NoteStorageFormat]): beside the notes, not among them, where only note
     * directories belong. With an overridden root (tests) it sits beside that root.
     */
    fun storageFormatFile(): File =
        if (notesRootOverride == null) File(context.filesDir, "note_storage_format")
        else notesRoot.absoluteFile.let { root -> File(root.parentFile, "${root.name}-storage-format") }

    private fun besideNotesRoot(name: String): File =
        if (notesRootOverride == null) File(context.noBackupFilesDir, name)
        else notesRoot.absoluteFile.let { root -> File(root.parentFile, "${root.name}-$name") }

    fun ensureImageAssetsDir(noteId: Long): File {
        val directory = imageAssetsDir(noteId)
        directory.mkdirs()
        return directory
    }

    fun ensureBranchDir(noteId: Long, branchId: String): File {
        val directory = branchDir(noteId, branchId)
        directory.mkdirs()
        return directory
    }

    fun ensureNoteDir(noteId: Long): File {
        val directory = noteDir(noteId)
        directory.mkdirs()
        return directory
    }

    fun deleteBranchDir(noteId: Long, branchId: String) {
        branchDir(noteId, branchId).deleteRecursively()
    }

    /** Ids of the note directories on disk, whether or not a note row still owns them. */
    fun noteDirectoryIds(): List<Long> =
        notesRoot.listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { it.name.toLongOrNull() }

    /** Newest modification time anywhere under the note's directory; 0 when it does not exist. */
    fun lastModifiedUnder(noteId: Long): Long =
        noteDir(noteId).walkTopDown().maxOfOrNull { it.lastModified() } ?: 0L

    fun deleteNoteFiles(noteId: Long) {
        val directory = noteDir(noteId)
        if (directory.exists() && !directory.deleteRecursively()) {
            throw IOException("Unable to remove note files: ${directory.absolutePath}")
        }
    }

    /**
     * Scratch space for files a capture copies. `noBackupFilesDir` keeps leftovers of a killed
     * export out of Android Auto Backup; with an overridden root (tests) it sits beside that root.
     */
    fun frozenNotesRoot(): File =
        if (notesRootOverride == null) File(context.noBackupFilesDir, "note-freeze")
        else File(notesRoot.absoluteFile.parentFile, "note-freeze")

    /**
     * Copies a note's files into [targetDir] without taking its lock: correct only while nothing
     * writes the source. The app copies through [NoteContentRepository.copyNoteFilesTo], which holds
     * the lock for the capture.
     */
    internal fun copyNoteFilesTo(sourceNoteId: Long, targetDir: File) {
        requireDistinctDirectories(sourceNoteId, targetDir)
        NoteFileFreezer(this).freeze(sourceNoteId, NoteFileFreezer.Scope.COPY)?.use { frozen ->
            copyFrozenNoteFiles(frozen, targetDir)
        }
    }

    internal fun requireDistinctDirectories(sourceNoteId: Long, targetDir: File) {
        require(noteDir(sourceNoteId).canonicalFile != targetDir.canonicalFile) {
            "Source and target note directories must differ."
        }
    }

    /**
     * Fills [targetDir] from a capture: every file is written from the capture (an asset from the
     * descriptor held since then, so one collected meanwhile is still copied) and fsynced, then
     * every directory written to, deepest first, up to [targetDir] itself. Making [targetDir]'s own
     * entry durable is the caller's: the library renames it into place ([NoteDirAdoption]). An asset
     * never overwrites a file already there.
     */
    internal fun copyFrozenNoteFiles(frozen: FrozenNoteFiles, targetDir: File) {
        val started = android.os.SystemClock.elapsedRealtime()
        val root = targetDir.absoluteFile
        fun isAsset(entry: FrozenNoteFiles.Entry): Boolean =
            entry.path.substringBefore('/') in IMMUTABLE_ASSET_DIRECTORY_NAMES
        frozen.entries.filter { it !is FrozenNoteFiles.Entry.EmptyDirectory && isAsset(it) }.forEach { entry ->
            val target = File(root, entry.path)
            if (target.exists()) throw IOException("Refusing to overwrite immutable asset: ${target.absolutePath}")
        }
        root.mkdirs()
        val directories = linkedSetOf(root)
        fun addParents(file: File) {
            var parent = file.absoluteFile.parentFile
            while (parent != null && parent.path.startsWith(root.path) && directories.add(parent)) parent = parent.parentFile
        }
        val written = mutableListOf<File>()
        frozen.entries.forEach { entry ->
            val target = File(root, entry.path)
            if (entry is FrozenNoteFiles.Entry.EmptyDirectory) {
                target.mkdirs()
                directories += target.absoluteFile
                addParents(target)
                return@forEach
            }
            frozen.open(entry).use { input -> writeNewFile(target, input, overwrite = !isAsset(entry)) }
            written += target
            addParents(target)
        }
        // Written first and fsynced together: one fsync after another made the copy several times slower.
        syncFilesConcurrently(written)
        syncDirectoriesConcurrently(directories)
        AssetDiagnostics.noteCopy(root.name, written.size, android.os.SystemClock.elapsedRealtime() - started)
    }

    internal companion object {
        /** Directories whose files are written once and never changed. */
        val IMMUTABLE_ASSET_DIRECTORY_NAMES = setOf("pdf", "images")

        /** See [branchLegacyRetiredDir]. */
        const val LEGACY_RETIRED_DIR = "legacy_retired"
    }
}

private fun String.sanitizePathSegment(): String {
    return replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "unnamed" }
}
