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

    private data class AnnotationSetContentFiles(
        val snapshotFile: File,
        val operationFile: File,
        val mathSnapshotFile: File,
        val imageObjectFile: File,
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
            val snapshotFile = fileStore.snapshotFile(noteId)
            val operationFile = fileStore.operationFile(noteId)
            val mathSnapshotFile = fileStore.mathSnapshotFile(noteId)
            android.util.Log.d(
                TAG,
                "loadNote start noteId=$noteId snapshotExists=${snapshotFile.exists()} snapshotBytes=${snapshotFile.length()} opsExists=${operationFile.exists()} opsBytes=${operationFile.length()} mathExists=${mathSnapshotFile.exists()} mathBytes=${mathSnapshotFile.length()}"
            )
            val pageContents = refreshPdfPageDimensionsIfNeeded(noteId, readPageContents(noteId))
            val shouldPersistPdfAnnotationSets = pageContents.any { it.type == PageContentType.PDF } || fileStore.pdfAnnotationSetFile(noteId).exists()
            val pdfAnnotationSets = ensurePdfAnnotationSets(noteId, persistIfMissing = shouldPersistPdfAnnotationSets)
            val activeAnnotationSetId = pdfAnnotationSets.firstOrNull { it.active }?.annotationSetId ?: DEFAULT_PDF_ANNOTATION_SET_ID
            val rebuilt = readMergedStrokes(noteId, activeAnnotationSetId)
            val operations = readOperations(noteId, activeAnnotationSetId)
            val mathWidgets = readMathWidgets(noteId, activeAnnotationSetId)
            val imageObjects = readImageObjects(noteId, activeAnnotationSetId)
            android.util.Log.d(
                TAG,
                "loadNote done noteId=$noteId annotationSetId=$activeAnnotationSetId strokes=${rebuilt.size} pages=${strokePageSummary(rebuilt)} math=${mathWidgets.size} pageContents=${pageContents.size} images=${imageObjects.size} ops=${operations.size} (${operationSummary(operations)})"
            )
            val contentFiles = annotationSetContentFiles(noteId, activeAnnotationSetId)
            if (rebuilt.isEmpty() && (contentFiles.snapshotFile.exists() || contentFiles.operationFile.exists())) {
                android.util.Log.w(
                    TAG,
                    "loadNote empty result noteId=$noteId annotationSetId=$activeAnnotationSetId despite persisted files snapshotBytes=${contentFiles.snapshotFile.length()} opsBytes=${contentFiles.operationFile.length()}"
                )
            }
            val maxStrokeId = maxPersistedStrokeId(noteId).coerceAtLeast(rebuilt.maxOfOrNull { it.id } ?: 0)
            strokeManager.ensureNextIdAtLeast(maxStrokeId + 1)
            NoteLoadResult(
                strokes = rebuilt,
                mathWidgets = mathWidgets,
                pageContents = pageContents,
                imageObjects = imageObjects,
                pdfAnnotationSets = pdfAnnotationSets,
                activePdfAnnotationSetId = activeAnnotationSetId,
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
        val annotationSetId = activePdfAnnotationSetId(noteId)
        return saveMathWidgets(noteId, annotationSetId, widgets)
    }

    override suspend fun saveMathWidgets(noteId: Long, annotationSetId: String, widgets: List<MathWidget>): String? {
        var previewPath: String? = null
        widgets.groupBy { it.pageIndex }.forEach { (pageIndex, pageWidgets) ->
            previewPath = saveMathWidgets(noteId, annotationSetId, pageIndex, pageWidgets)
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
        val annotationSetId = activePdfAnnotationSetId(noteId)
        saveImageObjects(noteId, annotationSetId, imageObjects)
    }

    override suspend fun saveImageObjects(noteId: Long, annotationSetId: String, imageObjects: List<ImageObjectData>) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                ensureAnnotationSetContentParent(noteId, annotationSetId)
                writeImageObjectSnapshotAtomically(
                    imageObjectFile = annotationSetContentFiles(noteId, annotationSetId).imageObjectFile,
                    snapshot = ImageObjectSnapshot(objects = imageObjects.normalizedImageObjects())
                )
                android.util.Log.d(TAG, "saveImageObjects noteId=$noteId annotationSetId=$annotationSetId images=${imageObjects.size}")
            }
        }
    }

    override suspend fun loadPdfAnnotationSets(noteId: Long): List<PdfAnnotationSetData> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            ensurePdfAnnotationSets(noteId)
        }
    }

    override suspend fun loadPdfAnnotationSetContent(noteId: Long, annotationSetId: String): PdfAnnotationSetContent = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val normalizedSets = ensurePdfAnnotationSets(noteId)
            val resolvedSetId = normalizedSets.firstOrNull { it.annotationSetId == annotationSetId }?.annotationSetId
                ?: DEFAULT_PDF_ANNOTATION_SET_ID
            val strokes = readMergedStrokes(noteId, resolvedSetId)
            val operations = readOperations(noteId, resolvedSetId)
            val mathWidgets = readMathWidgets(noteId, resolvedSetId)
            val imageObjects = readImageObjects(noteId, resolvedSetId)
            val maxStrokeId = maxPersistedStrokeId(noteId).coerceAtLeast(strokes.maxOfOrNull { it.id } ?: 0)
            strokeManager.ensureNextIdAtLeast(maxStrokeId + 1)
            PdfAnnotationSetContent(
                annotationSetId = resolvedSetId,
                strokes = strokes,
                mathWidgets = mathWidgets,
                imageObjects = imageObjects,
                pendingOperationCount = operations.size,
            )
        }
    }

    override suspend fun createPdfAnnotationSet(noteId: Long, name: String): PdfAnnotationSetData = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val existingSets = ensurePdfAnnotationSets(noteId)
            val now = System.currentTimeMillis()
            val resolvedName = name.trim().ifBlank { "Annotation Set ${existingSets.size + 1}" }
            val created = PdfAnnotationSetData(
                annotationSetId = UUID.randomUUID().toString(),
                name = resolvedName,
                createdAt = now,
                updatedAt = now,
                visible = true,
                active = true,
            )
            val updatedSets = normalizePdfAnnotationSets(
                existingSets.map { it.copy(active = false) } + created,
                now = now,
            )
            fileStore.ensurePdfAnnotationSetDir(noteId, created.annotationSetId)
            writePdfAnnotationSetSnapshotAtomically(
                annotationSetFile = fileStore.pdfAnnotationSetFile(noteId),
                snapshot = PdfAnnotationSetSnapshot(sets = updatedSets),
            )
            android.util.Log.d(TAG, "createPdfAnnotationSet noteId=$noteId id=${created.annotationSetId} name=${created.name}")
            created
        }
    }

    override suspend fun setActivePdfAnnotationSet(noteId: Long, annotationSetId: String): List<PdfAnnotationSetData> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val existingSets = ensurePdfAnnotationSets(noteId)
            if (existingSets.none { it.annotationSetId == annotationSetId }) {
                return@withLock existingSets
            }
            val now = System.currentTimeMillis()
            val updatedSets = normalizePdfAnnotationSets(
                existingSets.map { set ->
                    if (set.annotationSetId == annotationSetId) {
                        set.copy(active = true, visible = true, updatedAt = now)
                    } else {
                        set.copy(active = false)
                    }
                },
                now = now,
            )
            writePdfAnnotationSetSnapshotAtomically(
                annotationSetFile = fileStore.pdfAnnotationSetFile(noteId),
                snapshot = PdfAnnotationSetSnapshot(sets = updatedSets),
            )
            updatedSets
        }
    }

    override suspend fun setPdfAnnotationSetVisible(
        noteId: Long,
        annotationSetId: String,
        visible: Boolean,
    ): List<PdfAnnotationSetData> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val existingSets = ensurePdfAnnotationSets(noteId)
            if (existingSets.none { it.annotationSetId == annotationSetId }) {
                return@withLock existingSets
            }
            val now = System.currentTimeMillis()
            val updatedSets = normalizePdfAnnotationSets(
                existingSets.map { set ->
                    if (set.annotationSetId == annotationSetId) {
                        set.copy(
                            visible = visible,
                            active = if (visible) set.active else false,
                            updatedAt = now,
                        )
                    } else {
                        set
                    }
                },
                now = now,
            )
            writePdfAnnotationSetSnapshotAtomically(
                annotationSetFile = fileStore.pdfAnnotationSetFile(noteId),
                snapshot = PdfAnnotationSetSnapshot(sets = updatedSets),
            )
            updatedSets
        }
    }

    override suspend fun importImage(
        noteId: Long,
        sourceUri: Uri,
        pageIndex: Int,
        pageWidthPx: Float,
        pageHeightPx: Float
    ): ImageImportResult? {
        val annotationSetId = activePdfAnnotationSetId(noteId)
        return importImage(noteId, annotationSetId, sourceUri, pageIndex, pageWidthPx, pageHeightPx)
    }

    override suspend fun importImage(
        noteId: Long,
        annotationSetId: String,
        sourceUri: Uri,
        pageIndex: Int,
        pageWidthPx: Float,
        pageHeightPx: Float
    ): ImageImportResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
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

            val existingObjects = readImageObjects(noteId, annotationSetId)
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
            ensureAnnotationSetContentParent(noteId, annotationSetId)
            writeImageObjectSnapshotAtomically(
                imageObjectFile = annotationSetContentFiles(noteId, annotationSetId).imageObjectFile,
                snapshot = ImageObjectSnapshot(objects = updatedObjects)
            )

            android.util.Log.d(TAG, "importImage success noteId=$noteId annotationSetId=$annotationSetId path=${imageObject.sourcePath} page=${imageObject.pageIndex} size=${imageObject.width}x${imageObject.height}")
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
            val existingAnnotationSets = ensurePdfAnnotationSets(
                noteId = noteId,
                persistIfMissing = existingContents.any { it.type == PageContentType.PDF } || fileStore.pdfAnnotationSetFile(noteId).exists(),
            )
            val annotationSetIds = existingAnnotationSets.map { it.annotationSetId }.ifEmpty { listOf(DEFAULT_PDF_ANNOTATION_SET_ID) }
            val allAnnotationStrokes = annotationSetIds.flatMap { setId -> readMergedStrokeData(noteId, setId).values }
            val allMathWidgets = annotationSetIds.flatMap { setId -> readMathWidgets(noteId, setId) }
            val allImageObjects = annotationSetIds.flatMap { setId -> readImageObjects(noteId, setId) }
            val highestKnownPageIndex = maxOf(
                existingContents.maxOfOrNull { it.pageIndex } ?: -1,
                allAnnotationStrokes.maxOfOrNull { it.pageIndex } ?: -1,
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
            shiftAnnotationSetPagesForPdfInsert(
                noteId = noteId,
                annotationSetIds = annotationSetIds,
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
            val annotationSetId = activePdfAnnotationSetIdLocked(noteId)
            saveMathWidgetsLocked(noteId, annotationSetId, pageIndex, widgets)
        }
    }

    override suspend fun saveMathWidgets(noteId: Long, annotationSetId: String, pageIndex: Int, widgets: List<MathWidget>): String? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            saveMathWidgetsLocked(noteId, annotationSetId, pageIndex, widgets)
        }
    }

    private fun saveMathWidgetsLocked(noteId: Long, annotationSetId: String, pageIndex: Int, widgets: List<MathWidget>): String? {
        ensureAnnotationSetContentParent(noteId, annotationSetId)
        val mathSnapshotFile = annotationSetContentFiles(noteId, annotationSetId).mathSnapshotFile
        val existingWidgets = readMathWidgets(noteId, annotationSetId)
        val mergedWidgets = existingWidgets.filterNot { it.pageIndex == pageIndex } + widgets.map { it.copy(pageIndex = pageIndex) }
        val snapshot = MathSnapshot(widgets = mergedWidgets.map { it.toSnapshot() })
        writeMathSnapshotAtomically(mathSnapshotFile, snapshot)
        val strokes = readMergedStrokes(noteId, annotationSetId)
        android.util.Log.d(
            TAG,
            "saveMathWidgets noteId=$noteId annotationSetId=$annotationSetId pageIndex=$pageIndex incoming=${widgets.size} merged=${mergedWidgets.size} strokesForPreview=${strokes.size}"
        )
        return try {
            generatePreview(noteId, strokes, mergedWidgets)
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException) {
                throw t
            }
            android.util.Log.w(TAG, "generatePreview for math failed noteId=$noteId annotationSetId=$annotationSetId", t)
            null
        }
    }

    override suspend fun appendAdd(noteId: Long, stroke: Stroke) {
        val annotationSetId = activePdfAnnotationSetId(noteId)
        appendAdd(noteId, annotationSetId, stroke)
    }

    override suspend fun appendAdd(noteId: Long, annotationSetId: String, stroke: Stroke) {
        val strokeData = strokeManager.toStrokeData(stroke)
        if (strokeData.points.isEmpty()) {
            android.util.Log.w(TAG, "appendAdd skipped empty points noteId=$noteId annotationSetId=$annotationSetId strokeId=${stroke.id}")
            return
        }
        appendOperation(noteId, annotationSetId, NoteOperation(type = OpType.ADD, stroke = strokeData))
        android.util.Log.d(TAG, "appendAdd noteId=$noteId annotationSetId=$annotationSetId strokeId=${stroke.id} points=${strokeData.points.size} pageIndex=${strokeData.pageIndex}")
    }

    override suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) {
        val annotationSetId = activePdfAnnotationSetId(noteId)
        appendRemoveMany(noteId, annotationSetId, targetIds)
    }

    override suspend fun appendRemoveMany(noteId: Long, annotationSetId: String, targetIds: List<Int>) {
        if (targetIds.isEmpty()) {
            return
        }
        appendOperation(noteId, annotationSetId, NoteOperation(type = OpType.REMOVE_MANY, targetIds = targetIds))
        android.util.Log.d(TAG, "appendRemoveMany noteId=$noteId annotationSetId=$annotationSetId ids=${targetIds.size}")
    }

    override suspend fun appendClear(noteId: Long) {
        val annotationSetId = activePdfAnnotationSetId(noteId)
        appendClear(noteId, annotationSetId)
    }

    override suspend fun appendClear(noteId: Long, annotationSetId: String) {
        appendOperation(noteId, annotationSetId, NoteOperation(type = OpType.CLEAR))
        android.util.Log.d(TAG, "appendClear noteId=$noteId annotationSetId=$annotationSetId")
    }

    override suspend fun compact(noteId: Long, strokes: List<Stroke>): String? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val annotationSetId = activePdfAnnotationSetIdLocked(noteId)
            compactLocked(noteId, annotationSetId, strokes)
        }
    }

    override suspend fun compact(noteId: Long, annotationSetId: String, strokes: List<Stroke>): String? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            compactLocked(noteId, annotationSetId, strokes)
        }
    }

    private fun compactLocked(noteId: Long, annotationSetId: String, strokes: List<Stroke>): String? {
        ensureAnnotationSetContentParent(noteId, annotationSetId)
        val files = annotationSetContentFiles(noteId, annotationSetId)
        val mergedStrokeMap = readMergedStrokeData(noteId, annotationSetId)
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
            "compact noteId=$noteId annotationSetId=$annotationSetId snapshotStrokes=${mergedStrokes.size} pages=${strokeDataPageSummary(mergedStrokes)}"
        )
        return try {
            val previewStrokes = mergedStrokes.mapNotNull { strokeData ->
                strokeManager.buildStrokeFromData(strokeData)
            }
            generatePreview(noteId, previewStrokes, readMathWidgets(noteId, annotationSetId))
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException) {
                throw t
            }
            android.util.Log.w(TAG, "generatePreview failed noteId=$noteId annotationSetId=$annotationSetId", t)
            null
        }
    }

    override fun deleteNoteFiles(noteId: Long) {
        fileStore.deleteNoteFiles(noteId)
    }

    override fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long) {
        fileStore.copyNoteFiles(sourceNoteId, targetNoteId)
    }

    private suspend fun appendOperation(noteId: Long, annotationSetId: String, operation: NoteOperation) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                ensureAnnotationSetContentParent(noteId, annotationSetId)
                val operationFile = annotationSetContentFiles(noteId, annotationSetId).operationFile
                var payloadSize = 0
                DataOutputStream(BufferedOutputStream(FileOutputStream(operationFile, true))).use { output ->
                    val payload = proto.encodeToByteArray(NoteOperation.serializer(), operation)
                    payloadSize = payload.size
                    output.writeInt(payload.size)
                    output.write(payload)
                }
                android.util.Log.d(
                    TAG,
                    "appendOperation noteId=$noteId annotationSetId=$annotationSetId type=${operation.type} payloadBytes=$payloadSize opsBytesAfter=${operationFile.length()}"
                )
            }
        }
    }

    private fun readSnapshot(noteId: Long, annotationSetId: String = DEFAULT_PDF_ANNOTATION_SET_ID): NoteSnapshot? {
        val snapshotFile = annotationSetContentFiles(noteId, annotationSetId).snapshotFile
        if (!snapshotFile.exists()) {
            android.util.Log.d(TAG, "readSnapshot missing noteId=$noteId annotationSetId=$annotationSetId path=${snapshotFile.absolutePath}")
            return null
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(snapshotFile))).use { inputStream ->
                val bytes = inputStream.readBytes()
                val snapshot = proto.decodeFromByteArray(NoteSnapshot.serializer(), bytes)
                android.util.Log.d(
                    TAG,
                    "readSnapshot ok noteId=$noteId annotationSetId=$annotationSetId fileBytes=${snapshotFile.length()} decodedBytes=${bytes.size} version=${snapshot.version} strokes=${snapshot.strokes.size} pages=${strokeDataPageSummary(snapshot.strokes)}"
                )
                snapshot
            }
        } catch (exception: Exception) {
            android.util.Log.w(
                TAG,
                "readSnapshot failed noteId=$noteId annotationSetId=$annotationSetId fileBytes=${snapshotFile.length()} error=${exception::class.java.simpleName}:${exception.message}",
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

    private fun readImageObjects(noteId: Long, annotationSetId: String = DEFAULT_PDF_ANNOTATION_SET_ID): List<ImageObjectData> {
        val imageObjectFile = annotationSetContentFiles(noteId, annotationSetId).imageObjectFile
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
            android.util.Log.w(TAG, "readImageObjects failed noteId=$noteId annotationSetId=$annotationSetId", t)
            emptyList()
        }
    }

    private fun ensurePdfAnnotationSets(
        noteId: Long,
        persistIfMissing: Boolean = true,
    ): List<PdfAnnotationSetData> {
        val annotationSetFile = fileStore.pdfAnnotationSetFile(noteId)
        val loadedSets = readPdfAnnotationSetSnapshot(noteId)?.sets.orEmpty()
        val now = System.currentTimeMillis()
        val normalizedSets = normalizePdfAnnotationSets(loadedSets, now)

        if (!annotationSetFile.exists() || loadedSets != normalizedSets) {
            if (!persistIfMissing && !annotationSetFile.exists()) {
                return normalizedSets
            }
            fileStore.ensureNoteDir(noteId)
            writePdfAnnotationSetSnapshotAtomically(
                annotationSetFile = annotationSetFile,
                snapshot = PdfAnnotationSetSnapshot(sets = normalizedSets),
            )
        }

        normalizedSets.forEach { set ->
            if (set.annotationSetId != DEFAULT_PDF_ANNOTATION_SET_ID) {
                fileStore.ensurePdfAnnotationSetDir(noteId, set.annotationSetId)
            }
        }
        return normalizedSets
    }

    private fun readPdfAnnotationSetSnapshot(noteId: Long): PdfAnnotationSetSnapshot? {
        val annotationSetFile = fileStore.pdfAnnotationSetFile(noteId)
        if (!annotationSetFile.exists()) {
            return null
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(annotationSetFile))).use { input ->
                val bytes = input.readBytes()
                proto.decodeFromByteArray(PdfAnnotationSetSnapshot.serializer(), bytes)
            }
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "readPdfAnnotationSetSnapshot failed noteId=$noteId", t)
            null
        }
    }

    private fun normalizePdfAnnotationSets(
        sets: List<PdfAnnotationSetData>,
        now: Long,
    ): List<PdfAnnotationSetData> {
        val deduped = LinkedHashMap<String, PdfAnnotationSetData>()
        sets.forEach { set ->
            val id = set.annotationSetId.trim()
            if (id.isBlank()) {
                return@forEach
            }
            if (!deduped.containsKey(id)) {
                deduped[id] = set.copy(
                    annotationSetId = id,
                    name = set.name.trim().ifBlank { "Annotation Set ${deduped.size + 1}" },
                    createdAt = set.createdAt.takeIf { it > 0L } ?: now,
                    updatedAt = set.updatedAt.takeIf { it > 0L } ?: now,
                )
            }
        }

        if (deduped.isEmpty()) {
            return listOf(defaultPdfAnnotationSet(now))
        }

        val orderedSets = deduped.values.toList()
        val activeId = orderedSets.firstOrNull { it.active && it.visible }?.annotationSetId
            ?: orderedSets.firstOrNull { it.visible }?.annotationSetId
            ?: orderedSets.first().annotationSetId
        return orderedSets.map { set ->
            val isActive = set.annotationSetId == activeId
            set.copy(
                active = isActive,
                visible = if (isActive) true else set.visible,
            )
        }
    }

    private suspend fun activePdfAnnotationSetId(noteId: Long): String = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            activePdfAnnotationSetIdLocked(noteId)
        }
    }

    private fun activePdfAnnotationSetIdLocked(noteId: Long): String {
        return ensurePdfAnnotationSets(noteId).firstOrNull { it.active }?.annotationSetId ?: DEFAULT_PDF_ANNOTATION_SET_ID
    }

    private fun annotationSetContentFiles(noteId: Long, annotationSetId: String): AnnotationSetContentFiles {
        return if (annotationSetId == DEFAULT_PDF_ANNOTATION_SET_ID) {
            AnnotationSetContentFiles(
                snapshotFile = fileStore.snapshotFile(noteId),
                operationFile = fileStore.operationFile(noteId),
                mathSnapshotFile = fileStore.mathSnapshotFile(noteId),
                imageObjectFile = fileStore.imageObjectFile(noteId),
            )
        } else {
            AnnotationSetContentFiles(
                snapshotFile = fileStore.pdfAnnotationSetSnapshotFile(noteId, annotationSetId),
                operationFile = fileStore.pdfAnnotationSetOperationFile(noteId, annotationSetId),
                mathSnapshotFile = fileStore.pdfAnnotationSetMathSnapshotFile(noteId, annotationSetId),
                imageObjectFile = fileStore.pdfAnnotationSetImageObjectFile(noteId, annotationSetId),
            )
        }
    }

    private fun ensureAnnotationSetContentParent(noteId: Long, annotationSetId: String) {
        if (annotationSetId == DEFAULT_PDF_ANNOTATION_SET_ID) {
            fileStore.ensureNoteDir(noteId)
        } else {
            fileStore.ensurePdfAnnotationSetDir(noteId, annotationSetId)
        }
    }

    private fun maxPersistedStrokeId(noteId: Long): Int {
        val setIds = ensurePdfAnnotationSets(noteId, persistIfMissing = false).map { it.annotationSetId }
        return setIds
            .asSequence()
            .mapNotNull { setId -> readMergedStrokeData(noteId, setId).keys.maxOrNull() }
            .maxOrNull() ?: 0
    }

    private fun shiftAnnotationSetPagesForPdfInsert(
        noteId: Long,
        annotationSetIds: List<String>,
        insertedPageStart: Int,
        insertedPageCount: Int,
    ) {
        annotationSetIds.forEach { annotationSetId ->
            val files = annotationSetContentFiles(noteId, annotationSetId)
            val mergedStrokeData = readMergedStrokeData(noteId, annotationSetId).values.toList()
            val mathWidgets = readMathWidgets(noteId, annotationSetId)
            val imageObjects = readImageObjects(noteId, annotationSetId)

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

            ensureAnnotationSetContentParent(noteId, annotationSetId)
            writeSnapshotAtomically(files.snapshotFile, files.operationFile, shiftedStrokeSnapshot)
            writeMathSnapshotAtomically(files.mathSnapshotFile, shiftedMathSnapshot)
            writeImageObjectSnapshotAtomically(files.imageObjectFile, shiftedImageSnapshot)
        }
    }

    private fun readMathSnapshot(noteId: Long, annotationSetId: String = DEFAULT_PDF_ANNOTATION_SET_ID): MathSnapshot? {
        val mathSnapshotFile = annotationSetContentFiles(noteId, annotationSetId).mathSnapshotFile
        if (!mathSnapshotFile.exists()) {
            android.util.Log.d(TAG, "readMathSnapshot missing noteId=$noteId annotationSetId=$annotationSetId path=${mathSnapshotFile.absolutePath}")
            return null
        }
        return try {
            GZIPInputStream(BufferedInputStream(FileInputStream(mathSnapshotFile))).use { inputStream ->
                val bytes = inputStream.readBytes()
                val snapshot = proto.decodeFromByteArray(MathSnapshot.serializer(), bytes)
                android.util.Log.d(
                    TAG,
                    "readMathSnapshot ok noteId=$noteId annotationSetId=$annotationSetId fileBytes=${mathSnapshotFile.length()} decodedBytes=${bytes.size} widgets=${snapshot.widgets.size}"
                )
                snapshot
            }
        } catch (exception: Exception) {
            android.util.Log.w(
                TAG,
                "readMathSnapshot failed noteId=$noteId annotationSetId=$annotationSetId fileBytes=${mathSnapshotFile.length()} error=${exception::class.java.simpleName}:${exception.message}",
                exception
            )
            null
        }
    }

    private fun readMathWidgets(noteId: Long, annotationSetId: String = DEFAULT_PDF_ANNOTATION_SET_ID): List<MathWidget> {
        val loadedWidgets = readMathSnapshot(noteId, annotationSetId)?.widgets?.map { it.toMathWidget() } ?: emptyList()
        if (loadedWidgets.isEmpty()) {
            android.util.Log.d(TAG, "readMathWidgets noteId=$noteId annotationSetId=$annotationSetId empty")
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
            "readMathWidgets noteId=$noteId annotationSetId=$annotationSetId loaded=${loadedWidgets.size} normalized=${normalizedWidgets.size} maxId=$maxNormalizedId maxDependencyGroupId=$maxDependencyGroupId"
        )

        return normalizedWidgets
    }

    private fun readMergedStrokeData(noteId: Long, annotationSetId: String = DEFAULT_PDF_ANNOTATION_SET_ID): LinkedHashMap<Int, StrokeData> {
        val snapshot = readSnapshot(noteId, annotationSetId)
        val operations = readOperations(noteId, annotationSetId)
        val strokeMap = LinkedHashMap<Int, StrokeData>()

        snapshot?.strokes?.forEach { strokeMap[it.id] = it }
        operations.forEach { operation ->
            applyOperation(strokeMap, operation)
        }

        android.util.Log.d(
            TAG,
            "readMergedStrokeData noteId=$noteId annotationSetId=$annotationSetId snapshotStrokes=${snapshot?.strokes?.size ?: 0} ops=${operations.size} (${operationSummary(operations)}) merged=${strokeMap.size} pages=${strokeDataPageSummary(strokeMap.values)}"
        )
        return strokeMap
    }

    private fun readMergedStrokes(noteId: Long, annotationSetId: String = DEFAULT_PDF_ANNOTATION_SET_ID): List<Stroke> {
        val strokeMap = readMergedStrokeData(noteId, annotationSetId)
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
                        "readMergedStrokes dropped noteId=$noteId annotationSetId=$annotationSetId strokeId=${strokeData.id} points=${strokeData.points.size} width=${strokeData.width} pageIndex=${strokeData.pageIndex}"
                    )
                }
            }
        }
        if (droppedCount > 3) {
            android.util.Log.w(TAG, "readMergedStrokes noteId=$noteId annotationSetId=$annotationSetId droppedAdditional=${droppedCount - 3}")
        }
        android.util.Log.d(
            TAG,
            "readMergedStrokes noteId=$noteId annotationSetId=$annotationSetId mergedData=${strokeMap.size} rebuilt=${rebuilt.size} dropped=$droppedCount pages=${strokePageSummary(rebuilt)}"
        )
        if (rebuilt.isEmpty() && strokeMap.isNotEmpty()) {
            android.util.Log.w(TAG, "readMergedStrokes rebuilt empty noteId=$noteId annotationSetId=$annotationSetId while mergedData=${strokeMap.size}")
        }
        return rebuilt
    }

    private fun readOperations(noteId: Long, annotationSetId: String = DEFAULT_PDF_ANNOTATION_SET_ID): List<NoteOperation> {
        val operationFile = annotationSetContentFiles(noteId, annotationSetId).operationFile
        if (!operationFile.exists()) {
            android.util.Log.d(TAG, "readOperations missing noteId=$noteId annotationSetId=$annotationSetId path=${operationFile.absolutePath}")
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
                    android.util.Log.w(TAG, "readOperations invalid payload size=$size noteId=$noteId annotationSetId=$annotationSetId")
                    break
                }
                val payload = ByteArray(size)
                try {
                    input.readFully(payload)
                } catch (endOfFile: EOFException) {
                    breakReason = "truncated:$size"
                    android.util.Log.w(TAG, "readOperations truncated payload noteId=$noteId annotationSetId=$annotationSetId size=$size")
                    break
                }
                try {
                    val operation = proto.decodeFromByteArray(NoteOperation.serializer(), payload)
                    operations.add(operation)
                } catch (exception: Exception) {
                    breakReason = "decode-failure:${exception::class.java.simpleName}"
                    android.util.Log.w(TAG, "readOperations decode failure noteId=$noteId annotationSetId=$annotationSetId", exception)
                    break
                }
            }
        }
        android.util.Log.d(
            TAG,
            "readOperations noteId=$noteId annotationSetId=$annotationSetId fileBytes=${operationFile.length()} ops=${operations.size} (${operationSummary(operations)}) stop=$breakReason"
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
        val tempFile = File(parentFile, "math.bin.tmp")
        val backupFile = File(parentFile, "math.bin.bak")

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

    private fun writePdfAnnotationSetSnapshotAtomically(annotationSetFile: File, snapshot: PdfAnnotationSetSnapshot) {
        val parentFile = annotationSetFile.parentFile ?: throw IOException("PDF annotation set file missing parent directory")
        parentFile.mkdirs()
        val tempFile = File(parentFile, "pdf_annotation_sets.bin.tmp")
        val backupFile = File(parentFile, "pdf_annotation_sets.bin.bak")

        if (backupFile.exists() && !backupFile.delete()) {
            throw IOException("Unable to clear stale PDF annotation set backup")
        }

        GZIPOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { outputStream ->
            outputStream.write(proto.encodeToByteArray(PdfAnnotationSetSnapshot.serializer(), snapshot))
            outputStream.flush()
        }

        var replacedSnapshot = false
        try {
            if (annotationSetFile.exists() && !annotationSetFile.renameTo(backupFile)) {
                throw IOException("Unable to back up existing PDF annotation set snapshot")
            }
            if (!tempFile.renameTo(annotationSetFile)) {
                throw IOException("Unable to replace PDF annotation set snapshot")
            }
            replacedSnapshot = true
        } catch (exception: Exception) {
            if (exception is java.util.concurrent.CancellationException) {
                throw exception
            }
            if (replacedSnapshot) {
                annotationSetFile.delete()
                if (backupFile.exists()) {
                    backupFile.renameTo(annotationSetFile)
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
