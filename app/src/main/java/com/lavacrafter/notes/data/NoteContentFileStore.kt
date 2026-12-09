// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

class NoteContentFileStore(
    private val context: Context,
    private val notesRootOverride: File? = null,
    private val immutableAssetCopier: (File, File) -> AssetCopyMode = ::linkOrCopyImmutableAsset,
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
     * Copies a note's files without taking its lock: correct only while nothing writes the source.
     * The app copies through [NoteContentRepository.copyNoteFiles], which holds the lock for the
     * capture.
     */
    internal fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long) {
        requireDistinctNotes(sourceNoteId, targetNoteId)
        NoteFileFreezer(this).freeze(sourceNoteId, NoteFileFreezer.Scope.COPY)?.use { frozen ->
            copyFrozenNoteFiles(frozen, targetNoteId)
        }
    }

    internal fun requireDistinctNotes(sourceNoteId: Long, targetNoteId: Long) {
        require(noteDir(sourceNoteId).canonicalFile != noteDir(targetNoteId).canonicalFile) {
            "Source and target note directories must differ."
        }
    }

    /**
     * Fills [targetNoteId]'s directory from a capture. PDF and image assets that are still in place
     * go through [immutableAssetCopier] (a hard link where the platform allows one; they never
     * change, so the file in place has the captured bytes); everything else is written from the
     * capture, so the new note owns its snapshots and logs.
     */
    internal fun copyFrozenNoteFiles(frozen: FrozenNoteFiles, targetNoteId: Long) {
        val targetDir = noteDir(targetNoteId)
        fun isAsset(entry: FrozenNoteFiles.Entry): Boolean =
            entry.path.substringBefore('/') in IMMUTABLE_ASSET_DIRECTORY_NAMES
        frozen.entries.filter { it !is FrozenNoteFiles.Entry.EmptyDirectory && isAsset(it) }.forEach { entry ->
            val target = File(targetDir, entry.path)
            if (target.exists()) throw IOException("Refusing to overwrite immutable asset: ${target.absolutePath}")
        }
        targetDir.mkdirs()
        val modes = mutableListOf<Pair<String, AssetCopyMode>>()
        var files = 0
        frozen.entries.forEach { entry ->
            val target = File(targetDir, entry.path)
            if (entry is FrozenNoteFiles.Entry.EmptyDirectory) {
                target.mkdirs()
                return@forEach
            }
            files += 1
            target.parentFile?.mkdirs()
            if (entry is FrozenNoteFiles.Entry.Held && isAsset(entry) && entry.original.isFile) {
                val mode = try {
                    immutableAssetCopier(entry.original, target)
                } catch (error: IOException) {
                    // Collected since the capture: the held descriptor still has the bytes. Any
                    // other failure (no space, say) is the copy's failure.
                    if (entry.original.isFile) throw error
                    target.delete()
                    null
                }
                if (mode != null) {
                    modes += entry.path to mode
                    return@forEach
                }
            }
            frozen.open(entry).use { input -> FileOutputStream(target).use { output -> input.copyTo(output) } }
        }
        val fallbacks = modes.filter { it.second == AssetCopyMode.COPY }
        val linked = modes.size - fallbacks.size
        AssetDiagnostics.linkSummary(
            operation = "noteCopy",
            noteId = targetNoteId,
            linked = linked,
            copied = files - linked,
            fallbacks = fallbacks.size,
            firstFallback = fallbacks.firstOrNull()?.first,
        )
    }

    internal companion object {
        /** Directories whose files are written once and never changed: safe to hard-link. */
        val IMMUTABLE_ASSET_DIRECTORY_NAMES = setOf("pdf", "images")
    }
}

private fun String.sanitizePathSegment(): String {
    return replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "unnamed" }
}
