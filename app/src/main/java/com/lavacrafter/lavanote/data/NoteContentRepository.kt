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
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.webkit.MimeTypeMap
import com.lavacrafter.notes.StrokePreviewRenderer
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetRenderer
import com.lavacrafter.notes.math.drawMathWidget
import com.lavacrafter.notes.math.ensureNextMathDependencyGroupIdAtLeast
import com.lavacrafter.notes.math.ensureNextMathWidgetIdAtLeast
import com.lavacrafter.notes.math.nextMathWidgetId
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DocumentSource
import com.lavacrafter.notes.data.MathSnapshot
import com.lavacrafter.notes.data.toMathWidget
import com.lavacrafter.notes.data.toSnapshot
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PenMode
import com.lavacrafter.notes.model.ToolType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import io.legere.pdfiumandroid.PdfiumCore
import java.io.File
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.LinkedHashMap
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.round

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

    private data class InkBranchFiles(
        val snapshotFile: File,
        val operationFile: File,
    )

    @Serializable
    private data class LegacyPdfAnnotationSetData(
        val annotationSetId: String,
        val name: String,
        val createdAt: Long,
        val updatedAt: Long,
        val visible: Boolean = true,
        val active: Boolean = false,
        val colorTag: Int? = null,
        val locked: Boolean = false,
    )

    @Serializable
    private data class LegacyPdfAnnotationSetSnapshot(
        val version: Int = 1,
        val sets: List<LegacyPdfAnnotationSetData> = emptyList(),
    )

    // 2 MB upper bound to avoid OOM/crash when operation log is partially written after process kill.
    private val maxOperationPayloadSize = 2 * 1024 * 1024
    private val proto = ProtoBuf
    private val fileStore = NoteContentFileStore(context)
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

    private fun strokeDataPageSummary(strokes: Collection<StrokeData>): String {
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
            migrateLegacyStorageIfNeeded(noteId)
            val activeBranchId = activeInkBranchIdLocked(noteId)
            val activeBranchFiles = branchFiles(noteId, activeBranchId)
            val mathSnapshotFile = fileStore.mathSnapshotFile(noteId)
            android.util.Log.d(
                TAG,
                "loadNote start noteId=$noteId branchId=$activeBranchId snapshotExists=${activeBranchFiles.snapshotFile.exists()} snapshotBytes=${activeBranchFiles.snapshotFile.length()} opsExists=${activeBranchFiles.operationFile.exists()} opsBytes=${activeBranchFiles.operationFile.length()} mathExists=${mathSnapshotFile.exists()} mathBytes=${mathSnapshotFile.length()}"
            )
            val pageContents = refreshPdfPageDimensionsIfNeeded(noteId, readPageContents(noteId))
            val inkBranches = ensureInkBranches(noteId, persistIfMissing = fileStore.noteDir(noteId).exists())
            val resolvedActiveBranchId = inkBranches.firstOrNull { it.active }?.branchId ?: DEFAULT_INK_BRANCH_ID
            val rebuilt = readMergedStrokes(noteId, resolvedActiveBranchId)
            val operations = readOperations(noteId, resolvedActiveBranchId)
            val mathWidgets = readMathWidgets(noteId)
            val imageObjects = readImageObjects(noteId)
            android.util.Log.d(
                TAG,
                "loadNote done noteId=$noteId branchId=$resolvedActiveBranchId strokes=${rebuilt.size} pages=${strokePageSummary(rebuilt)} math=${mathWidgets.size} pageContents=${pageContents.size} images=${imageObjects.size} ops=${operations.size} (${operationSummary(operations)})"
            )
            if (rebuilt.isEmpty() && (activeBranchFiles.snapshotFile.exists() || activeBranchFiles.operationFile.exists())) {
                android.util.Log.w(
                    TAG,
                    "loadNote empty result noteId=$noteId branchId=$resolvedActiveBranchId despite persisted files snapshotBytes=${activeBranchFiles.snapshotFile.length()} opsBytes=${activeBranchFiles.operationFile.length()}"
                )
            }
            val maxStrokeId = maxPersistedStrokeId(noteId).coerceAtLeast(rebuilt.maxOfOrNull { it.id } ?: 0)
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
            mathWidgets = result.mathWidgets.filter { it.pageIndex == pageIndex }
        )
        android.util.Log.d(
            TAG,
            "loadPage noteId=$noteId pageIndex=$pageIndex strokes=${pageSnapshot.strokes.size} math=${pageSnapshot.mathWidgets.size}"
        )
        pageSnapshot
    }

    override suspend fun saveMathWidgets(noteId: Long, widgets: List<MathWidget>): String? {
        var previewPath: String? = null
        widgets.groupBy { it.pageIndex }.forEach { (pageIndex, pageWidgets) ->
            previewPath = saveMathWidgets(noteId, pageIndex, pageWidgets)
        }
        return previewPath
    }

    override fun noteContentFileStore(): NoteContentFileStore = fileStore

    override suspend fun loadPageContents(noteId: Long): List<PageContentData> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            refreshPdfPageDimensionsIfNeeded(noteId, readPageContents(noteId))
        }
    }

    private fun refreshPdfPageDimensionsIfNeeded(
        noteId: Long,
        pageContents: List<PageContentData>,
    ): List<PageContentData> {
        if (pageContents.none { it.type == PageContentType.PDF && !it.sourcePath.isNullOrBlank() }) {
            return pageContents
        }

        val backend = PdfiumBackend(context)
        val handlesByPath = LinkedHashMap<String, PdfiumDocumentHandle>()
        var changed = false
        val refreshed = pageContents.map { entry ->
            if (entry.type != PageContentType.PDF || entry.sourcePath.isNullOrBlank()) {
                return@map entry
            }

            val sourceFile = resolvePdfSourceFile(noteId, entry.sourcePath) ?: return@map entry
            val handle = handlesByPath.getOrPut(sourceFile.absolutePath) {
                backend.openDocument(sourceFile) ?: return@map entry
            }
            val dimensions = backend.getPageDimensions(handle, entry.sourcePageIndex) ?: return@map entry
            val width = dimensions.width.toFloat()
            val height = dimensions.height.toFloat()
            if (width <= 0f || height <= 0f) {
                return@map entry
            }
            if (kotlin.math.abs(entry.sourcePageWidth - width) < 0.5f && kotlin.math.abs(entry.sourcePageHeight - height) < 0.5f) {
                entry
            } else {
                changed = true
                entry.copy(sourcePageWidth = width, sourcePageHeight = height)
            }
        }

        handlesByPath.values.forEach { handle ->
            try {
                handle.close()
            } catch (_: Throwable) {
                // Ignore close failures.
            }
        }

        if (changed) {
            writePageContentSnapshotAtomically(
                pageContentFile = fileStore.pageContentFile(noteId),
                snapshot = PageContentSnapshot(entries = refreshed),
            )
            android.util.Log.d(TAG, "refreshPdfPageDimensions noteId=$noteId updated=${refreshed.size}")
        }
        return refreshed
    }

    private fun resolvePdfSourceFile(noteId: Long, sourcePath: String): File? {
        val normalizedPath = sourcePath.removePrefix("./")
        val noteRelative = File(fileStore.noteDir(noteId), normalizedPath)
        if (noteRelative.exists()) {
            return noteRelative
        }

        val pdfRelativePath = normalizedPath.removePrefix("pdf/")
        val pdfAsset = File(fileStore.pdfAssetsDir(noteId), pdfRelativePath)
        if (pdfAsset.exists()) {
            return pdfAsset
        }

        return if (normalizedPath.startsWith("/")) {
            File(normalizedPath).takeIf { it.exists() }
        } else {
            null
        }
    }

    override suspend fun savePageContents(noteId: Long, pageContents: List<PageContentData>) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                fileStore.ensureNoteDir(noteId)
                val normalized = PageLayout.canonicalPageContents(
                    pageContents = pageContents,
                    minimumPageCount = pageContents.maxOfOrNull { it.pageIndex + 1 } ?: 0
                )
                writePageContentSnapshotAtomically(
                    pageContentFile = fileStore.pageContentFile(noteId),
                    snapshot = PageContentSnapshot(entries = normalized)
                )
                android.util.Log.d(TAG, "savePageContents noteId=$noteId entries=${normalized.size}")
            }
        }
    }

    override suspend fun saveImageObjects(noteId: Long, imageObjects: List<ImageObjectData>) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                migrateLegacyStorageIfNeeded(noteId)
                fileStore.ensureNoteDir(noteId)
                writeImageObjectSnapshotAtomically(
                    imageObjectFile = fileStore.imageObjectFile(noteId),
                    snapshot = ImageObjectSnapshot(objects = imageObjects.normalizedImageObjects())
                )
                android.util.Log.d(TAG, "saveImageObjects noteId=$noteId images=${imageObjects.size}")
            }
        }
    }

    override suspend fun loadInkBranches(noteId: Long): List<InkBranchMeta> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            migrateLegacyStorageIfNeeded(noteId)
            ensureInkBranches(noteId)
        }
    }

    override suspend fun loadInkBranchContent(noteId: Long, branchId: String): InkBranchContent = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            migrateLegacyStorageIfNeeded(noteId)
            val normalizedBranches = ensureInkBranches(noteId)
            val resolvedBranchId = normalizedBranches.firstOrNull { it.branchId == branchId }?.branchId
                ?: DEFAULT_INK_BRANCH_ID
            val strokes = readMergedStrokes(noteId, resolvedBranchId)
            val operations = readOperations(noteId, resolvedBranchId)
            val maxStrokeId = maxPersistedStrokeId(noteId).coerceAtLeast(strokes.maxOfOrNull { it.id } ?: 0)
            strokeManager.ensureNextIdAtLeast(maxStrokeId + 1)
            InkBranchContent(
                branchId = resolvedBranchId,
                strokes = strokes,
                pendingOperationCount = operations.size,
            )
        }
    }

    override suspend fun createInkBranch(noteId: Long, name: String): InkBranchMeta = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            migrateLegacyStorageIfNeeded(noteId)
            val existingBranches = ensureInkBranches(noteId)
            val sourceBranchId = existingBranches.firstOrNull { it.active }?.branchId ?: DEFAULT_INK_BRANCH_ID
            val now = System.currentTimeMillis()
            val resolvedName = name.trim().ifBlank { "Branch ${existingBranches.size + 1}" }
            val created = InkBranchMeta(
                branchId = "branch_${UUID.randomUUID()}",
                name = resolvedName,
                createdAt = now,
                updatedAt = now,
                active = true,
            )
            val updatedBranches = normalizeInkBranches(
                existingBranches.map { it.copy(active = false) } + created,
                now = now,
            )
            val sourceStrokes = readMergedStrokeData(noteId, sourceBranchId).values.toList()
            val targetFiles = branchFiles(noteId, created.branchId)
            fileStore.ensureBranchDir(noteId, created.branchId)
            writeSnapshotAtomically(
                targetFiles.snapshotFile,
                targetFiles.operationFile,
                NoteSnapshot(version = 4, strokes = sourceStrokes),
            )
            writeInkBranchSnapshotAtomically(
                branchesFile = fileStore.branchesFile(noteId),
                snapshot = InkBranchSnapshot(branches = updatedBranches),
            )
            android.util.Log.d(TAG, "createInkBranch noteId=$noteId id=${created.branchId} name=${created.name} sourceBranchId=$sourceBranchId")
            created
        }
    }

    override suspend fun setActiveInkBranch(noteId: Long, branchId: String): List<InkBranchMeta> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            migrateLegacyStorageIfNeeded(noteId)
            val existingBranches = ensureInkBranches(noteId)
            if (existingBranches.none { it.branchId == branchId }) {
                return@withLock existingBranches
            }
            val now = System.currentTimeMillis()
            val updatedBranches = normalizeInkBranches(
                existingBranches.map { branch ->
                    if (branch.branchId == branchId) {
                        branch.copy(active = true, updatedAt = now)
                    } else {
                        branch.copy(active = false)
                    }
                },
                now = now,
            )
            writeInkBranchSnapshotAtomically(
                branchesFile = fileStore.branchesFile(noteId),
                snapshot = InkBranchSnapshot(branches = updatedBranches),
            )
            updatedBranches
        }
    }

    override suspend fun importImage(
        noteId: Long,
        sourceUri: Uri,
        pageIndex: Int,
        pageWidthPx: Float,
        pageHeightPx: Float
    ): ImageImportResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            migrateLegacyStorageIfNeeded(noteId)
            if (pageWidthPx <= 0f || pageHeightPx <= 0f) {
                return@withLock null
            }
            val imageExtension = resolveSupportedImageExtension(sourceUri) ?: run {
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

            val dimensions = readBitmapDimensions(targetFile) ?: run {
                android.util.Log.w(TAG, "importImage failed: unable to decode bounds file=${targetFile.absolutePath}")
                targetFile.delete()
                return@withLock null
            }

            val existingObjects = readImageObjects(noteId)
            val nextId = (existingObjects.maxOfOrNull { it.id } ?: 0L) + 1L
            val targetSize = fitImageSize(
                intrinsicWidth = dimensions.first,
                intrinsicHeight = dimensions.second,
                pageWidthPx = pageWidthPx,
                pageHeightPx = pageHeightPx,
            )
            val imageObject = ImageObjectData(
                id = nextId,
                pageIndex = pageIndex.coerceAtLeast(0),
                sourcePath = "images/$targetFileName",
                xOnPage = ((pageWidthPx - targetSize.first) * 0.5f).coerceAtLeast(0f),
                yOnPage = ((pageHeightPx - targetSize.second) * 0.5f).coerceAtLeast(0f),
                width = targetSize.first,
                height = targetSize.second,
                intrinsicWidth = dimensions.first,
                intrinsicHeight = dimensions.second,
            )
            val updatedObjects = (existingObjects + imageObject).normalizedImageObjects()
            writeImageObjectSnapshotAtomically(
                imageObjectFile = fileStore.imageObjectFile(noteId),
                snapshot = ImageObjectSnapshot(objects = updatedObjects)
            )

            android.util.Log.d(TAG, "importImage success noteId=$noteId path=${imageObject.sourcePath} page=${imageObject.pageIndex} size=${imageObject.width}x${imageObject.height}")
            ImageImportResult(imageObject = imageObject, sourcePath = imageObject.sourcePath)
        }
    }

    override suspend fun importPdf(noteId: Long, sourceUri: Uri, insertAtPageIndex: Int?): PdfImportResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            migrateLegacyStorageIfNeeded(noteId)
            val pdfAssetsDir = fileStore.ensurePdfAssetsDir(noteId)
            val sourceFileName = try {
                resolveSourceFileName(sourceUri)
            } catch (t: Throwable) {
                "imported_pdf_${UUID.randomUUID()}"
            }
            val safeFileName = if (sourceFileName.endsWith(".pdf", ignoreCase = true)) sourceFileName else "$sourceFileName.pdf"
            val targetFileName = safeFileName.sanitizeFileName()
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

            val existingContents = readPageContents(noteId)
            val branches = ensureInkBranches(noteId, persistIfMissing = fileStore.noteDir(noteId).exists())
            val branchIds = branches.map { it.branchId }.ifEmpty { listOf(DEFAULT_INK_BRANCH_ID) }
            val allBranchStrokes = branchIds.flatMap { branchId -> readMergedStrokeData(noteId, branchId).values }
            val allMathWidgets = readMathWidgets(noteId)
            val allImageObjects = readImageObjects(noteId)
            val highestKnownPageIndex = maxOf(
                existingContents.maxOfOrNull { it.pageIndex } ?: -1,
                allBranchStrokes.maxOfOrNull { it.pageIndex } ?: -1,
                allMathWidgets.maxOfOrNull { it.pageIndex } ?: -1,
                allImageObjects.maxOfOrNull { it.pageIndex } ?: -1
            )
            val explicitExistingContents = PageLayout.canonicalPageContents(
                pageContents = existingContents,
                minimumPageCount = highestKnownPageIndex + 1
            )
            val insertedPageStart = (insertAtPageIndex ?: explicitExistingContents.size).coerceIn(0, explicitExistingContents.size)

            val relativePath = "pdf/$targetFileName"
            val importedEntries = ArrayList<PageContentData>(pageCount)
            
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
                        pageIndex = insertedPageStart + sourcePageIndex,
                        type = PageContentType.PDF,
                        sourcePath = relativePath,
                        sourcePageIndex = sourcePageIndex,
                        sourcePageWidth = width,
                        sourcePageHeight = height
                    )
                } catch (t: Throwable) {
                    android.util.Log.w(TAG, "importPdf page metadata fallback noteId=$noteId page=$sourcePageIndex", t)
                    importedEntries += PageContentData(
                        pageIndex = insertedPageStart + sourcePageIndex,
                        type = PageContentType.PDF,
                        sourcePath = relativePath,
                        sourcePageIndex = sourcePageIndex,
                        sourcePageWidth = 595f,
                        sourcePageHeight = 842f
                    )
                }
            }

            val shiftedPageContents = explicitExistingContents.map { entry ->
                if (entry.pageIndex >= insertedPageStart) {
                    entry.copy(pageIndex = entry.pageIndex + pageCount)
                } else {
                    entry
                }
            }
            val updatedPageContents = (shiftedPageContents + importedEntries).sortedBy { it.pageIndex }

            fileStore.ensureNoteDir(noteId)
            writePageContentSnapshotAtomically(
                pageContentFile = fileStore.pageContentFile(noteId),
                snapshot = PageContentSnapshot(entries = updatedPageContents)
            )
            shiftBranchPagesForPdfInsert(
                noteId = noteId,
                branchIds = branchIds,
                insertedPageStart = insertedPageStart,
                insertedPageCount = pageCount,
            )
            shiftSharedPagesForPdfInsert(
                noteId = noteId,
                insertedPageStart = insertedPageStart,
                insertedPageCount = pageCount,
            )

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
            migrateLegacyStorageIfNeeded(noteId)
            val branchId = activeInkBranchIdLocked(noteId)
            saveMathWidgetsLocked(noteId, branchId, pageIndex, widgets)
        }
    }

    private fun saveMathWidgetsLocked(noteId: Long, previewBranchId: String, pageIndex: Int, widgets: List<MathWidget>): String? {
        fileStore.ensureNoteDir(noteId)
        val mathSnapshotFile = fileStore.mathSnapshotFile(noteId)
        val existingWidgets = readMathWidgets(noteId)
        val mergedWidgets = existingWidgets.filterNot { it.pageIndex == pageIndex } + widgets.map { it.copy(pageIndex = pageIndex) }
        val snapshot = MathSnapshot(widgets = mergedWidgets.map { it.toSnapshot() })
        writeMathSnapshotAtomically(mathSnapshotFile, snapshot)
        val strokes = readMergedStrokes(noteId, previewBranchId)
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
        val branchId = activeInkBranchId(noteId)
        appendAdd(noteId, branchId, stroke)
    }

    override suspend fun appendAdd(noteId: Long, branchId: String, stroke: Stroke) {
        val strokeData = strokeManager.toStrokeData(stroke)
        if (strokeData.points.isEmpty()) {
            android.util.Log.w(TAG, "appendAdd skipped empty points noteId=$noteId branchId=$branchId strokeId=${stroke.id}")
            return
        }
        appendOperation(noteId, branchId, NoteOperation(type = OpType.ADD, stroke = strokeData))
        android.util.Log.d(TAG, "appendAdd noteId=$noteId branchId=$branchId strokeId=${stroke.id} points=${strokeData.points.size} pageIndex=${strokeData.pageIndex}")
    }

    override suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) {
        val branchId = activeInkBranchId(noteId)
        appendRemoveMany(noteId, branchId, targetIds)
    }

    override suspend fun appendRemoveMany(noteId: Long, branchId: String, targetIds: List<Int>) {
        if (targetIds.isEmpty()) {
            return
        }
        appendOperation(noteId, branchId, NoteOperation(type = OpType.REMOVE_MANY, targetIds = targetIds))
        android.util.Log.d(TAG, "appendRemoveMany noteId=$noteId branchId=$branchId ids=${targetIds.size}")
    }

    override suspend fun appendClear(noteId: Long) {
        val branchId = activeInkBranchId(noteId)
        appendClear(noteId, branchId)
    }

    override suspend fun appendClear(noteId: Long, branchId: String) {
        appendOperation(noteId, branchId, NoteOperation(type = OpType.CLEAR))
        android.util.Log.d(TAG, "appendClear noteId=$noteId branchId=$branchId")
    }

    override suspend fun compact(noteId: Long, strokes: List<Stroke>): String? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            migrateLegacyStorageIfNeeded(noteId)
            val branchId = activeInkBranchIdLocked(noteId)
            compactLocked(noteId, branchId, strokes)
        }
    }

    override suspend fun compact(noteId: Long, branchId: String, strokes: List<Stroke>): String? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            migrateLegacyStorageIfNeeded(noteId)
            compactLocked(noteId, branchId, strokes)
        }
    }

    private fun compactLocked(noteId: Long, branchId: String, strokes: List<Stroke>): String? {
        ensureBranchParent(noteId, branchId)
        val files = branchFiles(noteId, branchId)
        val mergedStrokeMap = readMergedStrokeData(noteId, branchId)
        strokes
            .map { strokeManager.toStrokeData(it) }
            .filter { it.points.isNotEmpty() }
            .forEach { strokeData ->
                mergedStrokeMap[strokeData.id] = strokeData
            }

        val mergedStrokes = mergedStrokeMap.values.toList()
        val snapshot = NoteSnapshot(version = 4, strokes = mergedStrokes)

        writeSnapshotAtomically(files.snapshotFile, files.operationFile, snapshot)
        android.util.Log.d(
            TAG,
            "compact noteId=$noteId branchId=$branchId snapshotStrokes=${mergedStrokes.size} pages=${strokeDataPageSummary(mergedStrokes)}"
        )
        return try {
            val previewStrokes = mergedStrokes.mapNotNull { strokeData ->
                strokeManager.buildStrokeFromData(strokeData)
            }
            generatePreview(noteId, previewStrokes, readMathWidgets(noteId))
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

    private suspend fun appendOperation(noteId: Long, branchId: String, operation: NoteOperation) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                migrateLegacyStorageIfNeeded(noteId)
                ensureBranchParent(noteId, branchId)
                val operationFile = branchFiles(noteId, branchId).operationFile
                var payloadSize = 0
                DataOutputStream(BufferedOutputStream(FileOutputStream(operationFile, true))).use { output ->
                    val payload = proto.encodeToByteArray(NoteOperation.serializer(), operation)
                    payloadSize = payload.size
                    output.writeInt(payload.size)
                    output.write(payload)
                }
                android.util.Log.d(
                    TAG,
                    "appendOperation noteId=$noteId branchId=$branchId type=${operation.type} payloadBytes=$payloadSize opsBytesAfter=${operationFile.length()}"
                )
            }
        }
    }

    private fun readSnapshot(noteId: Long, branchId: String = DEFAULT_INK_BRANCH_ID): NoteSnapshot? {
        val snapshotFile = branchFiles(noteId, branchId).snapshotFile
        if (!snapshotFile.exists()) {
            android.util.Log.d(TAG, "readSnapshot missing noteId=$noteId branchId=$branchId path=${snapshotFile.absolutePath}")
            return null
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(snapshotFile))).use { inputStream ->
                val bytes = inputStream.readBytes()
                val snapshot = proto.decodeFromByteArray(NoteSnapshot.serializer(), bytes)
                android.util.Log.d(
                    TAG,
                    "readSnapshot ok noteId=$noteId branchId=$branchId fileBytes=${snapshotFile.length()} decodedBytes=${bytes.size} version=${snapshot.version} strokes=${snapshot.strokes.size} pages=${strokeDataPageSummary(snapshot.strokes)}"
                )
                snapshot
            }
        } catch (exception: Exception) {
            android.util.Log.w(
                TAG,
                "readSnapshot failed noteId=$noteId branchId=$branchId fileBytes=${snapshotFile.length()} error=${exception::class.java.simpleName}:${exception.message}",
                exception
            )
            null
        }
    }

    private fun readPageContents(noteId: Long): List<PageContentData> {
        val pageContentFile = fileStore.pageContentFile(noteId)
        if (!pageContentFile.exists()) {
            return emptyList()
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(pageContentFile))).use { input ->
                val bytes = input.readBytes()
                val snapshot = proto.decodeFromByteArray(PageContentSnapshot.serializer(), bytes)
                snapshot.entries.sortedBy { it.pageIndex }
            }
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "readPageContents failed noteId=$noteId", t)
            emptyList()
        }
    }

    private fun readImageObjects(noteId: Long): List<ImageObjectData> {
        val imageObjectFile = fileStore.imageObjectFile(noteId)
        if (!imageObjectFile.exists()) {
            return emptyList()
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(imageObjectFile))).use { input ->
                val bytes = input.readBytes()
                val snapshot = proto.decodeFromByteArray(ImageObjectSnapshot.serializer(), bytes)
                snapshot.objects.normalizedImageObjects()
            }
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "readImageObjects failed noteId=$noteId", t)
            emptyList()
        }
    }

    private fun ensureInkBranches(
        noteId: Long,
        persistIfMissing: Boolean = true,
    ): List<InkBranchMeta> {
        val branchesFile = fileStore.branchesFile(noteId)
        val loadedBranches = readInkBranchSnapshot(noteId)?.branches.orEmpty()
        val now = System.currentTimeMillis()
        val normalizedBranches = normalizeInkBranches(loadedBranches, now)

        if (!branchesFile.exists() || loadedBranches != normalizedBranches) {
            if (!persistIfMissing && !branchesFile.exists()) {
                return normalizedBranches
            }
            fileStore.ensureNoteDir(noteId)
            writeInkBranchSnapshotAtomically(
                branchesFile = branchesFile,
                snapshot = InkBranchSnapshot(branches = normalizedBranches),
            )
        }

        normalizedBranches.forEach { branch ->
            fileStore.ensureBranchDir(noteId, branch.branchId)
        }
        return normalizedBranches
    }

    private fun readInkBranchSnapshot(noteId: Long): InkBranchSnapshot? {
        val branchesFile = fileStore.branchesFile(noteId)
        if (!branchesFile.exists()) {
            return null
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(branchesFile))).use { input ->
                val bytes = input.readBytes()
                proto.decodeFromByteArray(InkBranchSnapshot.serializer(), bytes)
            }
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "readInkBranchSnapshot failed noteId=$noteId", t)
            null
        }
    }

    private fun normalizeInkBranches(
        branches: List<InkBranchMeta>,
        now: Long,
    ): List<InkBranchMeta> {
        val deduped = LinkedHashMap<String, InkBranchMeta>()
        branches.forEach { branch ->
            val id = branch.branchId.trim()
            if (id.isBlank()) {
                return@forEach
            }
            if (!deduped.containsKey(id)) {
                val defaultName = if (id == DEFAULT_INK_BRANCH_ID) "Main" else "Branch ${deduped.size + 1}"
                deduped[id] = branch.copy(
                    branchId = id,
                    name = branch.name.trim().ifBlank { defaultName },
                    createdAt = branch.createdAt.takeIf { it > 0L } ?: now,
                    updatedAt = branch.updatedAt.takeIf { it > 0L } ?: now,
                )
            }
        }

        if (deduped.isEmpty()) {
            return listOf(defaultInkBranch(now))
        }

        val orderedBranches = deduped.values.toList()
        val activeId = orderedBranches.firstOrNull { it.active }?.branchId ?: orderedBranches.first().branchId
        return orderedBranches.map { branch ->
            branch.copy(active = branch.branchId == activeId)
        }
    }

    private suspend fun activeInkBranchId(noteId: Long): String = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            migrateLegacyStorageIfNeeded(noteId)
            activeInkBranchIdLocked(noteId)
        }
    }

    private fun activeInkBranchIdLocked(noteId: Long): String {
        return ensureInkBranches(noteId).firstOrNull { it.active }?.branchId ?: DEFAULT_INK_BRANCH_ID
    }

    private fun branchFiles(noteId: Long, branchId: String): InkBranchFiles {
        return InkBranchFiles(
            snapshotFile = fileStore.branchSnapshotFile(noteId, branchId),
            operationFile = fileStore.branchOperationFile(noteId, branchId),
        )
    }

    private fun ensureBranchParent(noteId: Long, branchId: String) {
        fileStore.ensureNoteDir(noteId)
        fileStore.ensureBranchDir(noteId, branchId)
    }

    private fun maxPersistedStrokeId(noteId: Long): Int {
        val branchIds = ensureInkBranches(noteId, persistIfMissing = false).map { it.branchId }
        return branchIds
            .asSequence()
            .mapNotNull { branchId -> readMergedStrokeData(noteId, branchId).keys.maxOrNull() }
            .maxOrNull() ?: 0
    }

    private fun shiftBranchPagesForPdfInsert(
        noteId: Long,
        branchIds: List<String>,
        insertedPageStart: Int,
        insertedPageCount: Int,
    ) {
        branchIds.forEach { branchId ->
            val files = branchFiles(noteId, branchId)
            val mergedStrokeData = readMergedStrokeData(noteId, branchId).values.toList()

            val shiftedStrokeSnapshot = NoteSnapshot(
                version = 4,
                strokes = mergedStrokeData.map { strokeData ->
                    if (strokeData.pageIndex >= insertedPageStart) {
                        strokeData.copy(pageIndex = strokeData.pageIndex + insertedPageCount)
                    } else {
                        strokeData
                    }
                }
            )

            ensureBranchParent(noteId, branchId)
            writeSnapshotAtomically(files.snapshotFile, files.operationFile, shiftedStrokeSnapshot)
        }
    }

    private fun shiftSharedPagesForPdfInsert(
        noteId: Long,
        insertedPageStart: Int,
        insertedPageCount: Int,
    ) {
        val mathWidgets = readMathWidgets(noteId)
        val imageObjects = readImageObjects(noteId)

        val shiftedMathSnapshot = MathSnapshot(
            widgets = mathWidgets.map { widget ->
                if (widget.pageIndex >= insertedPageStart) {
                    widget.copy(pageIndex = widget.pageIndex + insertedPageCount)
                } else {
                    widget
                }.toSnapshot()
            }
        )
        val shiftedImageSnapshot = ImageObjectSnapshot(
            objects = imageObjects.map { imageObject ->
                if (imageObject.pageIndex >= insertedPageStart) {
                    imageObject.copy(pageIndex = imageObject.pageIndex + insertedPageCount)
                } else {
                    imageObject
                }
            }.normalizedImageObjects()
        )

        fileStore.ensureNoteDir(noteId)
        writeMathSnapshotAtomically(fileStore.mathSnapshotFile(noteId), shiftedMathSnapshot)
        writeImageObjectSnapshotAtomically(fileStore.imageObjectFile(noteId), shiftedImageSnapshot)
    }

    private fun readMathSnapshot(noteId: Long): MathSnapshot? {
        val mathSnapshotFile = fileStore.mathSnapshotFile(noteId)
        if (!mathSnapshotFile.exists()) {
            android.util.Log.d(TAG, "readMathSnapshot missing noteId=$noteId path=${mathSnapshotFile.absolutePath}")
            return null
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(mathSnapshotFile))).use { inputStream ->
                val bytes = inputStream.readBytes()
                val snapshot = proto.decodeFromByteArray(MathSnapshot.serializer(), bytes)
                android.util.Log.d(
                    TAG,
                    "readMathSnapshot ok noteId=$noteId fileBytes=${mathSnapshotFile.length()} decodedBytes=${bytes.size} widgets=${snapshot.widgets.size}"
                )
                snapshot
            }
        } catch (exception: Exception) {
            android.util.Log.w(
                TAG,
                "readMathSnapshot failed noteId=$noteId fileBytes=${mathSnapshotFile.length()} error=${exception::class.java.simpleName}:${exception.message}",
                exception
            )
            null
        }
    }

    private fun readMathWidgets(noteId: Long): List<MathWidget> {
        val loadedWidgets = readMathSnapshot(noteId)?.widgets?.map { it.toMathWidget() } ?: emptyList()
        if (loadedWidgets.isEmpty()) {
            android.util.Log.d(TAG, "readMathWidgets noteId=$noteId empty")
            return emptyList()
        }

        val maxPersistedId = loadedWidgets.maxOfOrNull { widget -> widget.id.coerceAtLeast(0L) } ?: 0L
        ensureNextMathWidgetIdAtLeast(maxPersistedId + 1L)

        // Repair legacy/corrupted snapshots where widget ids are duplicated or non-positive.
        val seenIds = mutableSetOf<Long>()
        val normalizedWidgets = loadedWidgets.map { widget ->
            val persistedId = widget.id
            if (persistedId > 0L && seenIds.add(persistedId)) {
                widget
            } else {
                widget.copy(id = nextMathWidgetId())
            }
        }

        val maxNormalizedId = normalizedWidgets.maxOfOrNull { widget -> widget.id.coerceAtLeast(0L) } ?: 0L
        ensureNextMathWidgetIdAtLeast(maxNormalizedId + 1L)

        val maxDependencyGroupId = normalizedWidgets.mapNotNull { widget -> widget.dependency?.groupId }.maxOrNull() ?: 0L
        ensureNextMathDependencyGroupIdAtLeast(maxDependencyGroupId + 1L)

        android.util.Log.d(
            TAG,
            "readMathWidgets noteId=$noteId loaded=${loadedWidgets.size} normalized=${normalizedWidgets.size} maxId=$maxNormalizedId maxDependencyGroupId=$maxDependencyGroupId"
        )

        return normalizedWidgets
    }

    private fun readMergedStrokeData(noteId: Long, branchId: String = DEFAULT_INK_BRANCH_ID): LinkedHashMap<Int, StrokeData> {
        val snapshot = readSnapshot(noteId, branchId)
        val operations = readOperations(noteId, branchId)
        val strokeMap = LinkedHashMap<Int, StrokeData>()

        snapshot?.strokes?.forEach { strokeMap[it.id] = it }
        operations.forEach { operation ->
            applyOperation(strokeMap, operation)
        }

        android.util.Log.d(
            TAG,
            "readMergedStrokeData noteId=$noteId branchId=$branchId snapshotStrokes=${snapshot?.strokes?.size ?: 0} ops=${operations.size} (${operationSummary(operations)}) merged=${strokeMap.size} pages=${strokeDataPageSummary(strokeMap.values)}"
        )
        return strokeMap
    }

    private fun readMergedStrokes(noteId: Long, branchId: String = DEFAULT_INK_BRANCH_ID): List<Stroke> {
        val strokeMap = readMergedStrokeData(noteId, branchId)
        val rebuilt = ArrayList<Stroke>(strokeMap.size)
        var droppedCount = 0
        strokeMap.values.forEach { strokeData ->
            val rebuiltStroke = strokeManager.buildStrokeFromData(strokeData)
            if (rebuiltStroke != null) {
                rebuilt += rebuiltStroke
            } else {
                droppedCount += 1
                if (droppedCount <= 3) {
                    android.util.Log.w(
                        TAG,
                        "readMergedStrokes dropped noteId=$noteId branchId=$branchId strokeId=${strokeData.id} points=${strokeData.points.size} width=${strokeData.width} pageIndex=${strokeData.pageIndex}"
                    )
                }
            }
        }
        if (droppedCount > 3) {
            android.util.Log.w(TAG, "readMergedStrokes noteId=$noteId branchId=$branchId droppedAdditional=${droppedCount - 3}")
        }
        android.util.Log.d(
            TAG,
            "readMergedStrokes noteId=$noteId branchId=$branchId mergedData=${strokeMap.size} rebuilt=${rebuilt.size} dropped=$droppedCount pages=${strokePageSummary(rebuilt)}"
        )
        if (rebuilt.isEmpty() && strokeMap.isNotEmpty()) {
            android.util.Log.w(TAG, "readMergedStrokes rebuilt empty noteId=$noteId branchId=$branchId while mergedData=${strokeMap.size}")
        }
        return rebuilt
    }

    private fun readOperations(noteId: Long, branchId: String = DEFAULT_INK_BRANCH_ID): List<NoteOperation> {
        val operationFile = branchFiles(noteId, branchId).operationFile
        if (!operationFile.exists()) {
            android.util.Log.d(TAG, "readOperations missing noteId=$noteId branchId=$branchId path=${operationFile.absolutePath}")
            return emptyList()
        }
        val operations = mutableListOf<NoteOperation>()
        var breakReason = "eof"
        val inputStream = DataInputStream(BufferedInputStream(FileInputStream(operationFile)))
        inputStream.use { input ->
            while (true) {
                val size = try {
                    input.readInt()
                } catch (endOfFile: EOFException) {
                    breakReason = "eof"
                    break
                }
                if (size <= 0) {
                    breakReason = "invalid-size:$size"
                    break
                }
                if (size > maxOperationPayloadSize) {
                    breakReason = "oversize:$size"
                    android.util.Log.w(TAG, "readOperations invalid payload size=$size noteId=$noteId branchId=$branchId")
                    break
                }
                val payload = ByteArray(size)
                try {
                    input.readFully(payload)
                } catch (endOfFile: EOFException) {
                    breakReason = "truncated:$size"
                    android.util.Log.w(TAG, "readOperations truncated payload noteId=$noteId branchId=$branchId size=$size")
                    break
                }
                try {
                    val operation = proto.decodeFromByteArray(NoteOperation.serializer(), payload)
                    operations.add(operation)
                } catch (exception: Exception) {
                    breakReason = "decode-failure:${exception::class.java.simpleName}"
                    android.util.Log.w(TAG, "readOperations decode failure noteId=$noteId branchId=$branchId", exception)
                    break
                }
            }
        }
        android.util.Log.d(
            TAG,
            "readOperations noteId=$noteId branchId=$branchId fileBytes=${operationFile.length()} ops=${operations.size} (${operationSummary(operations)}) stop=$breakReason"
        )
        return operations
    }

    private fun applyOperation(strokeMap: LinkedHashMap<Int, StrokeData>, operation: NoteOperation) {
        when (operation.type) {
            OpType.ADD -> {
                val stroke = operation.stroke ?: return
                strokeMap[stroke.id] = stroke
            }
            OpType.REMOVE_MANY -> {
                operation.targetIds.forEach { targetId ->
                    strokeMap.remove(targetId)
                }
            }
            OpType.CLEAR -> {
                strokeMap.clear()
            }
        }
    }

    private fun writeSnapshotAtomically(snapshotFile: File, operationFile: File, snapshot: NoteSnapshot) {
        val parentFile = snapshotFile.parentFile ?: throw IOException("snapshot file missing parent directory")
        val tempFile = File(parentFile, "snapshot.bin.tmp")
        val backupFile = File(parentFile, "snapshot.bin.bak")

        if (backupFile.exists() && !backupFile.delete()) {
            throw IOException("Unable to clear stale snapshot backup")
        }

        GZIPOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { outputStream ->
            outputStream.write(proto.encodeToByteArray(NoteSnapshot.serializer(), snapshot))
            outputStream.flush()
        }
        android.util.Log.d(
            TAG,
            "writeSnapshotAtomically prepared path=${snapshotFile.absolutePath} tempBytes=${tempFile.length()} strokes=${snapshot.strokes.size}"
        )

        var replacedSnapshot = false
        try {
            if (snapshotFile.exists() && !snapshotFile.renameTo(backupFile)) {
                throw IOException("Unable to back up existing snapshot")
            }
            if (!tempFile.renameTo(snapshotFile)) {
                throw IOException("Unable to replace snapshot")
            }
            replacedSnapshot = true

            FileOutputStream(operationFile, false).use { }
            android.util.Log.d(
                TAG,
                "writeSnapshotAtomically success path=${snapshotFile.absolutePath} snapshotBytes=${snapshotFile.length()} opsBytes=${operationFile.length()} strokes=${snapshot.strokes.size}"
            )
        } catch (exception: Exception) {
            if (exception is java.util.concurrent.CancellationException) {
                throw exception
            }
            android.util.Log.e(
                TAG,
                "writeSnapshotAtomically failed path=${snapshotFile.absolutePath} strokes=${snapshot.strokes.size}",
                exception
            )
            if (replacedSnapshot) {
                snapshotFile.delete()
                if (backupFile.exists()) {
                    backupFile.renameTo(snapshotFile)
                }
            }
            throw exception
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
            if (backupFile.exists() && replacedSnapshot) {
                backupFile.delete()
            }
        }
    }

    private fun writeMathSnapshotAtomically(mathSnapshotFile: File, snapshot: MathSnapshot) {
        val parentFile = mathSnapshotFile.parentFile ?: throw IOException("math snapshot file missing parent directory")
        val tempFile = File(parentFile, "math_snapshot.bin.tmp")
        val backupFile = File(parentFile, "math_snapshot.bin.bak")

        if (backupFile.exists() && !backupFile.delete()) {
            throw IOException("Unable to clear stale math snapshot backup")
        }

        GZIPOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { outputStream ->
            outputStream.write(proto.encodeToByteArray(MathSnapshot.serializer(), snapshot))
            outputStream.flush()
        }
        android.util.Log.d(
            TAG,
            "writeMathSnapshotAtomically prepared path=${mathSnapshotFile.absolutePath} tempBytes=${tempFile.length()} widgets=${snapshot.widgets.size}"
        )

        var replacedSnapshot = false
        try {
            if (mathSnapshotFile.exists() && !mathSnapshotFile.renameTo(backupFile)) {
                throw IOException("Unable to back up existing math snapshot")
            }
            if (!tempFile.renameTo(mathSnapshotFile)) {
                throw IOException("Unable to replace math snapshot")
            }
            replacedSnapshot = true
            android.util.Log.d(
                TAG,
                "writeMathSnapshotAtomically success path=${mathSnapshotFile.absolutePath} bytes=${mathSnapshotFile.length()} widgets=${snapshot.widgets.size}"
            )
        } catch (exception: Exception) {
            if (exception is java.util.concurrent.CancellationException) {
                throw exception
            }
            android.util.Log.e(
                TAG,
                "writeMathSnapshotAtomically failed path=${mathSnapshotFile.absolutePath} widgets=${snapshot.widgets.size}",
                exception
            )
            if (replacedSnapshot) {
                mathSnapshotFile.delete()
                if (backupFile.exists()) {
                    backupFile.renameTo(mathSnapshotFile)
                }
            }
            throw exception
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
            if (backupFile.exists() && replacedSnapshot) {
                backupFile.delete()
            }
        }
    }

    private fun writePageContentSnapshotAtomically(pageContentFile: File, snapshot: PageContentSnapshot) {
        val parentFile = pageContentFile.parentFile ?: throw IOException("page content file missing parent directory")
        val tempFile = File(parentFile, "page_content.bin.tmp")
        val backupFile = File(parentFile, "page_content.bin.bak")

        if (backupFile.exists() && !backupFile.delete()) {
            throw IOException("Unable to clear stale page content backup")
        }

        GZIPOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { outputStream ->
            outputStream.write(proto.encodeToByteArray(PageContentSnapshot.serializer(), snapshot))
            outputStream.flush()
        }

        var replacedSnapshot = false
        try {
            if (pageContentFile.exists() && !pageContentFile.renameTo(backupFile)) {
                throw IOException("Unable to back up existing page content snapshot")
            }
            if (!tempFile.renameTo(pageContentFile)) {
                throw IOException("Unable to replace page content snapshot")
            }
            replacedSnapshot = true
        } catch (exception: Exception) {
            if (exception is java.util.concurrent.CancellationException) {
                throw exception
            }
            if (replacedSnapshot) {
                pageContentFile.delete()
                if (backupFile.exists()) {
                    backupFile.renameTo(pageContentFile)
                }
            }
            throw exception
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
            if (backupFile.exists() && replacedSnapshot) {
                backupFile.delete()
            }
        }
    }

    private fun writeImageObjectSnapshotAtomically(imageObjectFile: File, snapshot: ImageObjectSnapshot) {
        val parentFile = imageObjectFile.parentFile ?: throw IOException("image object file missing parent directory")
        val tempFile = File(parentFile, "image_objects.bin.tmp")
        val backupFile = File(parentFile, "image_objects.bin.bak")

        if (backupFile.exists() && !backupFile.delete()) {
            throw IOException("Unable to clear stale image object backup")
        }

        GZIPOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { outputStream ->
            outputStream.write(proto.encodeToByteArray(ImageObjectSnapshot.serializer(), snapshot))
            outputStream.flush()
        }

        var replacedSnapshot = false
        try {
            if (imageObjectFile.exists() && !imageObjectFile.renameTo(backupFile)) {
                throw IOException("Unable to back up existing image object snapshot")
            }
            if (!tempFile.renameTo(imageObjectFile)) {
                throw IOException("Unable to replace image object snapshot")
            }
            replacedSnapshot = true
        } catch (exception: Exception) {
            if (exception is java.util.concurrent.CancellationException) {
                throw exception
            }
            if (replacedSnapshot) {
                imageObjectFile.delete()
                if (backupFile.exists()) {
                    backupFile.renameTo(imageObjectFile)
                }
            }
            throw exception
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
            if (backupFile.exists() && replacedSnapshot) {
                backupFile.delete()
            }
        }
    }

    private fun writeInkBranchSnapshotAtomically(branchesFile: File, snapshot: InkBranchSnapshot) {
        val parentFile = branchesFile.parentFile ?: throw IOException("ink branch file missing parent directory")
        parentFile.mkdirs()
        val tempFile = File(parentFile, "branches.bin.tmp")
        val backupFile = File(parentFile, "branches.bin.bak")

        if (backupFile.exists() && !backupFile.delete()) {
            throw IOException("Unable to clear stale ink branch backup")
        }

        GZIPOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { outputStream ->
            outputStream.write(proto.encodeToByteArray(InkBranchSnapshot.serializer(), snapshot))
            outputStream.flush()
        }

        var replacedSnapshot = false
        try {
            if (branchesFile.exists() && !branchesFile.renameTo(backupFile)) {
                throw IOException("Unable to back up existing ink branch snapshot")
            }
            if (!tempFile.renameTo(branchesFile)) {
                throw IOException("Unable to replace ink branch snapshot")
            }
            replacedSnapshot = true
        } catch (exception: Exception) {
            if (exception is java.util.concurrent.CancellationException) {
                throw exception
            }
            if (replacedSnapshot) {
                branchesFile.delete()
                if (backupFile.exists()) {
                    backupFile.renameTo(branchesFile)
                }
            }
            throw exception
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
            if (backupFile.exists() && replacedSnapshot) {
                backupFile.delete()
            }
        }
    }

    private fun migrateLegacyStorageIfNeeded(noteId: Long) {
        val noteDir = fileStore.noteDir(noteId)
        if (!noteDir.exists()) {
            return
        }

        val now = System.currentTimeMillis()
        val branchesFileExisted = fileStore.branchesFile(noteId).exists()
        val legacyBranchSnapshot = readLegacyPdfAnnotationSetSnapshot(noteId)
        val migratedBranches = normalizeLegacyInkBranches(legacyBranchSnapshot?.sets.orEmpty(), now)
        if (!branchesFileExisted && migratedBranches.isNotEmpty()) {
            writeInkBranchSnapshotAtomically(
                branchesFile = fileStore.branchesFile(noteId),
                snapshot = InkBranchSnapshot(branches = migratedBranches),
            )
        }

        val branchIds = (readInkBranchSnapshot(noteId)?.branches ?: migratedBranches)
            .map { it.branchId }
            .ifEmpty { listOf(DEFAULT_INK_BRANCH_ID) }
        branchIds.forEach { branchId ->
            migrateLegacyBranchStrokeFilesIfNeeded(noteId, branchId)
        }

        val activeLegacyBranchId = migratedBranches.firstOrNull { it.active }?.branchId ?: DEFAULT_INK_BRANCH_ID
        migrateLegacySharedMathIfNeeded(noteId, activeLegacyBranchId)
        migrateLegacySharedImagesIfNeeded(noteId, activeLegacyBranchId, branchesFileExisted)
    }

    private fun migrateLegacyBranchStrokeFilesIfNeeded(noteId: Long, branchId: String) {
        val targetFiles = branchFiles(noteId, branchId)
        val legacySnapshotFile = legacySnapshotFile(noteId, branchId)
        val legacyOperationFile = legacyOperationFile(noteId, branchId)

        if (!targetFiles.snapshotFile.exists() && legacySnapshotFile.exists()) {
            ensureBranchParent(noteId, branchId)
            legacySnapshotFile.copyTo(targetFiles.snapshotFile, overwrite = true)
        }
        if (!targetFiles.operationFile.exists() && legacyOperationFile.exists()) {
            ensureBranchParent(noteId, branchId)
            legacyOperationFile.copyTo(targetFiles.operationFile, overwrite = true)
        }
    }

    private fun migrateLegacySharedMathIfNeeded(noteId: Long, activeLegacyBranchId: String) {
        val targetFile = fileStore.mathSnapshotFile(noteId)
        if (targetFile.exists()) {
            return
        }
        val legacyFiles = listOf(
            legacyMathSnapshotFile(noteId, activeLegacyBranchId),
            fileStore.legacyMathSnapshotFile(noteId),
        ).distinctBy { it.absolutePath }
        val sourceFile = legacyFiles.firstOrNull { it.exists() } ?: return
        fileStore.ensureNoteDir(noteId)
        sourceFile.copyTo(targetFile, overwrite = true)
    }

    private fun migrateLegacySharedImagesIfNeeded(noteId: Long, activeLegacyBranchId: String, branchesFileExisted: Boolean) {
        val targetFile = fileStore.imageObjectFile(noteId)
        val activeLegacyFile = legacyImageObjectFile(noteId, activeLegacyBranchId)
        if (!branchesFileExisted && activeLegacyBranchId != DEFAULT_INK_BRANCH_ID && activeLegacyFile.exists()) {
            fileStore.ensureNoteDir(noteId)
            activeLegacyFile.copyTo(targetFile, overwrite = true)
            return
        }
        if (targetFile.exists()) {
            return
        }
        val legacyFiles = listOf(
            activeLegacyFile,
            fileStore.imageObjectFile(noteId),
        ).distinctBy { it.absolutePath }
        val sourceFile = legacyFiles.firstOrNull { it.exists() } ?: return
        fileStore.ensureNoteDir(noteId)
        sourceFile.copyTo(targetFile, overwrite = true)
    }

    private fun readLegacyPdfAnnotationSetSnapshot(noteId: Long): LegacyPdfAnnotationSetSnapshot? {
        val legacyFile = fileStore.legacyPdfAnnotationSetFile(noteId)
        if (!legacyFile.exists()) {
            return null
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(legacyFile))).use { input ->
                val bytes = input.readBytes()
                proto.decodeFromByteArray(LegacyPdfAnnotationSetSnapshot.serializer(), bytes)
            }
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "readLegacyPdfAnnotationSetSnapshot failed noteId=$noteId", t)
            null
        }
    }

    private fun normalizeLegacyInkBranches(
        legacySets: List<LegacyPdfAnnotationSetData>,
        now: Long,
    ): List<InkBranchMeta> {
        if (legacySets.isEmpty()) {
            return emptyList()
        }
        val deduped = LinkedHashMap<String, InkBranchMeta>()
        legacySets.forEach { legacySet ->
            val legacyId = legacySet.annotationSetId.trim()
            if (legacyId.isBlank()) {
                return@forEach
            }
            val branchId = legacyBranchId(legacyId)
            if (!deduped.containsKey(branchId)) {
                val defaultName = if (branchId == DEFAULT_INK_BRANCH_ID) "Main" else "Branch ${deduped.size + 1}"
                deduped[branchId] = InkBranchMeta(
                    branchId = branchId,
                    name = legacySet.name.trim().ifBlank { defaultName },
                    createdAt = legacySet.createdAt.takeIf { it > 0L } ?: now,
                    updatedAt = legacySet.updatedAt.takeIf { it > 0L } ?: now,
                    active = legacySet.active,
                )
            }
        }
        if (deduped.isEmpty()) {
            return emptyList()
        }
        val orderedBranches = deduped.values.toList()
        val activeId = orderedBranches.firstOrNull { it.active }?.branchId ?: orderedBranches.first().branchId
        return orderedBranches.map { branch -> branch.copy(active = branch.branchId == activeId) }
    }

    private fun legacyBranchId(legacyAnnotationSetId: String): String {
        return if (legacyAnnotationSetId == "default") DEFAULT_INK_BRANCH_ID else legacyAnnotationSetId
    }

    private fun legacySnapshotFile(noteId: Long, branchId: String): File {
        return if (branchId == DEFAULT_INK_BRANCH_ID) {
            fileStore.legacySnapshotFile(noteId)
        } else {
            fileStore.legacyPdfAnnotationSetSnapshotFile(noteId, branchId)
        }
    }

    private fun legacyOperationFile(noteId: Long, branchId: String): File {
        return if (branchId == DEFAULT_INK_BRANCH_ID) {
            fileStore.legacyOperationFile(noteId)
        } else {
            fileStore.legacyPdfAnnotationSetOperationFile(noteId, branchId)
        }
    }

    private fun legacyMathSnapshotFile(noteId: Long, branchId: String): File {
        return if (branchId == DEFAULT_INK_BRANCH_ID) {
            fileStore.legacyMathSnapshotFile(noteId)
        } else {
            fileStore.legacyPdfAnnotationSetMathSnapshotFile(noteId, branchId)
        }
    }

    private fun legacyImageObjectFile(noteId: Long, branchId: String): File {
        return if (branchId == DEFAULT_INK_BRANCH_ID) {
            fileStore.imageObjectFile(noteId)
        } else {
            fileStore.legacyPdfAnnotationSetImageObjectFile(noteId, branchId)
        }
    }

    private fun resolveSupportedImageExtension(uri: Uri): String? {
        val sourceName = runCatching { resolveSourceFileName(uri) }.getOrNull().orEmpty()
        val nameExtension = sourceName.substringAfterLast('.', missingDelimiterValue = "")
            .lowercase()
            .takeIf { it.isNotBlank() }
        normalizedSupportedImageExtension(nameExtension)?.let { return it }

        val mimeType = context.contentResolver.getType(uri)?.lowercase().orEmpty()
        val mimeExtension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)?.lowercase()
        normalizedSupportedImageExtension(mimeExtension)?.let { return it }

        return when (mimeType) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/bmp", "image/x-ms-bmp" -> "bmp"
            else -> null
        }
    }

    private fun readBitmapDimensions(file: File): Pair<Int, Int>? {
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, options)
        val width = options.outWidth
        val height = options.outHeight
        if (width <= 0 || height <= 0) {
            return null
        }
        return width to height
    }

    private fun fitImageSize(
        intrinsicWidth: Int,
        intrinsicHeight: Int,
        pageWidthPx: Float,
        pageHeightPx: Float,
    ): Pair<Float, Float> {
        val safeWidth = intrinsicWidth.coerceAtLeast(1).toFloat()
        val safeHeight = intrinsicHeight.coerceAtLeast(1).toFloat()
        val maxWidth = pageWidthPx * 0.7f
        val maxHeight = pageHeightPx * 0.7f
        val scale = minOf(1f, maxWidth / safeWidth, maxHeight / safeHeight).coerceAtLeast(0.001f)
        return (safeWidth * scale).coerceAtLeast(1f) to (safeHeight * scale).coerceAtLeast(1f)
    }

    private fun generatePreview(noteId: Long, strokes: List<Stroke>, mathWidgets: List<MathWidget> = emptyList()): String? {
        if (strokes.isEmpty() && mathWidgets.isEmpty()) {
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

        mathWidgets.forEach { widget ->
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
                "generatePreview skipped noteId=$noteId invalid bounds strokes=${strokes.size} math=${mathWidgets.size} bounds=$bounds"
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

        strokes.forEach { stroke ->
            StrokePreviewRenderer.drawStroke(canvas, stroke)
        }

        if (mathWidgets.isNotEmpty()) {
            val previewViewport = android.graphics.RectF(bounds)
            val mathRenderer = mathWidgetRenderer
            mathWidgets.forEach { widget ->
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
            "generatePreview success noteId=$noteId path=${previewFile.absolutePath} bytes=${previewFile.length()} strokes=${strokes.size} math=${mathWidgets.size} bounds=$bounds"
        )
        bitmap.recycle()
        return previewFile.absolutePath
    }
}

private fun String.sanitizeFileName(): String {
    return replace(Regex("[^A-Za-z0-9._-]"), "_")
}

private fun normalizedSupportedImageExtension(extension: String?): String? {
    return when (extension?.lowercase()) {
        "jpg", "jpeg" -> "jpg"
        "png" -> "png"
        "webp" -> "webp"
        "bmp" -> "bmp"
        else -> null
    }
}

private fun List<ImageObjectData>.normalizedImageObjects(): List<ImageObjectData> {
    return asSequence()
        .filter { imageObject ->
            imageObject.id > 0L &&
                imageObject.sourcePath.isNotBlank() &&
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

private fun NoteContentRepository.resolveSourceFileName(uri: Uri): String {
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
