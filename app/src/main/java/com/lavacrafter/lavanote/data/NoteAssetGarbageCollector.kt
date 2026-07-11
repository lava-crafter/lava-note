package com.lavacrafter.notes.data

import java.io.File

internal data class AssetReferenceSnapshot(
    val pdfReferences: Map<String, Int>,
    val imageReferences: Map<String, Int>,
)

internal sealed interface AssetReferenceScanResult {
    data class Complete(val references: AssetReferenceSnapshot) : AssetReferenceScanResult
    data class Incomplete(val reason: String) : AssetReferenceScanResult
}

internal class NoteAssetReferenceScanner(
    private val pageContentStore: BranchPageContentStore,
    private val imageBranchStore: ImageBranchStore,
) {
    fun scan(noteId: Long, branchIds: List<String>): AssetReferenceScanResult {
        val normalizedBranchIds = branchIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (normalizedBranchIds.isEmpty()) {
            return AssetReferenceScanResult.Incomplete("no_branches")
        }

        val pdfReferences = linkedMapOf<String, Int>()
        val imageReferences = linkedMapOf<String, Int>()

        normalizedBranchIds.forEach { branchId ->
            val pages = pageContentStore.readPageContentsForAssetScan(noteId, branchId)
                ?: return AssetReferenceScanResult.Incomplete("page_state_unreadable:$branchId")
            val imageObjects = imageBranchStore.readImageObjectsForAssetScan(noteId, branchId)
                ?: return AssetReferenceScanResult.Incomplete("image_state_unreadable:$branchId")

            pages.forEach pageLoop@ { page ->
                val assetPath = page.background.assetPath?.takeIf { it.isNotBlank() } ?: return@pageLoop
                val explicitPdfPath = assetPath.explicitAssetKey("pdf")
                val explicitImagePath = assetPath.explicitAssetKey("images")
                when {
                    explicitPdfPath != null || explicitImagePath != null -> {
                        explicitPdfPath?.let { pdfReferences.incrementReference(it) }
                        explicitImagePath?.let { imageReferences.incrementReference(it) }
                    }
                    page.type == PageContentType.PDF || page.background.kind == PageBackgroundKind.PDF_PAGE -> {
                        val reference = assetPath.assetKeyForDirectory("pdf")
                            ?: return AssetReferenceScanResult.Incomplete("invalid_pdf_asset_path:$branchId")
                        pdfReferences.incrementReference(reference)
                    }
                    page.background.kind == PageBackgroundKind.CUSTOM_IMAGE -> {
                        val reference = assetPath.assetKeyForDirectory("images")
                            ?: return AssetReferenceScanResult.Incomplete("invalid_image_background_path:$branchId")
                        imageReferences.incrementReference(reference)
                    }
                    else -> {
                        return AssetReferenceScanResult.Incomplete("unknown_page_asset_path:$branchId")
                    }
                }
            }

            imageObjects.forEach imageLoop@ { image ->
                val sourcePath = image.sourcePath.takeIf { it.isNotBlank() } ?: return@imageLoop
                val explicitPdfPath = sourcePath.explicitAssetKey("pdf")
                val explicitImagePath = sourcePath.explicitAssetKey("images")
                when {
                    explicitPdfPath != null -> pdfReferences.incrementReference(explicitPdfPath)
                    explicitImagePath != null -> imageReferences.incrementReference(explicitImagePath)
                    else -> {
                        val reference = sourcePath.assetKeyForDirectory("images")
                            ?: return AssetReferenceScanResult.Incomplete("invalid_image_asset_path:$branchId")
                        imageReferences.incrementReference(reference)
                    }
                }
            }
        }

        return AssetReferenceScanResult.Complete(
            AssetReferenceSnapshot(
                pdfReferences = pdfReferences.toMap(),
                imageReferences = imageReferences.toMap(),
            )
        )
    }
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
