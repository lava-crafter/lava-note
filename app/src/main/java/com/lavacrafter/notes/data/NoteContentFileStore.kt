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

    fun branchPageTransactionsDir(noteId: Long, branchId: String): File =
        File(branchDir(noteId, branchId), "page_transactions")

    /** Durable handoff from legacy stroke writes to the page-store mirror. */
    fun branchPageLegacySyncFile(noteId: Long, branchId: String): File =
        File(branchDir(noteId, branchId), "page_legacy_sync.pending")

    /** Crash recovery for a legacy snapshot/log compaction interrupted between its two writes. */
    fun branchLegacyCompactionFile(noteId: Long, branchId: String): File =
        File(branchDir(noteId, branchId), "legacy_compaction.pending")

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

    fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long) {
        val sourceDir = noteDir(sourceNoteId)
        if (!sourceDir.exists()) {
            return
        }
        val targetDir = noteDir(targetNoteId)
        require(sourceDir.canonicalFile != targetDir.canonicalFile) {
            "Source and target note directories must differ."
        }

        preflightImmutableAssetTargets(sourceDir, targetDir)
        targetDir.mkdirs()
        sourceDir.listFiles().orEmpty().sortedBy { it.name }.forEach { source ->
            val target = File(targetDir, source.name)
            if (source.isDirectory && source.name in IMMUTABLE_ASSET_DIRECTORY_NAMES) {
                copyImmutableAssetTree(source, target)
            } else if (source.isDirectory) {
                if (!source.copyRecursively(target = target, overwrite = true)) {
                    throw IOException("Unable to copy note directory: ${source.absolutePath}")
                }
            } else if (source.isFile) {
                source.copyTo(target, overwrite = true)
            }
        }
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

    private fun copyImmutableAssetTree(sourceDir: File, targetDir: File) {
        targetDir.mkdirs()
        sourceDir.listFiles().orEmpty().sortedBy { it.name }.forEach { source ->
            val target = File(targetDir, source.name)
            if (source.isDirectory) {
                copyImmutableAssetTree(source, target)
            } else if (source.isFile && source.isImmutableNoteAssetFile()) {
                immutableAssetCopier(source, target)
            } else if (source.isFile) {
                source.copyTo(target, overwrite = false)
            }
        }
    }

    private companion object {
        val IMMUTABLE_ASSET_DIRECTORY_NAMES = setOf("pdf", "images")
    }
}

private fun String.sanitizePathSegment(): String {
    return replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "unnamed" }
}
