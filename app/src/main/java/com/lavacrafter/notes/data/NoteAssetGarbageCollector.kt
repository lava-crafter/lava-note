// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log
import java.io.File
import java.io.IOException

internal data class AssetReferenceSnapshot(
    val pdfReferences: Map<String, Int>,
    val imageReferences: Map<String, Int>,
)

internal sealed interface AssetReferenceScanResult {
    data class Complete(val references: AssetReferenceSnapshot) : AssetReferenceScanResult
    data class Incomplete(val reason: String) : AssetReferenceScanResult
}

/**
 * Counts the asset references of every branch. A branch the page store holds (it has a
 * `manifest.bin`) is read from it, and from its legacy files, still in place or retired: they are a
 * fallback until they are deleted, so the assets they name are kept too. A branch without a page
 * store is read from its legacy files. Anything unreadable makes the scan
 * [AssetReferenceScanResult.Incomplete], so nothing is deleted.
 */
internal class NoteAssetReferenceScanner(
    private val fileStore: NoteContentFileStore,
    private val pageContentStore: BranchPageContentStore,
    private val imageBranchStore: ImageBranchStore,
    private val pageStore: BranchPageStore,
) {
    fun scan(noteId: Long, branchIds: List<String>): AssetReferenceScanResult {
        val normalizedBranchIds = branchIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (normalizedBranchIds.isEmpty()) {
            return AssetReferenceScanResult.Incomplete("no_branches")
        }

        val pdfReferences = linkedMapOf<String, Int>()
        val imageReferences = linkedMapOf<String, Int>()

        normalizedBranchIds.forEach { branchId ->
            val references = if (pageStore.isActive(noteId, branchId)) {
                val sources = try {
                    pageStore.readAssetSourcesForScan(noteId, branchId)
                } catch (error: IOException) {
                    Log.w(TAG, "asset scan skipped unreadable page store noteId=$noteId branchId=$branchId", error)
                    return AssetReferenceScanResult.Incomplete("page_store_unreadable:$branchId")
                }
                val paged = BranchReferences()
                paged.add(sources.pages, sources.images, branchId)?.let { return AssetReferenceScanResult.Incomplete(it) }
                var united = paged
                listOf(fileStore.branchDir(noteId, branchId), fileStore.branchLegacyRetiredDir(noteId, branchId)).forEach { directory ->
                    val legacy = when (val read = legacyReferences(directory, branchId, requireFiles = false)) {
                        is LegacyRead.Read -> read.references
                        is LegacyRead.Incomplete -> return AssetReferenceScanResult.Incomplete(read.reason)
                    }
                    united = united.union(legacy)
                }
                united
            } else {
                when (val read = legacyReferences(fileStore.branchDir(noteId, branchId), branchId, requireFiles = true)) {
                    is LegacyRead.Read -> read.references
                    is LegacyRead.Incomplete -> return AssetReferenceScanResult.Incomplete(read.reason)
                }
            }
            references.pdf.forEach { (path, count) -> pdfReferences[path] = (pdfReferences[path] ?: 0) + count }
            references.images.forEach { (path, count) -> imageReferences[path] = (imageReferences[path] ?: 0) + count }
        }

        return AssetReferenceScanResult.Complete(
            AssetReferenceSnapshot(
                pdfReferences = pdfReferences.toMap(),
                imageReferences = imageReferences.toMap(),
            )
        )
    }

    private sealed interface LegacyRead {
        class Read(val references: BranchReferences) : LegacyRead
        class Incomplete(val reason: String) : LegacyRead
    }

    /**
     * The references of the legacy page list and images in [directory]. [requireFiles]: they are
     * the branch's only content, so a missing one makes the scan incomplete; otherwise a missing
     * file names nothing, and only an unreadable one does.
     */
    private fun legacyReferences(directory: File, branchId: String, requireFiles: Boolean): LegacyRead {
        val pageFile = File(directory, "page_content.bin")
        val imageFile = File(directory, "image_objects.bin")
        val pages = if (!requireFiles && !pageFile.exists()) emptyList() else
            pageContentStore.readPageContentsForAssetScan(pageFile) ?: return LegacyRead.Incomplete("page_state_unreadable:$branchId")
        val images = if (!requireFiles && !imageFile.exists()) emptyList() else
            imageBranchStore.readImageObjectsForAssetScan(imageFile) ?: return LegacyRead.Incomplete("image_state_unreadable:$branchId")
        val references = BranchReferences()
        references.add(pages, images, branchId)?.let { return LegacyRead.Incomplete(it) }
        return LegacyRead.Read(references)
    }

    private companion object {
        const val TAG = "NoteAssets"
    }
}

