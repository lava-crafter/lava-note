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
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import com.lavacrafter.notes.StrokePreviewRenderer
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetRenderer
import com.lavacrafter.notes.math.drawMathWidget
import com.lavacrafter.notes.math.isRenderableOnMainNote
import com.lavacrafter.notes.math.matchesCanvasNotePage
import com.lavacrafter.notes.math.resolveMathEmbedWidgets
import com.lavacrafter.notes.math.notePageIndexForCanvas
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.PageLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

@OptIn(ExperimentalSerializationApi::class)
class NoteContentRepository(
    private val context: Context,
    private val strokeManager: StrokeManager
) : DocumentSource {
    /**
     * The repository uses a hybrid persistence strategy:
     * 1. Full Snapshot: Periodically saved as a compressed binary file (`snapshot.bin`).
     * 2. Operation Log: Incremental changes (Add, RemoveMany, Clear) are appended to `operation.bin`.
     * 
     * On load: The snapshot is read first, and then all operations in the log are applied sequentially
     * to rebuild the current state. This ensures fast saves and high reliability.
     */
    private companion object {
        const val TAG = "NoteContentRepository"
    }

    private val proto = ProtoBuf
    private val fileStore = NoteContentFileStore(context)
    private val branchStore = InkBranchStore(fileStore, proto)
    private val strokeBranchStore = StrokeBranchStore(fileStore, strokeManager, proto)
    private val imageBranchStore = ImageBranchStore(fileStore, proto)
    private val sharedContentStore = SharedNoteContentStore(context, fileStore, proto)
    private val appendMutexByNote = mutableMapOf<Long, Mutex>()
    private val mathWidgetRenderer = MathWidgetRenderer()

    private fun mutexFor(noteId: Long): Mutex = synchronized(appendMutexByNote) {
        appendMutexByNote.getOrPut(noteId) { Mutex() }
    }

    private fun operationSummary(operations: List<NoteOperation>): String {
        var addCount = 0
        var removeManyCount = 0
        var clearCount = 0
        var removedIdCount = 0
        operations.forEach { operation ->
            when (operation.type) {
                OpType.ADD -> addCount += 1
                OpType.REMOVE_MANY -> {
                    removeManyCount += 1
                    removedIdCount += operation.targetIds.size
                }
                OpType.CLEAR -> clearCount += 1
            }
        }
        return "add=$addCount removeMany=$removeManyCount clear=$clearCount removeIds=$removedIdCount"
    }

    private fun strokePageSummary(strokes: List<Stroke>): String {
        if (strokes.isEmpty()) {
            return "[]"
        }
        return strokes
            .groupingBy { it.pageIndex }
            .eachCount()
            .toSortedMap()
            .entries
            .joinToString(prefix = "[", postfix = "]") { entry -> "p${entry.key}:${entry.value}" }
    }

    override suspend fun loadNote(noteId: Long): NoteLoadResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val pageContents = sharedContentStore.loadPageContents(noteId)
            val inkBranches = branchStore.ensureBranches(noteId)
            val resolvedActiveBranchId = inkBranches.firstOrNull { it.active }?.branchId ?: DEFAULT_INK_BRANCH_ID
            android.util.Log.d(TAG, "loadNote start noteId=$noteId branchId=$resolvedActiveBranchId")
            val pageIndexById = pageContents.mapIndexed { index, page -> page.pageId to index }.toMap()
            val rebuilt = strokeBranchStore.readMergedStrokes(noteId, resolvedActiveBranchId).map { stroke ->
                val pageId = stroke.pageId.takeIf { it > 0L } ?: pageContents.getOrNull(stroke.pageIndex)?.pageId ?: 0L
                stroke.copy(
                    pageId = pageId,
                    pageIndex = pageIndexById[pageId] ?: stroke.pageIndex,
                )
            }
            val operations = strokeBranchStore.readOperations(noteId, resolvedActiveBranchId)
            val mathWidgets = sharedContentStore.readMathWidgets(noteId).map { widget ->
                val oldIndex = widget.notePageIndexForCanvas()
                val pageId = widget.notePageId ?: oldIndex?.let { pageContents.getOrNull(it)?.pageId }
                val newIndex = pageId?.let(pageIndexById::get)
                if (pageId != null && newIndex != null && widget.notePageIndexForCanvas() != newIndex) {
                    widget.copy(
                        notePageId = pageId,
                        pageIndex = notePageIndexToStoredMathPageIndex(newIndex),
                    )
                } else {
                    widget.copy(notePageId = pageId)
                }
            }
            val imageObjects = imageBranchStore.readImageObjects(noteId, resolvedActiveBranchId).map { image ->
                val pageId = image.pageId.takeIf { it > 0L } ?: pageContents.getOrNull(image.pageIndex)?.pageId ?: 0L
                image.copy(
                    pageId = pageId,
                    pageIndex = pageIndexById[pageId] ?: image.pageIndex,
                )
            }
            android.util.Log.d(
                TAG,
                "loadNote done noteId=$noteId branchId=$resolvedActiveBranchId strokes=${rebuilt.size} pages=${strokePageSummary(rebuilt)} math=${mathWidgets.size} pageContents=${pageContents.size} images=${imageObjects.size} ops=${operations.size} (${operationSummary(operations)})"
            )
            val maxStrokeId = strokeBranchStore
                .maxPersistedStrokeId(noteId, inkBranches.map { it.branchId })
                .coerceAtLeast(rebuilt.maxOfOrNull { it.id } ?: 0)
            strokeManager.ensureNextIdAtLeast(maxStrokeId + 1)
            NoteLoadResult(
                strokes = rebuilt,
                mathWidgets = mathWidgets,
                pageContents = pageContents,
                imageObjects = imageObjects,
                inkBranches = inkBranches,
                activeInkBranchId = resolvedActiveBranchId,
                pendingOperationCount = operations.size
            )
        }
    }

    override suspend fun loadPage(noteId: Long, pageIndex: Int): DocumentPageSnapshot = withContext(Dispatchers.IO) {
        val result = loadNote(noteId)
        val pageSnapshot = DocumentPageSnapshot(
            pageIndex = pageIndex,
            strokes = result.strokes.filter { it.pageIndex == pageIndex },
            mathWidgets = result.mathWidgets.filter { widget ->
                widget.isRenderableOnMainNote() && widget.matchesCanvasNotePage(pageIndex)
            }
        )
        android.util.Log.d(
            TAG,
            "loadPage noteId=$noteId pageIndex=$pageIndex strokes=${pageSnapshot.strokes.size} math=${pageSnapshot.mathWidgets.size}"
        )
        pageSnapshot
    }

    override suspend fun saveMathWidgets(noteId: Long, widgets: List<MathWidget>): String? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val branchId = branchStore.activeBranchId(noteId)
            val pages = sharedContentStore.loadPageContents(noteId)
            val resolvedWidgets = resolveMathEmbedWidgets(widgets.map { it.withResolvedNotePageIdentity(pages) })
            sharedContentStore.writeMathWidgets(noteId, resolvedWidgets)
            val strokes = strokeBranchStore.readMergedStrokes(noteId, branchId)
            android.util.Log.d(
                TAG,
                "saveMathWidgets noteId=$noteId branchId=$branchId full=${resolvedWidgets.size} strokesForPreview=${strokes.size}"
            )
            try {
                generatePreview(noteId, strokes, resolvedWidgets)
            } catch (t: Throwable) {
                if (t is java.util.concurrent.CancellationException) {
                    throw t
                }
                android.util.Log.w(TAG, "generatePreview for full math save failed noteId=$noteId branchId=$branchId", t)
                null
            }
        }
    }

    override suspend fun loadMathWidgets(noteId: Long): List<MathWidget> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            sharedContentStore.readMathWidgets(noteId)
        }
    }

    override fun noteContentFileStore(): NoteContentFileStore = fileStore

    override suspend fun loadPageContents(noteId: Long): List<PageContentData> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            sharedContentStore.loadPageContents(noteId)
        }
    }

    override suspend fun savePageContents(noteId: Long, pageContents: List<PageContentData>) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                sharedContentStore.savePageContents(noteId, pageContents)
            }
        }
    }

    override suspend fun loadPageDefaults(noteId: Long): NotePageDefaults = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock { sharedContentStore.readPageDefaults(noteId) }
    }

    override suspend fun updatePageDefaults(noteId: Long, defaults: NotePageDefaults) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock { sharedContentStore.writePageDefaults(noteId, defaults) }
        }
    }

    override suspend fun addStandardPage(noteId: Long, insertAtPageIndex: Int?): PageOperationResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val pages = sharedContentStore.loadPageContents(noteId)
            val defaults = sharedContentStore.readPageDefaults(noteId)
            val index = (insertAtPageIndex ?: pages.size).coerceIn(0, pages.size)
            val now = System.currentTimeMillis()
            val page = PageContentData(
                pageId = sharedContentStore.allocatePageIds(noteId, 1).single(),
                pageKind = NotePageKind.STANDARD,
                pageSize = defaults.defaultPageSize.copy(),
                background = defaults.defaultBackground.copy(params = defaults.defaultBackground.params.toMap()),
                createdAt = now,
                updatedAt = now,
            )
            val updated = (pages.take(index) + page + pages.drop(index)).withDerivedPageIndexes()
            sharedContentStore.savePageContents(noteId, updated)
            PageOperationResult(updated, page.pageId)
        }
    }

    override suspend fun movePage(noteId: Long, pageId: Long, targetPageIndex: Int): PageOperationResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val pages = sharedContentStore.loadPageContents(noteId)
            val sourceIndex = pages.indexOfFirst { it.pageId == pageId }
            if (sourceIndex < 0) return@withLock null
            val mutable = pages.toMutableList()
            val page = mutable.removeAt(sourceIndex)
            mutable.add(targetPageIndex.coerceIn(0, mutable.size), page)
            val updated = mutable.withDerivedPageIndexes()
            sharedContentStore.savePageContents(noteId, updated)
            PageOperationResult(updated, pageId)
        }
    }

    override suspend fun deletePage(noteId: Long, pageId: Long): PageOperationResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val pages = sharedContentStore.loadPageContents(noteId)
            if (pages.none { it.pageId == pageId }) return@withLock null
            val branchId = branchStore.activeBranchId(noteId)
            strokeBranchStore.deletePageElements(noteId, branchId, pageId)
            imageBranchStore.deletePageElements(noteId, branchId, pageId)
            sharedContentStore.deleteMathElementsOnPage(noteId, pageId)
            val remaining = pages.filterNot { it.pageId == pageId }.toMutableList()
            if (remaining.isEmpty()) {
                val defaults = sharedContentStore.readPageDefaults(noteId)
                val now = System.currentTimeMillis()
                remaining += PageContentData(
                    pageId = sharedContentStore.allocatePageIds(noteId, 1).single(),
                    pageKind = NotePageKind.STANDARD,
                    pageSize = defaults.defaultPageSize.copy(),
                    background = defaults.defaultBackground.copy(params = defaults.defaultBackground.params.toMap()),
                    createdAt = now,
                    updatedAt = now,
                )
            }
            val updated = remaining.withDerivedPageIndexes()
            sharedContentStore.savePageContents(noteId, updated)
            PageOperationResult(updated, pageId)
        }
    }

    override suspend fun copyPage(noteId: Long, pageId: Long, insertAtPageIndex: Int?): PageOperationResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val pages = sharedContentStore.loadPageContents(noteId)
            val sourceIndex = pages.indexOfFirst { it.pageId == pageId }
            if (sourceIndex < 0) return@withLock null
            val targetIndex = (insertAtPageIndex ?: sourceIndex + 1).coerceIn(0, pages.size)
            val now = System.currentTimeMillis()
            val copiedPage = pages[sourceIndex].copy(
                pageId = sharedContentStore.allocatePageIds(noteId, 1).single(),
                pageIndex = targetIndex,
                createdAt = now,
                updatedAt = now,
                pageSize = pages[sourceIndex].pageSize.copy(),
                background = pages[sourceIndex].background.copy(params = pages[sourceIndex].background.params.toMap()),
            )
            val updated = (pages.take(targetIndex) + copiedPage + pages.drop(targetIndex)).withDerivedPageIndexes()
            val branchIds = branchStore.ensureBranches(noteId).map { it.branchId }
            var nextStrokeId = strokeBranchStore.maxPersistedStrokeId(noteId, branchIds) + 1
            var nextImageId = imageBranchStore.maxPersistedImageObjectId(noteId, branchIds) + 1L
            val branchId = branchStore.activeBranchId(noteId)
            strokeBranchStore.copyPageElements(noteId, branchId, pageId, copiedPage.pageId, targetIndex) { nextStrokeId++ }
            imageBranchStore.copyPageElements(noteId, branchId, pageId, copiedPage.pageId, targetIndex) { nextImageId++ }
            sharedContentStore.copyMathElementsOnPage(noteId, pageId, copiedPage.pageId, targetIndex)
            sharedContentStore.savePageContents(noteId, updated)
            strokeManager.ensureNextIdAtLeast(nextStrokeId)
            PageOperationResult(updated, copiedPage.pageId)
        }
    }

    override suspend fun updatePageSize(noteId: Long, pageId: Long, pageSize: PageSizeData): PageOperationResult? =
        updatePageMetadata(noteId, pageId) { page -> page.copy(pageSize = pageSize.copy(), updatedAt = System.currentTimeMillis()) }

    override suspend fun updatePageBackground(noteId: Long, pageId: Long, background: PageBackgroundData): PageOperationResult? =
        updatePageMetadata(noteId, pageId) { page ->
            page.copy(
                pageKind = if (background.kind == PageBackgroundKind.PDF_PAGE) NotePageKind.PDF else page.pageKind,
                background = background.copy(params = background.params.toMap()),
                updatedAt = System.currentTimeMillis(),
            )
        }

    private suspend fun updatePageMetadata(
        noteId: Long,
        pageId: Long,
        update: (PageContentData) -> PageContentData,
    ): PageOperationResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val pages = sharedContentStore.loadPageContents(noteId)
            if (pages.none { it.pageId == pageId }) return@withLock null
            val updated = pages.map { page -> if (page.pageId == pageId) update(page) else page }.withDerivedPageIndexes()
            sharedContentStore.savePageContents(noteId, updated)
            PageOperationResult(updated, pageId)
        }
    }

    override suspend fun saveImageObjects(noteId: Long, branchId: String, imageObjects: List<ImageObjectData>) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                val pages = sharedContentStore.loadPageContents(noteId)
                imageBranchStore.writeImageObjects(
                    noteId,
                    branchId,
                    imageObjects.map { image ->
                        val pageId = image.pageId.takeIf { it > 0L } ?: pages.getOrNull(image.pageIndex)?.pageId ?: 0L
                        image.copy(pageId = pageId)
                    },
                )
            }
        }
    }

    override suspend fun loadInkBranches(noteId: Long): List<InkBranchMeta> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            branchStore.ensureBranches(noteId)
        }
    }

    override suspend fun loadInkBranchContent(noteId: Long, branchId: String): InkBranchContent = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val normalizedBranches = branchStore.ensureBranches(noteId)
            val resolvedBranchId = normalizedBranches.firstOrNull { it.branchId == branchId }?.branchId
                ?: DEFAULT_INK_BRANCH_ID
            val pages = sharedContentStore.loadPageContents(noteId)
            val indexById = pages.mapIndexed { index, page -> page.pageId to index }.toMap()
            val strokes = strokeBranchStore.readMergedStrokes(noteId, resolvedBranchId).map { stroke ->
                val pageId = stroke.pageId.takeIf { it > 0L } ?: pages.getOrNull(stroke.pageIndex)?.pageId ?: 0L
                stroke.copy(pageId = pageId, pageIndex = indexById[pageId] ?: stroke.pageIndex)
            }
            val imageObjects = imageBranchStore.readImageObjects(noteId, resolvedBranchId).map { image ->
                val pageId = image.pageId.takeIf { it > 0L } ?: pages.getOrNull(image.pageIndex)?.pageId ?: 0L
                image.copy(pageId = pageId, pageIndex = indexById[pageId] ?: image.pageIndex)
            }
            val operations = strokeBranchStore.readOperations(noteId, resolvedBranchId)
            val maxStrokeId = strokeBranchStore
                .maxPersistedStrokeId(noteId, normalizedBranches.map { it.branchId })
                .coerceAtLeast(strokes.maxOfOrNull { it.id } ?: 0)
            strokeManager.ensureNextIdAtLeast(maxStrokeId + 1)
            InkBranchContent(
                branchId = resolvedBranchId,
                strokes = strokes,
                imageObjects = imageObjects,
                pendingOperationCount = operations.size,
            )
        }
    }

    override suspend fun createInkBranch(noteId: Long, name: String): InkBranchMeta = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val sourceBranchId = branchStore.activeBranchId(noteId)
            val created = branchStore.createBranchDraft(noteId, name)
            val sourceStrokes = strokeBranchStore.readMergedStrokeData(noteId, sourceBranchId).values.toList()
            strokeBranchStore.writeSnapshot(noteId, created.branchId, sourceStrokes)
            imageBranchStore.copyImageObjects(noteId, sourceBranchId, created.branchId)
            val committed = branchStore.commitCreatedBranch(noteId, created)
            android.util.Log.d(TAG, "createInkBranch noteId=$noteId id=${committed.branchId} name=${committed.name} sourceBranchId=$sourceBranchId")
            committed
        }
    }

    override suspend fun createEmptyInkBranch(noteId: Long, name: String): InkBranchMeta = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val created = branchStore.createBranchDraft(noteId, name)
            strokeBranchStore.initializeEmptyBranch(noteId, created.branchId)
            imageBranchStore.initializeEmptyBranchImages(noteId, created.branchId)
            val committed = branchStore.commitCreatedBranch(noteId, created)
            android.util.Log.d(TAG, "createEmptyInkBranch noteId=$noteId id=${committed.branchId} name=${committed.name}")
            committed
        }
    }

    override suspend fun renameInkBranch(noteId: Long, branchId: String, name: String): List<InkBranchMeta> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            branchStore.renameBranch(noteId, branchId, name)
        }
    }

    override suspend fun duplicateInkBranch(noteId: Long, sourceBranchId: String, name: String): InkBranchMeta = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val branches = branchStore.ensureBranches(noteId)
            val resolvedSourceBranchId = branches.firstOrNull { it.branchId == sourceBranchId }?.branchId
                ?: branchStore.activeBranchId(noteId)
            val created = branchStore.createBranchDraft(noteId, name)
            val sourceStrokes = strokeBranchStore.readMergedStrokeData(noteId, resolvedSourceBranchId).values.toList()
            strokeBranchStore.writeSnapshot(noteId, created.branchId, sourceStrokes)
            imageBranchStore.copyImageObjects(noteId, resolvedSourceBranchId, created.branchId)
            val committed = branchStore.commitCreatedBranch(noteId, created)
            android.util.Log.d(TAG, "duplicateInkBranch noteId=$noteId id=${committed.branchId} name=${committed.name} sourceBranchId=$resolvedSourceBranchId")
            committed
        }
    }

    override suspend fun deleteInkBranch(noteId: Long, branchId: String): List<InkBranchMeta> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val result = branchStore.deleteBranch(noteId, branchId)
            if (result.deletedBranchId != null) {
                fileStore.deleteBranchDir(noteId, result.deletedBranchId)
            }
            result.branches
        }
    }

    override suspend fun setActiveInkBranch(noteId: Long, branchId: String): List<InkBranchMeta> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            branchStore.setActiveBranch(noteId, branchId)
        }
    }

    override suspend fun importImage(
        noteId: Long,
        branchId: String,
        sourceUri: Uri,
        pageIndex: Int,
        pageWidthPx: Float,
        pageHeightPx: Float,
        pageId: Long?,
    ): ImageImportResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            if (pageWidthPx <= 0f || pageHeightPx <= 0f) {
                return@withLock null
            }
            val imageExtension = sharedContentStore.resolveSupportedImageExtension(sourceUri) ?: run {
                android.util.Log.w(TAG, "importImage unsupported source uri=$sourceUri type=${context.contentResolver.getType(sourceUri)}")
                return@withLock null
            }
            val imageAssetsDir = fileStore.ensureImageAssetsDir(noteId)
            val targetFileName = "image_${UUID.randomUUID()}.$imageExtension"
            val targetFile = File(imageAssetsDir, targetFileName)

            try {
                context.contentResolver.openInputStream(sourceUri)?.use { input ->
                    FileOutputStream(targetFile).use { output ->
                        input.copyTo(output)
                    }
                } ?: run {
                    android.util.Log.w(TAG, "importImage failed: cannot open input stream uri=$sourceUri")
                    return@withLock null
                }
            } catch (t: Throwable) {
                android.util.Log.e(TAG, "importImage failed during file copy noteId=$noteId", t)
                targetFile.delete()
                return@withLock null
            }

            val dimensions = sharedContentStore.readBitmapDimensions(targetFile) ?: run {
                android.util.Log.w(TAG, "importImage failed: unable to decode bounds file=${targetFile.absolutePath}")
                targetFile.delete()
                return@withLock null
            }

            val branches = branchStore.ensureBranches(noteId)
            val existingObjects = imageBranchStore.readImageObjects(noteId, branchId)
            val nextId = imageBranchStore.maxPersistedImageObjectId(noteId, branches.map { it.branchId }) + 1L
            val targetSize = sharedContentStore.fitImageSize(
                intrinsicWidth = dimensions.first,
                intrinsicHeight = dimensions.second,
                pageWidthPx = pageWidthPx,
                pageHeightPx = pageHeightPx,
            )
            val imageObject = ImageObjectData(
                id = nextId,
                pageIndex = pageIndex.coerceAtLeast(0),
                pageId = pageId ?: sharedContentStore.loadPageContents(noteId).getOrNull(pageIndex)?.pageId ?: 0L,
                sourcePath = "images/$targetFileName",
                xOnPage = ((pageWidthPx - targetSize.first) * 0.5f).coerceAtLeast(0f),
                yOnPage = ((pageHeightPx - targetSize.second) * 0.5f).coerceAtLeast(0f),
                width = targetSize.first,
                height = targetSize.second,
                intrinsicWidth = dimensions.first,
                intrinsicHeight = dimensions.second,
            )
            val updatedObjects = (existingObjects + imageObject).normalizedImageObjects()
            imageBranchStore.writeImageObjects(noteId, branchId, updatedObjects)

            android.util.Log.d(TAG, "importImage success noteId=$noteId branchId=$branchId path=${imageObject.sourcePath} page=${imageObject.pageIndex} size=${imageObject.width}x${imageObject.height}")
            ImageImportResult(imageObject = imageObject, sourcePath = imageObject.sourcePath)
        }
    }

    override suspend fun importPdf(noteId: Long, sourceUri: Uri, insertAtPageIndex: Int?): PdfImportResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val pdfAssetsDir = fileStore.ensurePdfAssetsDir(noteId)
            val sourceFileName = try {
                resolveSourceFileName(sourceUri)
            } catch (t: Throwable) {
                "imported_pdf_${UUID.randomUUID()}"
            }
            val safeFileName = if (sourceFileName.endsWith(".pdf", ignoreCase = true)) sourceFileName else "$sourceFileName.pdf"
            val targetFileName = pdfAssetsDir.uniqueFileName(safeFileName.sanitizeFileName().ifBlank { "imported.pdf" })
            val targetFile = File(pdfAssetsDir, targetFileName)

            try {
                context.contentResolver.openInputStream(sourceUri)?.use { input ->
                    FileOutputStream(targetFile).use { output ->
                        input.copyTo(output)
                    }
                } ?: run {
                    android.util.Log.w(TAG, "importPdf failed: cannot open input stream uri=$sourceUri")
                    return@withLock null
                }
            } catch (t: Throwable) {
                android.util.Log.e(TAG, "importPdf failed during file copy noteId=$noteId", t)
                targetFile.delete()
                return@withLock null
            }

            val pdfiumBackend = PdfiumBackend(context)
            val handle = try {
                pdfiumBackend.openDocument(targetFile)
            } catch (t: Throwable) {
                android.util.Log.e(TAG, "importPdf failed: cannot open pdf document noteId=$noteId", t)
                targetFile.delete()
                return@withLock null
            } ?: run {
                android.util.Log.e(TAG, "importPdf failed: cannot open pdf document noteId=$noteId")
                targetFile.delete()
                return@withLock null
            }

            val pageCount = handle.pageCount

            if (pageCount <= 0) {
                handle.close()
                targetFile.delete()
                android.util.Log.w(TAG, "importPdf skipped: zero-page PDF noteId=$noteId")
                return@withLock null
            }

            val explicitExistingContents = sharedContentStore.loadPageContents(noteId)
            val insertedPageStart = (insertAtPageIndex ?: explicitExistingContents.size).coerceIn(0, explicitExistingContents.size)

            val relativePath = "pdf/$targetFileName"
            val importedEntries = ArrayList<PageContentData>(pageCount)
            val pageIds = sharedContentStore.allocatePageIds(noteId, pageCount)
            
            val dimensions = try {
                val pageDims = (0 until pageCount).map { idx ->
                    pdfiumBackend.getPageDimensions(handle, idx)?.let { size ->
                        size.width.toFloat() to size.height.toFloat()
                    }
                }
                val firstValid = pageDims.firstOrNull { it != null } ?: (595f to 842f)
                pageDims.map { it ?: firstValid }
            } catch (t: Throwable) {
                android.util.Log.w(TAG, "importPdf failed to extract dimensions from Pdfium noteId=$noteId, using fallback", t)
                null
            }

            for (sourcePageIndex in 0 until pageCount) {
                try {
                    val (width, height) = dimensions?.getOrNull(sourcePageIndex) ?: (595f to 842f)
                    importedEntries += PageContentData(
                        pageId = pageIds[sourcePageIndex],
                        pageIndex = insertedPageStart + sourcePageIndex,
                        pageKind = NotePageKind.PDF,
                        pageSize = PageSizeData(width = width, height = height),
                        background = PageBackgroundData(
                            kind = PageBackgroundKind.PDF_PAGE,
                            assetPath = relativePath,
                            pdfSourcePageIndex = sourcePageIndex,
                            pdfSourceWidth = width,
                            pdfSourceHeight = height,
                        ),
                        createdAt = System.currentTimeMillis(),
                        updatedAt = System.currentTimeMillis(),
                    )
                } catch (t: Throwable) {
                    android.util.Log.w(TAG, "importPdf page metadata fallback noteId=$noteId page=$sourcePageIndex", t)
                    importedEntries += PageContentData(
                        pageId = pageIds[sourcePageIndex],
                        pageIndex = insertedPageStart + sourcePageIndex,
                        pageKind = NotePageKind.PDF,
                        pageSize = PageSizeData(width = 595f, height = 842f),
                        background = PageBackgroundData(
                            kind = PageBackgroundKind.PDF_PAGE,
                            assetPath = relativePath,
                            pdfSourcePageIndex = sourcePageIndex,
                            pdfSourceWidth = 595f,
                            pdfSourceHeight = 842f,
                        ),
                        createdAt = System.currentTimeMillis(),
                        updatedAt = System.currentTimeMillis(),
                    )
                }
            }

            val updatedPageContents = (
                explicitExistingContents.take(insertedPageStart) +
                    importedEntries +
                    explicitExistingContents.drop(insertedPageStart)
                ).withDerivedPageIndexes()

            sharedContentStore.savePageContents(noteId, updatedPageContents)

            handle.close()

            android.util.Log.d(TAG, "importPdf success noteId=$noteId path=$relativePath insertedStart=$insertedPageStart insertedCount=$pageCount")
            PdfImportResult(
                insertedPageStart = insertedPageStart,
                insertedPageCount = pageCount,
                sourcePath = relativePath
            )
        }
    }

    override suspend fun saveMathWidgets(noteId: Long, pageIndex: Int, widgets: List<MathWidget>): String? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val branchId = branchStore.activeBranchId(noteId)
            saveMathWidgetsLocked(noteId, branchId, pageIndex, widgets)
        }
    }

    private fun saveMathWidgetsLocked(noteId: Long, previewBranchId: String, pageIndex: Int, widgets: List<MathWidget>): String? {
        val pages = sharedContentStore.loadPageContents(noteId)
        val mergedWidgets = sharedContentStore.replaceMathWidgetsOnPage(
            noteId,
            pageIndex,
            pages.getOrNull(pageIndex)?.pageId,
            widgets.map { it.withResolvedNotePageIdentity(pages) },
        )
        val strokes = strokeBranchStore.readMergedStrokes(noteId, previewBranchId)
        android.util.Log.d(
            TAG,
            "saveMathWidgets noteId=$noteId branchId=$previewBranchId pageIndex=$pageIndex incoming=${widgets.size} merged=${mergedWidgets.size} strokesForPreview=${strokes.size}"
        )
        return try {
            generatePreview(noteId, strokes, mergedWidgets)
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException) {
                throw t
            }
            android.util.Log.w(TAG, "generatePreview for math failed noteId=$noteId branchId=$previewBranchId", t)
            null
        }
    }

    override suspend fun appendAdd(noteId: Long, stroke: Stroke) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                val branchId = branchStore.activeBranchId(noteId)
                strokeBranchStore.appendAdd(noteId, branchId, stroke.withResolvedPageIdentity(sharedContentStore.loadPageContents(noteId)))
            }
        }
    }

    override suspend fun appendMutations(noteId: Long, mutations: List<BranchNoteMutation>) {
        if (mutations.isEmpty()) {
            return
        }
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                val groupedOperations = ArrayList<Pair<String, MutableList<NoteOperation>>>()
                mutations.forEach { mutation ->
                    val operation = when (mutation.type) {
                        OpType.ADD -> {
                            val stroke = mutation.stroke ?: return@forEach
                            val strokeData = strokeManager.toStrokeData(
                                stroke.withResolvedPageIdentity(sharedContentStore.loadPageContents(noteId)),
                            )
                            if (strokeData.points.isEmpty()) {
                                android.util.Log.w(TAG, "appendMutations skipped empty points noteId=$noteId branchId=${mutation.branchId} strokeId=${stroke.id}")
                                return@forEach
                            }
                            NoteOperation(type = OpType.ADD, stroke = strokeData)
                        }
                        OpType.REMOVE_MANY -> NoteOperation(type = OpType.REMOVE_MANY, targetIds = mutation.targetIds)
                        OpType.CLEAR -> NoteOperation(type = OpType.CLEAR)
                    }
                    val bucket = groupedOperations.lastOrNull()?.takeIf { it.first == mutation.branchId }?.second
                    if (bucket != null) {
                        bucket += operation
                    } else {
                        groupedOperations += mutation.branchId to mutableListOf(operation)
                    }
                }
                groupedOperations.forEach { (branchId, operations) ->
                    strokeBranchStore.appendOperations(noteId, branchId, operations)
                }
            }
        }
    }

    override suspend fun appendAdd(noteId: Long, branchId: String, stroke: Stroke) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                strokeBranchStore.appendAdd(noteId, branchId, stroke.withResolvedPageIdentity(sharedContentStore.loadPageContents(noteId)))
            }
        }
    }

    override suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                val branchId = branchStore.activeBranchId(noteId)
                strokeBranchStore.appendRemoveMany(noteId, branchId, targetIds)
            }
        }
    }

    override suspend fun appendRemoveMany(noteId: Long, branchId: String, targetIds: List<Int>) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                strokeBranchStore.appendRemoveMany(noteId, branchId, targetIds)
            }
        }
    }

    override suspend fun appendClear(noteId: Long) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                val branchId = branchStore.activeBranchId(noteId)
                strokeBranchStore.appendClear(noteId, branchId)
            }
        }
    }

    override suspend fun appendClear(noteId: Long, branchId: String) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                strokeBranchStore.appendClear(noteId, branchId)
            }
        }
    }

    override suspend fun compact(noteId: Long, strokes: List<Stroke>): String? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val branchId = branchStore.activeBranchId(noteId)
            compactLocked(noteId, branchId, strokes)
        }
    }

    override suspend fun compact(noteId: Long, branchId: String, strokes: List<Stroke>): String? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            compactLocked(noteId, branchId, strokes)
        }
    }

    private fun compactLocked(noteId: Long, branchId: String, strokes: List<Stroke>): String? {
        val pages = sharedContentStore.loadPageContents(noteId)
        val previewStrokes = strokeBranchStore.compact(
            noteId,
            branchId,
            strokes.map { it.withResolvedPageIdentity(pages) },
        )
        return try {
            generatePreview(noteId, previewStrokes, sharedContentStore.readMathWidgets(noteId))
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException) {
                throw t
            }
            android.util.Log.w(TAG, "generatePreview failed noteId=$noteId branchId=$branchId", t)
            null
        }
    }

    override fun deleteNoteFiles(noteId: Long) {
        fileStore.deleteNoteFiles(noteId)
    }

    override fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long) {
        fileStore.copyNoteFiles(sourceNoteId, targetNoteId)
    }

    private fun generatePreview(noteId: Long, strokes: List<Stroke>, mathWidgets: List<MathWidget> = emptyList()): String? {
        val previewMathWidgets = resolvePreviewMathWidgets(mathWidgets)
        if (strokes.isEmpty() && previewMathWidgets.isEmpty()) {
            android.util.Log.d(TAG, "generatePreview skipped noteId=$noteId no strokes/math")
            return null
        }

        val previewSize = 512
        val bitmap = Bitmap.createBitmap(previewSize, previewSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)

        val bounds = android.graphics.RectF()
        var hasBounds = false
        strokes.forEach { stroke ->
            if (stroke.points.isNotEmpty()) {
                stroke.points.forEach { point ->
                    if (!hasBounds) {
                        bounds.set(point.x, point.y, point.x, point.y)
                        hasBounds = true
                    } else {
                        if (point.x < bounds.left) bounds.left = point.x
                        if (point.x > bounds.right) bounds.right = point.x
                        if (point.y < bounds.top) bounds.top = point.y
                        if (point.y > bounds.bottom) bounds.bottom = point.y
                    }
                }
            } else {
                val strokeBounds = stroke.bounds ?: return@forEach
                if (!hasBounds) {
                    bounds.set(strokeBounds)
                    hasBounds = true
                } else {
                    bounds.union(strokeBounds)
                }
            }
        }

        previewMathWidgets.forEach { widget ->
            val widgetBounds = widget.bounds
            if (widgetBounds.width() > 0f && widgetBounds.height() > 0f) {
                if (!hasBounds) {
                    bounds.set(widgetBounds)
                    hasBounds = true
                } else {
                    bounds.union(widgetBounds)
                }
            }
        }

        if (!hasBounds || bounds.width() <= 0f || bounds.height() <= 0f) {
            android.util.Log.w(
                TAG,
                "generatePreview skipped noteId=$noteId invalid bounds strokes=${strokes.size} math=${previewMathWidgets.size} bounds=$bounds"
            )
            return null
        }

        val scaleX = (previewSize - 32f) / bounds.width()
        val scaleY = (previewSize - 32f) / bounds.height()
        val scale = minOf(scaleX, scaleY)
        val offsetX = (previewSize - bounds.width() * scale) * 0.5f - bounds.left * scale
        val offsetY = (previewSize - bounds.height() * scale) * 0.5f - bounds.top * scale

        canvas.save()
        canvas.translate(offsetX, offsetY)
        canvas.scale(scale, scale)

        if (previewMathWidgets.isNotEmpty()) {
            val previewViewport = android.graphics.RectF(bounds)
            val mathRenderer = mathWidgetRenderer
            previewMathWidgets
                .filter { widget -> widget.isEmbedWidget() }
                .forEach { widget ->
                    canvas.drawMathWidget(widget, previewViewport, zoom = 1f, renderer = mathRenderer)
                }
        }

        strokes.forEach { stroke ->
            StrokePreviewRenderer.drawStroke(canvas, stroke)
        }

        if (previewMathWidgets.isNotEmpty()) {
            val previewViewport = android.graphics.RectF(bounds)
            val mathRenderer = mathWidgetRenderer
            previewMathWidgets
                .filterNot { widget -> widget.isEmbedWidget() }
                .forEach { widget ->
                    canvas.drawMathWidget(widget, previewViewport, zoom = 1f, renderer = mathRenderer)
                }
        }

        canvas.restore()

        val previewFile = fileStore.previewFile(noteId)
        previewFile.parentFile?.mkdirs()
        FileOutputStream(previewFile).use { outputStream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
        }
        android.util.Log.d(
            TAG,
            "generatePreview success noteId=$noteId path=${previewFile.absolutePath} bytes=${previewFile.length()} strokes=${strokes.size} math=${previewMathWidgets.size} bounds=$bounds"
        )
        bitmap.recycle()
        return previewFile.absolutePath
    }
}

