package com.lavacrafter.notes.data
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


import android.content.Context
import java.io.File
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

    fun branchPageTransactionsDir(noteId: Long, branchId: String): File =
        File(branchDir(noteId, branchId), "page_transactions")

    /** Durable handoff from legacy stroke writes to the page-store mirror. */
    fun branchPageLegacySyncFile(noteId: Long, branchId: String): File =
        File(branchDir(noteId, branchId), "page_legacy_sync.pending")

    /** Crash recovery for a legacy snapshot/log compaction interrupted between its two writes. */
    fun branchLegacyCompactionFile(noteId: Long, branchId: String): File =
        File(branchDir(noteId, branchId), "legacy_compaction.pending")

    /** Content that a repair or reconciliation would otherwise have deleted (#141 PR3). */
    fun quarantineDir(noteId: Long): File = File(noteDir(noteId), "quarantine")

    fun previewFile(noteId: Long): File = File(noteDir(noteId), "preview.png")

    /** Exists while saved content may be newer than [previewFile]; survives process restart. */
    fun previewStaleMarkerFile(noteId: Long): File = File(noteDir(noteId), "preview.stale")

    fun pdfAssetsDir(noteId: Long): File = File(noteDir(noteId), "pdf")

    fun imageAssetsDir(noteId: Long): File = File(noteDir(noteId), "images")

    fun ensurePdfAssetsDir(noteId: Long): File {
        val directory = pdfAssetsDir(noteId)
        directory.mkdirs()
        return directory
    }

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
     * Scratch space for captured note files. `noBackupFilesDir` keeps leftovers of a killed export
     * out of Android Auto Backup and is on the same file system as `filesDir`, so hard links work;
     * with an overridden root (tests) it sits beside that root instead.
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
        val freezer = NoteFileFreezer(this)
        val frozen = freezer.newFrozenDir()
        try {
            if (freezer.freeze(sourceNoteId, frozen, NoteFileFreezer.Scope.COPY) == null) return
            copyFrozenNoteFiles(frozen, targetNoteId)
        } finally {
            freezer.discard(frozen)
        }
    }

    internal fun requireDistinctNotes(sourceNoteId: Long, targetNoteId: Long) {
        require(noteDir(sourceNoteId).canonicalFile != noteDir(targetNoteId).canonicalFile) {
            "Source and target note directories must differ."
        }
    }

    /**
     * Fills [targetNoteId]'s directory from a capture made by [NoteFileFreezer]. PDF and image
     * assets go through [immutableAssetCopier] (hard links where possible); everything else is
     * copied, so the new note owns its snapshots and logs.
     */
    internal fun copyFrozenNoteFiles(frozen: File, targetNoteId: Long) {
        val targetDir = noteDir(targetNoteId)
        preflightImmutableAssetTargets(frozen, targetDir)
        targetDir.mkdirs()
        val modes = mutableListOf<Pair<File, AssetCopyMode>>()
        frozen.listFiles().orEmpty().sortedBy { it.name }.forEach { source ->
            val target = File(targetDir, source.name)
            if (source.isDirectory && source.name in IMMUTABLE_ASSET_DIRECTORY_NAMES) {
                copyImmutableAssetTree(source, target, modes)
            } else if (source.isDirectory) {
                if (!source.copyRecursively(target = target, overwrite = true)) {
                    throw IOException("Unable to copy note directory: ${source.absolutePath}")
                }
            } else if (source.isFile) {
                source.copyTo(target, overwrite = true)
            }
        }
        val fallbacks = modes.filter { it.second == AssetCopyMode.COPY }
        val linked = modes.size - fallbacks.size
        AssetDiagnostics.linkSummary(
            operation = "noteCopy",
            noteId = targetNoteId,
            linked = linked,
            copied = frozen.walkTopDown().count { it.isFile } - linked,
            fallbacks = fallbacks.size,
            firstFallback = fallbacks.firstOrNull()?.first?.relativeTo(frozen)?.invariantSeparatorsPath,
        )
    }

    private fun preflightImmutableAssetTargets(sourceDir: File, targetDir: File) {
        IMMUTABLE_ASSET_DIRECTORY_NAMES.forEach { directoryName ->
            val sourceAssetDir = File(sourceDir, directoryName)
            if (!sourceAssetDir.isDirectory) return@forEach
            sourceAssetDir.walkTopDown().filter { it.isFile }.forEach { sourceAsset ->
                val relativePath = sourceAsset.relativeTo(sourceAssetDir)
                val targetAsset = File(File(targetDir, directoryName), relativePath.path)
                if (targetAsset.exists()) {
                    throw IOException("Refusing to overwrite immutable asset: ${targetAsset.absolutePath}")
                }
            }
        }
    }

    private fun copyImmutableAssetTree(sourceDir: File, targetDir: File, modes: MutableList<Pair<File, AssetCopyMode>>) {
        targetDir.mkdirs()
        sourceDir.listFiles().orEmpty().sortedBy { it.name }.forEach { source ->
            val target = File(targetDir, source.name)
            if (source.isDirectory) {
                copyImmutableAssetTree(source, target, modes)
            } else if (source.isFile && source.isImmutableNoteAssetFile()) {
                modes += source to immutableAssetCopier(source, target)
            } else if (source.isFile) {
                source.copyTo(target, overwrite = false)
            }
        }
    }

    internal companion object {
        /** Directories whose files are written once and never changed: safe to hard-link. */
        val IMMUTABLE_ASSET_DIRECTORY_NAMES = setOf("pdf", "images")
    }
}

private fun String.sanitizePathSegment(): String {
    return replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "unnamed" }
}