/** The asset references of one branch from one store, by path below `pdf/` or `images/`. */
internal class BranchReferences(
    val pdf: MutableMap<String, Int> = linkedMapOf(),
    val images: MutableMap<String, Int> = linkedMapOf(),
) {
    /** Returns the reason the scan is incomplete, or null. */
    fun add(pages: List<PageContentData>, imageObjects: List<ImageObjectData>, branchId: String): String? {
        pages.forEach pageLoop@ { page ->
            val assetPath = page.background.assetPath?.takeIf { it.isNotBlank() } ?: return@pageLoop
            val explicitPdfPath = assetPath.explicitAssetKey("pdf")
            val explicitImagePath = assetPath.explicitAssetKey("images")
            when {
                explicitPdfPath != null || explicitImagePath != null -> {
                    explicitPdfPath?.let { pdf.incrementReference(it) }
                    explicitImagePath?.let { images.incrementReference(it) }
                }
                page.type == PageContentType.PDF || page.background.kind == PageBackgroundKind.PDF_PAGE -> {
                    val reference = assetPath.assetKeyForDirectory("pdf")
                        ?: return "invalid_pdf_asset_path:$branchId"
                    pdf.incrementReference(reference)
                }
                page.background.kind == PageBackgroundKind.CUSTOM_IMAGE -> {
                    val reference = assetPath.assetKeyForDirectory("images")
                        ?: return "invalid_image_background_path:$branchId"
                    images.incrementReference(reference)
                }
                else -> return "unknown_page_asset_path:$branchId"
            }
        }

        imageObjects.forEach imageLoop@ { image ->
            val sourcePath = image.sourcePath.takeIf { it.isNotBlank() } ?: return@imageLoop
            val explicitPdfPath = sourcePath.explicitAssetKey("pdf")
            val explicitImagePath = sourcePath.explicitAssetKey("images")
            when {
                explicitPdfPath != null -> pdf.incrementReference(explicitPdfPath)
                explicitImagePath != null -> images.incrementReference(explicitImagePath)
                else -> {
                    val reference = sourcePath.assetKeyForDirectory("images")
                        ?: return "invalid_image_asset_path:$branchId"
                    images.incrementReference(reference)
                }
            }
        }
        return null
    }

    /** Each path counted as often as the store that counts it more. */
    fun union(other: BranchReferences): BranchReferences = BranchReferences(
        pdf = (pdf.keys + other.pdf.keys).associateWithTo(linkedMapOf()) { maxOf(pdf[it] ?: 0, other.pdf[it] ?: 0) },
        images = (images.keys + other.images.keys).associateWithTo(linkedMapOf()) { maxOf(images[it] ?: 0, other.images[it] ?: 0) },
    )
}

internal data class AssetGcResult(
    val deletedFiles: List<File> = emptyList(),
    val keptFiles: List<File> = emptyList(),
    val failedFiles: List<File> = emptyList(),
    val skippedReason: String? = null,
)