internal fun resolvePreviewMathWidgets(mathWidgets: List<MathWidget>): List<MathWidget> {
    return resolveMathEmbedWidgets(mathWidgets).filter { it.isRenderableOnMainNote() }
}

private fun String.sanitizeFileName(): String {
    return replace(Regex("[^A-Za-z0-9._-]"), "_")
}

private fun File.uniqueFileName(preferredName: String): String {
    val safeName = preferredName.ifBlank { "imported.pdf" }
    val dotIndex = safeName.lastIndexOf('.').takeIf { it > 0 }
    val baseName = dotIndex?.let { safeName.substring(0, it) } ?: safeName
    val extension = dotIndex?.let { safeName.substring(it) }.orEmpty()
    var candidate = safeName
    var suffix = 1
    while (File(this, candidate).exists()) {
        candidate = "$baseName-$suffix$extension"
        suffix += 1
    }
    return candidate
}

internal fun normalizedSupportedImageExtension(extension: String?): String? {
    return when (extension?.lowercase()) {
        "jpg", "jpeg" -> "jpg"
        "png" -> "png"
        "webp" -> "webp"
        "bmp" -> "bmp"
        else -> null
    }
}

internal fun List<ImageObjectData>.normalizedImageObjects(): List<ImageObjectData> {
    return asSequence()
        .filter { imageObject ->
            imageObject.id > 0L &&
                imageObject.sourcePath.isNotBlank() &&
                imageObject.pageId > 0L &&
                imageObject.pageIndex >= 0 &&
                imageObject.width > 0f &&
                imageObject.height > 0f &&
                imageObject.xOnPage.isFinite() &&
                imageObject.yOnPage.isFinite() &&
                imageObject.width.isFinite() &&
                imageObject.height.isFinite()
        }
        .sortedWith(compareBy<ImageObjectData> { it.pageIndex }.thenBy { it.id })
        .toList()
}

