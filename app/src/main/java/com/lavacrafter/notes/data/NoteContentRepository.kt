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
import android.net.Uri
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.isRenderableOnMainNote
import com.lavacrafter.notes.math.matchesCanvasNotePage
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf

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
    private val branchStore = NoteBranchStore(fileStore, proto)
    private val strokeBranchStore = StrokeBranchStore(fileStore, strokeManager, proto)
    private val imageBranchStore = ImageBranchStore(fileStore, proto)
    private val sharedContentStore = SharedNoteContentStore(context, fileStore, proto)
    private val pageMetadataStore = PageMetadataStore(fileStore, proto)
    private val branchPageContentStore = BranchPageContentStore(context, fileStore, pageMetadataStore, proto)
    private val branchMathEmbedStore = BranchMathEmbedStore(fileStore, proto)
    private val branchContentMutationCoordinator = BranchContentMutationCoordinator(
        branchPageContentStore, strokeBranchStore, imageBranchStore, branchMathEmbedStore,
    )
    private val assetGarbageCollector = NoteAssetGarbageCollector(
        fileStore = fileStore,
        scanner = NoteAssetReferenceScanner(branchPageContentStore, imageBranchStore),
    )
    private val appendMutexByNote = mutableMapOf<Long, Mutex>()
    private val previewGenerator = NotePreviewGenerator(context, fileStore)
    private val documentLoader = NoteDocumentLoader(
        branchContentMutationCoordinator = branchContentMutationCoordinator,
        strokeBranchStore = strokeBranchStore,
        branchMathEmbedStore = branchMathEmbedStore,
        sharedContentStore = sharedContentStore,
        strokeManager = strokeManager,
    )
    private val noteBranchService = NoteBranchService(
        fileStore = fileStore,
        branchStore = branchStore,
        strokeBranchStore = strokeBranchStore,
        imageBranchStore = imageBranchStore,
        branchPageContentStore = branchPageContentStore,
        branchMathEmbedStore = branchMathEmbedStore,
        pageMetadataStore = pageMetadataStore,
        documentLoader = documentLoader,
        assetGarbageCollector = assetGarbageCollector,
    )
    private val imageImportService = ImageImportService(
        context = context,
        fileStore = fileStore,
        sharedContentStore = sharedContentStore,
        branchStore = branchStore,
        imageBranchStore = imageBranchStore,
        branchPageContentStore = branchPageContentStore,
    )
    private val pdfImportService = PdfImportService(
        context = context,
        fileStore = fileStore,
        pageMetadataStore = pageMetadataStore,
        branchPageContentStore = branchPageContentStore,
    )
    private val notePageService = NotePageService(
        branchStore = branchStore,
        strokeBranchStore = strokeBranchStore,
        imageBranchStore = imageBranchStore,
        sharedContentStore = sharedContentStore,
        pageMetadataStore = pageMetadataStore,
        branchPageContentStore = branchPageContentStore,
        branchContentMutationCoordinator = branchContentMutationCoordinator,
        assetGarbageCollector = assetGarbageCollector,
        strokeManager = strokeManager,
    )
    private val mathWorkspaceService = MathWorkspaceService(
        branchStore = branchStore,
        strokeBranchStore = strokeBranchStore,
        sharedContentStore = sharedContentStore,
        branchPageContentStore = branchPageContentStore,
        branchMathEmbedStore = branchMathEmbedStore,
        documentLoader = documentLoader,
    )
    private val strokeMutationService = StrokeMutationService(
        strokeManager = strokeManager,
        strokeBranchStore = strokeBranchStore,
        branchPageContentStore = branchPageContentStore,
        branchMathEmbedStore = branchMathEmbedStore,
    )

    private fun mutexFor(noteId: Long): Mutex = synchronized(appendMutexByNote) {
        appendMutexByNote.getOrPut(noteId) { Mutex() }
    }

    /** Creates all required default-branch files only for a genuinely new, empty note directory. */
    private fun initializeEmptyNoteIfNeeded(noteId: Long) {
        if (fileStore.branchesFile(noteId).exists() || fileStore.existingBranchIds(noteId).isNotEmpty()) {
            return
        }
        pageMetadataStore.initializeNote(noteId, NotePageDefaults())
    }

    private suspend fun activeBranchIdForOperation(noteId: Long): String = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            initializeEmptyNoteIfNeeded(noteId)
            branchStore.activeBranchId(noteId)
        }
    }

    override suspend fun loadNote(noteId: Long): NoteLoadResult =
        loadNote(noteId, activeBranchIdForOperation(noteId))

    override suspend fun loadNote(noteId: Long, branchId: String): NoteLoadResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            initializeEmptyNoteIfNeeded(noteId)
            documentLoader.load(noteId, branchId, branchStore.ensureBranches(noteId))
        }
    }

    override suspend fun loadPage(noteId: Long, pageIndex: Int): DocumentPageSnapshot =
        loadPage(noteId, activeBranchIdForOperation(noteId), pageIndex)

    override suspend fun loadPage(noteId: Long, branchId: String, pageIndex: Int): DocumentPageSnapshot = withContext(Dispatchers.IO) {
        val result = loadNote(noteId, branchId)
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

    override suspend fun saveMathWidgets(noteId: Long, widgets: List<MathWidget>): NotePreviewGenerationResult =
        saveMathWidgets(noteId, activeBranchIdForOperation(noteId), widgets)

    override suspend fun saveMathWidgets(noteId: Long, branchId: String, widgets: List<MathWidget>): NotePreviewGenerationResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val previewContent = mathWorkspaceService.saveMathWidgets(noteId, branchId, widgets)
            android.util.Log.d(
                TAG,
                "saveMathWidgets noteId=$noteId branchId=$branchId pagesForPreview=${previewContent.pageContents.size} strokesForPreview=${previewContent.strokes.size}"
            )
            generatePreviewSafely(noteId, branchId, "full math save", previewContent)
        }
    }

    override suspend fun loadMathWidgets(noteId: Long): List<MathWidget> =
        loadMathWidgets(noteId, activeBranchIdForOperation(noteId))

    override suspend fun loadMathWidgets(noteId: Long, branchId: String): List<MathWidget> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            mathWorkspaceService.loadMathWidgets(noteId, branchId)
        }
    }

    override suspend fun loadMathWorkspaces(noteId: Long): List<MathWorkspaceData> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock { mathWorkspaceService.loadMathWorkspaces(noteId) }
    }

    override suspend fun loadMathWorkspacePages(noteId: Long, workspaceId: Long): List<MathWorkspacePageData> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock { mathWorkspaceService.loadMathWorkspacePages(noteId, workspaceId) }
    }

    override suspend fun ensureDefaultMathWorkspacePage(noteId: Long): MathWorkspacePageData = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock { mathWorkspaceService.ensureDefaultMathWorkspacePage(noteId) }
    }

    override suspend fun createMathWorkspace(noteId: Long, name: String): MathWorkspaceData = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock { mathWorkspaceService.createMathWorkspace(noteId, name) }
    }

    override suspend fun createMathWorkspacePage(
        noteId: Long,
        workspaceId: Long,
        name: String?,
    ): MathWorkspacePageData = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock { mathWorkspaceService.createMathWorkspacePage(noteId, workspaceId, name) }
    }

    override suspend fun loadMathWorkspaceWidgets(
        noteId: Long,
        workspaceId: Long,
        workspacePageId: Long,
    ): List<MathWidget> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock { mathWorkspaceService.loadMathWorkspaceWidgets(noteId, workspaceId, workspacePageId) }
    }

    override suspend fun saveMathWorkspaceWidgets(
        noteId: Long,
        workspaceId: Long,
        workspacePageId: Long,
        widgets: List<MathWidget>,
    ): NotePreviewGenerationResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val activeBranchId = branchStore.activeBranchId(noteId)
            val previewContent = mathWorkspaceService.saveMathWorkspaceWidgets(
                noteId,
                workspaceId,
                workspacePageId,
                widgets,
                activeBranchId,
            )
            generatePreviewSafely(
                noteId,
                activeBranchId,
                "math workspace save",
                previewContent,
            )
        }
    }

    override suspend fun saveMathWorkspaceContent(
        noteId: Long,
        workspaceId: Long,
        workspacePageId: Long,
        widgets: List<MathWidget>,
    ) = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            mathWorkspaceService.saveMathWorkspaceContent(noteId, workspaceId, workspacePageId, widgets)
        }
    }

    override suspend fun deleteMathWorkspace(
        noteId: Long,
        workspaceId: Long,
        confirmReferencedEmbeds: Boolean,
    ): MathWorkspaceDeleteResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock { mathWorkspaceService.deleteMathWorkspace(noteId, workspaceId, confirmReferencedEmbeds) }
    }

    override suspend fun deleteMathWorkspacePage(
        noteId: Long,
        workspaceId: Long,
        workspacePageId: Long,
        confirmReferencedEmbeds: Boolean,
    ): MathWorkspaceDeleteResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            mathWorkspaceService.deleteMathWorkspacePage(noteId, workspaceId, workspacePageId, confirmReferencedEmbeds)
        }
    }

    override fun noteContentFileStore(): NoteContentFileStore = fileStore

    override suspend fun loadPageContents(noteId: Long): List<PageContentData> =
        loadPageContents(noteId, activeBranchIdForOperation(noteId))

    override suspend fun loadPageContents(noteId: Long, branchId: String): List<PageContentData> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            initializeEmptyNoteIfNeeded(noteId)
            notePageService.loadPageContents(noteId, branchId)
        }
    }

    override suspend fun savePageContents(noteId: Long, pageContents: List<PageContentData>) =
        savePageContents(noteId, activeBranchIdForOperation(noteId), pageContents)

    override suspend fun savePageContents(noteId: Long, branchId: String, pageContents: List<PageContentData>) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                notePageService.savePageContents(noteId, branchId, pageContents)
            }
        }
    }

    override suspend fun loadPageDefaults(noteId: Long): NotePageDefaults = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock { notePageService.loadPageDefaults(noteId) }
    }

    override suspend fun updatePageDefaults(noteId: Long, defaults: NotePageDefaults) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock { notePageService.updatePageDefaults(noteId, defaults) }
        }
    }

    override suspend fun addStandardPage(noteId: Long, insertAtPageIndex: Int?): PageOperationResult =
        addStandardPage(noteId, activeBranchIdForOperation(noteId), insertAtPageIndex)

    override suspend fun addStandardPage(noteId: Long, branchId: String, insertAtPageIndex: Int?): PageOperationResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock { notePageService.addStandardPage(noteId, branchId, insertAtPageIndex) }
    }

    override suspend fun movePage(noteId: Long, pageId: Long, targetPageIndex: Int): PageOperationResult? =
        movePage(noteId, activeBranchIdForOperation(noteId), pageId, targetPageIndex)

    override suspend fun movePage(noteId: Long, branchId: String, pageId: Long, targetPageIndex: Int): PageOperationResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock { notePageService.movePage(noteId, branchId, pageId, targetPageIndex) }
    }

    override suspend fun deletePage(noteId: Long, pageId: Long): PageOperationResult? =
        deletePage(noteId, activeBranchIdForOperation(noteId), pageId)

    override suspend fun deletePage(noteId: Long, branchId: String, pageId: Long): PageOperationResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock { notePageService.deletePage(noteId, branchId, pageId) }
    }

    override suspend fun copyPage(noteId: Long, pageId: Long, insertAtPageIndex: Int?): PageOperationResult? =
        copyPage(noteId, activeBranchIdForOperation(noteId), pageId, insertAtPageIndex)

    override suspend fun copyPage(noteId: Long, branchId: String, pageId: Long, insertAtPageIndex: Int?): PageOperationResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock { notePageService.copyPage(noteId, branchId, pageId, insertAtPageIndex) }
    }

    override suspend fun saveImageObjects(noteId: Long, branchId: String, imageObjects: List<ImageObjectData>) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock { notePageService.saveImageObjects(noteId, branchId, imageObjects) }
        }
    }

    override suspend fun loadNoteBranches(noteId: Long): List<NoteBranchMeta> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock { noteBranchService.list(noteId) }
    }

    override suspend fun loadNoteBranchContent(noteId: Long, branchId: String): NoteBranchContent = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            noteBranchService.loadContent(noteId, branchId)
        }
    }

    override suspend fun createNoteBranch(noteId: Long, displayName: String): NoteBranchMeta = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            noteBranchService.createFromActive(noteId, displayName)
        }
    }

    override suspend fun createEmptyNoteBranch(noteId: Long, displayName: String): NoteBranchMeta = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            noteBranchService.createEmpty(noteId, displayName)
        }
    }

    override suspend fun renameNoteBranch(noteId: Long, branchId: String, displayName: String): List<NoteBranchMeta> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            noteBranchService.rename(noteId, branchId, displayName)
        }
    }

    override suspend fun duplicateNoteBranch(noteId: Long, sourceBranchId: String, displayName: String): NoteBranchMeta = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            noteBranchService.duplicate(noteId, sourceBranchId, displayName)
        }
    }

    override suspend fun deleteNoteBranch(noteId: Long, branchId: String): List<NoteBranchMeta> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            noteBranchService.delete(noteId, branchId)
        }
    }

    override suspend fun setActiveNoteBranch(noteId: Long, branchId: String): List<NoteBranchMeta> = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            noteBranchService.setActive(noteId, branchId)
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
        centerXOnPage: Float?,
        centerYOnPage: Float?,
        assetPolicy: ImageImportAssetPolicy,
    ): ImageImportResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            imageImportService.import(
                noteId = noteId,
                branchId = branchId,
                sourceUri = sourceUri,
                pageIndex = pageIndex,
                pageWidthPx = pageWidthPx,
                pageHeightPx = pageHeightPx,
                pageId = pageId,
                centerXOnPage = centerXOnPage,
                centerYOnPage = centerYOnPage,
                assetPolicy = assetPolicy,
            )
        }
    }

    override suspend fun importPdf(noteId: Long, sourceUri: Uri, insertAtPageIndex: Int?): PdfImportResult? =
        importPdf(noteId, activeBranchIdForOperation(noteId), sourceUri, insertAtPageIndex)

    override suspend fun importPdf(noteId: Long, branchId: String, sourceUri: Uri, insertAtPageIndex: Int?): PdfImportResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            pdfImportService.import(noteId, branchId, sourceUri, insertAtPageIndex)
        }
    }

    override suspend fun saveMathWidgets(noteId: Long, pageIndex: Int, widgets: List<MathWidget>): NotePreviewGenerationResult =
        saveMathWidgets(noteId, activeBranchIdForOperation(noteId), pageIndex, widgets)

    override suspend fun saveMathWidgets(noteId: Long, branchId: String, pageIndex: Int, widgets: List<MathWidget>): NotePreviewGenerationResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val previewContent = mathWorkspaceService.saveMathWidgetsForPage(noteId, branchId, pageIndex, widgets)
            android.util.Log.d(
                TAG,
                "saveMathWidgets noteId=$noteId branchId=$branchId pageIndex=$pageIndex incoming=${widgets.size} pagesForPreview=${previewContent.pageContents.size} strokesForPreview=${previewContent.strokes.size}",
            )
            generatePreviewSafely(noteId, branchId, "math", previewContent)
        }
    }

    private suspend fun generatePreviewSafely(
        noteId: Long,
        branchId: String,
        operation: String,
        previewContent: NotePreviewContent,
    ): NotePreviewGenerationResult = try {
        previewGenerator.generate(noteId, previewContent).also { result ->
            when (result) {
                is NotePreviewGenerationResult.Generated,
                NotePreviewGenerationResult.Empty -> Unit
                is NotePreviewGenerationResult.Failed -> {
                    android.util.Log.w(TAG, "generatePreview for $operation failed noteId=$noteId branchId=$branchId", result.cause)
                }
            }
        }
    } catch (error: Throwable) {
        if (error is java.util.concurrent.CancellationException) throw error
        android.util.Log.w(TAG, "generatePreview for $operation failed noteId=$noteId branchId=$branchId", error)
        NotePreviewGenerationResult.Failed(error)
    }

    override suspend fun appendAdd(noteId: Long, stroke: Stroke) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                strokeMutationService.appendAdd(noteId, branchStore.activeBranchId(noteId), stroke)
            }
        }
    }

    override suspend fun appendMutations(noteId: Long, mutations: List<BranchNoteMutation>) {
        if (mutations.isEmpty()) {
            return
        }
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock { strokeMutationService.appendMutations(noteId, mutations) }
        }
    }

    override suspend fun appendAdd(noteId: Long, branchId: String, stroke: Stroke) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock { strokeMutationService.appendAdd(noteId, branchId, stroke) }
        }
    }

    override suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                strokeMutationService.appendRemoveMany(noteId, branchStore.activeBranchId(noteId), targetIds)
            }
        }
    }

    override suspend fun appendRemoveMany(noteId: Long, branchId: String, targetIds: List<Int>) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock { strokeMutationService.appendRemoveMany(noteId, branchId, targetIds) }
        }
    }

    override suspend fun appendClear(noteId: Long) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                strokeMutationService.appendClear(noteId, branchStore.activeBranchId(noteId))
            }
        }
    }

    override suspend fun appendClear(noteId: Long, branchId: String) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock { strokeMutationService.appendClear(noteId, branchId) }
        }
    }

    override suspend fun compact(noteId: Long, strokes: List<Stroke>): NotePreviewGenerationResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            val branchId = branchStore.activeBranchId(noteId)
            generatePreviewSafely(noteId, branchId, "compaction", strokeMutationService.compact(noteId, branchId, strokes))
        }
    }

    override suspend fun compact(noteId: Long, branchId: String, strokes: List<Stroke>): NotePreviewGenerationResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            generatePreviewSafely(noteId, branchId, "compaction", strokeMutationService.compact(noteId, branchId, strokes))
        }
    }

    override suspend fun refreshPreview(noteId: Long, branchId: String): NotePreviewGenerationResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            initializeEmptyNoteIfNeeded(noteId)
            generatePreviewSafely(
                noteId = noteId,
                branchId = branchId,
                operation = "explicit refresh",
                previewContent = NotePreviewContent(
                    strokes = strokeBranchStore.readMergedStrokes(noteId, branchId),
                    pageContents = branchPageContentStore.loadPageContents(noteId, branchId),
                    mathWidgets = branchMathEmbedStore.readWidgets(noteId, branchId),
                ),
            )
        }
    }

    override suspend fun refreshPreview(noteId: Long): NotePreviewGenerationResult =
        refreshPreview(noteId, activeBranchIdForOperation(noteId))

    override fun deleteNoteFiles(noteId: Long) {
        fileStore.deleteNoteFiles(noteId)
    }

    override fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long) {
        fileStore.copyNoteFiles(sourceNoteId, targetNoteId)
    }

}