internal class NoteAssetGarbageCollector(
    private val fileStore: NoteContentFileStore,
    private val scanner: NoteAssetReferenceScanner,
) {
    fun collect(noteId: Long, branchIds: List<String>): AssetGcResult {
        return when (val scanResult = scanner.scan(noteId, branchIds)) {
            is AssetReferenceScanResult.Incomplete -> {
                AssetDiagnostics.gcSkipped(noteId, scanResult.reason)
                AssetGcResult(skippedReason = scanResult.reason)
            }
            is AssetReferenceScanResult.Complete -> {
                val pdfResult = collectDirectory(
                    directory = fileStore.pdfAssetsDir(noteId),
                    references = scanResult.references.pdfReferences,
                )
                val imageResult = collectDirectory(
                    directory = fileStore.imageAssetsDir(noteId),
                    references = scanResult.references.imageReferences,
                )
                AssetGcResult(
                    deletedFiles = pdfResult.deletedFiles + imageResult.deletedFiles,
                    keptFiles = pdfResult.keptFiles + imageResult.keptFiles,
                    failedFiles = pdfResult.failedFiles + imageResult.failedFiles,
                )
            }
        }
    }

    private fun collectDirectory(
        directory: File,
        references: Map<String, Int>,
    ): AssetGcResult {
        if (!directory.exists()) return AssetGcResult()

        val deleted = mutableListOf<File>()
        val kept = mutableListOf<File>()
        val failed = mutableListOf<File>()
        val files = directory.walkTopDown()
            .filter { it.isFile && it.isImmutableNoteAssetFile() }
            .toList()

        files.forEach { file ->
            val relativePath = file.relativeTo(directory).invariantSeparatorsPath
            val referenceCount = references[relativePath] ?: 0
            if (referenceCount > 0) {
                kept += file
                AssetDiagnostics.gcKept(file, referenceCount)
            } else if (file.delete()) {
                deleted += file
                AssetDiagnostics.gcDeleted(file, "unreferenced")
            } else {
                failed += file
                AssetDiagnostics.gcFailed(file)
            }
        }

        directory.walkBottomUp()
            .filter { it != directory && it.isDirectory && it.listFiles().isNullOrEmpty() }
            .forEach(File::delete)

        return AssetGcResult(
            deletedFiles = deleted,
            keptFiles = kept,
            failedFiles = failed,
        )
    }
}

private fun MutableMap<String, Int>.incrementReference(path: String) {
    this[path] = (this[path] ?: 0) + 1
}

/**
 * True when [path], as a page or image names its file, is one of the note's assets and the file is not
 * there. [directoryName] is where a path without a directory belongs.
 */
internal fun isAssetFileMissing(fileStore: NoteContentFileStore, noteId: Long, path: String, directoryName: String): Boolean {
    val (directory, key) = path.explicitAssetKey("pdf")?.let { "pdf" to it }
        ?: path.explicitAssetKey("images")?.let { "images" to it }
        ?: path.assetKeyForDirectory(directoryName)?.let { directoryName to it }
        ?: return false
    return !File(File(fileStore.noteDir(noteId), directory), key).exists()
}

internal fun isBackgroundFileMissing(fileStore: NoteContentFileStore, noteId: Long, page: PageContentData): Boolean {
    val path = page.background.assetPath?.takeIf { it.isNotBlank() } ?: return false
    return isAssetFileMissing(fileStore, noteId, path, if (page.background.kind == PageBackgroundKind.CUSTOM_IMAGE) "images" else "pdf")
}

private fun String?.explicitAssetKey(directoryName: String): String? {
    val normalized = normalizedAssetPath() ?: return null
    val prefix = "$directoryName/"
    if (!normalized.startsWith(prefix)) return null
    return normalized.removePrefix(prefix).takeIf { it.isNotEmpty() }
}

private fun String?.assetKeyForDirectory(directoryName: String): String? {
    val normalized = normalizedAssetPath() ?: return null
    val prefix = "$directoryName/"
    return normalized.removePrefix(prefix).takeIf { it.isNotEmpty() }
}

private fun String?.normalizedAssetPath(): String? {
    val normalized = this
        ?.trim()
        ?.removePrefix("./")
        ?.replace('\\', '/')
        ?.takeIf { it.isNotEmpty() }
        ?: return null
    if (normalized.startsWith('/')) return null
    val segments = normalized.split('/')
    if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
    return segments.joinToString("/")
}