private fun List<PageContentData>.withDerivedPageIndexes(): List<PageContentData> {
    return mapIndexed { index, page -> page.copy(pageIndex = index) }
}

private fun Stroke.withResolvedPageIdentity(pages: List<PageContentData>): Stroke {
    val resolvedPageId = pageId.takeIf { it > 0L } ?: pages.getOrNull(pageIndex)?.pageId ?: 0L
    val resolvedPageIndex = pages.indexOfFirst { it.pageId == resolvedPageId }.takeIf { it >= 0 } ?: pageIndex
    return copy(pageId = resolvedPageId, pageIndex = resolvedPageIndex)
}

private fun MathWidget.withResolvedNotePageIdentity(pages: List<PageContentData>): MathWidget {
    val noteIndex = notePageIndexForCanvas() ?: return this
    val resolvedPageId = notePageId ?: pages.getOrNull(noteIndex)?.pageId ?: return this
    val resolvedPageIndex = pages.indexOfFirst { it.pageId == resolvedPageId }.takeIf { it >= 0 } ?: noteIndex
    return copy(
        notePageId = resolvedPageId,
        pageIndex = notePageIndexToStoredMathPageIndex(resolvedPageIndex),
    )
}

internal fun resolveSourceFileName(uri: Uri): String {
    val candidate = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    return candidate ?: "imported"
}

private fun StrokeData.isRebuildable(): Boolean {
    if (id <= 0 || width <= 0f || !width.isFinite()) {
        return false
    }
    if (points.isEmpty()) {
        return false
    }
    return points.all { point ->
        point.x.isFinite() && point.y.isFinite() && point.p.isFinite() && point.t >= 0L
    }
}
