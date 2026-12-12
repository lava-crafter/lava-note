// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.lavacrafter.notes.automation.ProfileCanvasAutomationBridge
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.isRenderableOnMainNote
import com.lavacrafter.notes.math.matchesCanvasNotePage
import com.lavacrafter.notes.math.mathPlacedOnPagesIfSavedInDocumentCoordinates
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf

@OptIn(ExperimentalSerializationApi::class)
class NoteContentRepository internal constructor(
    private val context: Context,
    private val strokeManager: StrokeManager,
    /** Null reads PDFs with Pdfium, which is device-only; host tests pass their own. */
    pdfSourceInspector: PdfSourceInspector?,
    /** The page store's largest commit record; host tests lower it to reach the rebuild a larger one takes. */
    maxPageCommitBytes: Int = OperationLog.MAX_RECORD_BYTES,
    /** The app's record of each note's active branch; null uses the one in `branches.bin`. */
    localActiveBranches: LocalActiveBranches? = null,
    /** Null draws previews with the real painter; host tests pass their own. */
    previewGeneratorFactory: ((NoteContentFileStore) -> NotePreviewGenerator)? = null,
) : DocumentSource, NoteFileSnapshots {
    constructor(context: Context, strokeManager: StrokeManager) : this(context, strokeManager, null)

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
    private val branchStore = NoteBranchStore(fileStore, proto, localActiveBranches)
    private val quarantine = NoteQuarantine(fileStore)
    private val strokeBranchStore = StrokeBranchStore(fileStore, strokeManager, proto, quarantine)
    private val imageBranchStore = ImageBranchStore(fileStore, proto)
    // Setting aside an unreadable math source changes the note, also under readLocked.
    private val sharedContentStore = SharedNoteContentStore(context, fileStore, proto) { noteId ->
        mutexFor(noteId).markWritten()
    }
    private val pageMetadataStore = PageMetadataStore(fileStore, proto)
    private val branchPageContentStore = BranchPageContentStore(context, fileStore, pageMetadataStore, proto)
    private val branchMathEmbedStore = BranchMathEmbedStore(fileStore, proto)
    private val branchPageStore = BranchPageStore(fileStore, strokeManager, proto, quarantine = quarantine, maxCommitBytes = maxPageCommitBytes)
    private val branchContentMutationCoordinator = BranchContentMutationCoordinator(
        branchPageContentStore, strokeBranchStore, imageBranchStore, branchMathEmbedStore, quarantine,
    )
    /** Pending-sync markers whose replay already failed, by path, with the marker's mtime then. */
    private val failedLegacySyncs = ConcurrentHashMap<String, Long>()
    /**
     * Damaged page-store files a rebuild already failed for because the legacy copy is damaged too,
     * by path, with their length and mtime then. A failed page is retried after every write;
     * without this each retry would read the whole legacy branch again for nothing. A rebuild that
     * failed otherwise (no space, an I/O error) is not recorded: the next attempt may succeed.
     */
    private val failedRebuilds = ConcurrentHashMap<String, Pair<Long, Long>>()
    /** Damaged page-store files already copied into quarantine, keyed as [failedRebuilds]. */
    private val quarantinedDamage = ConcurrentHashMap<String, Pair<Long, Long>>()
    private val assetGarbageCollector = NoteAssetGarbageCollector(
        fileStore = fileStore,
        scanner = NoteAssetReferenceScanner(
            branchPageContentStore, imageBranchStore, branchPageStore,
            legacySyncPending = { noteId, branchId -> fileStore.branchPageLegacySyncFile(noteId, branchId).exists() },
        ),
    )
    private val appendMutexByNote = mutableMapOf<Long, NoteLock>()
    /**
     * Branches, by note, whose persisted stroke IDs [strokeManager] has been moved past. A branch
     * neither copy of which could be read stays out, so the next reservation reads it again.
     */
    private val strokeIdsReservedForBranches = ConcurrentHashMap<Long, MutableSet<String>>()
    /**
     * Branches, by note, known in this process to hold no math in document coordinates that
     * [placeMathOnPages] would place: found so by the math ID reservation (no widget without a page
     * placement) or by a placement check, or placed since. A save that writes a page widget without a
     * placement takes its branch out again.
     */
    private val mathPlacementSettled = ConcurrentHashMap<Long, MutableSet<String>>()
    private val previewGenerator = previewGeneratorFactory?.invoke(fileStore) ?: NotePreviewGenerator(context, fileStore)
    private val noteFileFreezer = NoteFileFreezer(fileStore)
    /** Open page sessions by note; previews borrow their ready page models. */
    private val liveDocumentSessions = ConcurrentHashMap<Long, MutableSet<PageBackedDocumentSession>>()
    /** Notes whose import staging leftovers this process has already removed. */
    private val stagingLeftoversSwept: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val retainedPageModels = RetainedPageModelPool()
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
        documentLoader = documentLoader,
        branchPageStore = branchPageStore,
        markAssetGcPending = ::markAssetGcPending,
    )
    private val imageImportService = ImageImportService(
        context = context,
        fileStore = fileStore,
        sharedContentStore = sharedContentStore,
        branchStore = branchStore,
        imageBranchStore = imageBranchStore,
        branchPageContentStore = branchPageContentStore,
        quarantine = quarantine,
    )
    private val pdfImportService = PdfImportService(
        context = context,
        fileStore = fileStore,
        pageMetadataStore = pageMetadataStore,
        branchPageContentStore = branchPageContentStore,
        sourceInspector = pdfSourceInspector ?: PdfiumSourceInspector(context),
        quarantine = quarantine,
    )
    private val notePageService = NotePageService(
        sharedContentStore = sharedContentStore,
        pageMetadataStore = pageMetadataStore,
        branchPageContentStore = branchPageContentStore,
        branchContentMutationCoordinator = branchContentMutationCoordinator,
        markAssetGcPending = ::markAssetGcPending,
        allocateImageObjectIds = ::allocateImageObjectIds,
        strokeManager = strokeManager,
    )
    private val mathWorkspaceService = MathWorkspaceService(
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

    private val unsavedStrokes = UnsavedStrokes(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        branchExists = { noteId, branchId -> fileStore.branchDir(noteId, branchId).isDirectory },
        write = ::appendMutations,
    )

    /** Notes with strokes that could not be saved so far; they are kept in memory and retried. */
    val notesWithUnsavedStrokes: StateFlow<Set<Long>> get() = unsavedStrokes.failingNotes

    private fun mutexFor(noteId: Long): NoteLock = synchronized(appendMutexByNote) {
        appendMutexByNote.getOrPut(noteId) { NoteLock(noteId) }
    }

    /**
     * Every holder of a note's lock may write, so releasing it moves the note's write generation.
     * Holders that change no content use [readLocked]: document-session reads (a session re-reads
     * its manifest after a move), the other reads that only decode snapshots, and
     * capturing the note's files. A decode may run a snapshot recovery, which renames or deletes
     * `.new`/`.bak` files: that leaves the generation alone, because a recovery only makes durable
     * the value every read of that file already returns, so nothing a session read changes.
     * One writer uses it too: publishing a preview, which writes only derived files no
     * session reads.
     */
    private class NoteLock(private val noteId: Long) {
        private val mutex = Mutex()
        private val writes = AtomicLong()
        /** Read and changed only while this lock is held. */
        val preview = PreviewLedger()

        val writeGeneration: Long get() = writes.get()

        /**
         * Diagnostics only: whether a holder that took the lock with [withLock] or
         * [withLockWritingIf] holds it now, and how many such holders there have been. With them a read
         * can tell whether it waited only behind other reads, the wait a read/write lock would remove.
         * Kept only while a probe or a profile measurement runs.
         */
        @Volatile var exclusiveHeld = false
        val exclusiveEntries = AtomicLong()

        fun diagnosing(probe: NoteLockObserver?): Boolean = probe != null || CanvasPerformanceMetrics.measurement != null

        suspend inline fun <T> withLock(block: () -> T): T {
            val probe = NoteLockProbe.observer
            val diagnose = diagnosing(probe)
            val requested = if (probe != null) System.nanoTime() else 0L
            return mutex.withLock {
                val acquired = if (probe != null) System.nanoTime() else 0L
                if (diagnose) enterExclusive()
                try {
                    block()
                } finally {
                    traceWrite(writes.incrementAndGet())
                    if (probe != null) reportHold(probe, NoteLockMode.WRITE, requested, acquired)
                    if (diagnose) exclusiveHeld = false
                }
            }
        }

        suspend inline fun <T> readLocked(block: () -> T): T {
            val probe = NoteLockProbe.observer
            val diagnose = diagnosing(probe)
            val requested = if (diagnose) System.nanoTime() else 0L
            val exclusiveBefore = if (diagnose) exclusiveEntries.get() else 0L
            val exclusiveAtRequest = diagnose && exclusiveHeld
            var waited = 0L
            var onlyReads = false
            var held = false
            try {
                return mutex.withLock {
                    val acquired = if (diagnose) System.nanoTime() else 0L
                    held = true
                    waited = acquired - requested
                    // No exclusive holder at the request and none since: all this read waited behind were reads.
                    onlyReads = diagnose && !exclusiveAtRequest && exclusiveEntries.get() == exclusiveBefore
                    try {
                        block()
                    } finally {
                        if (probe != null) reportHold(probe, NoteLockMode.READ, requested, acquired, onlyReads)
                    }
                }
            } finally {
                // After the release, so the log line is not part of the hold. A read cancelled while
                // it waited never held the lock and has no wait to report.
                if (diagnose && held) traceRead(waited, onlyReads)
            }
        }

        /** For a holder that knows whether it wrote; one that throws still counts as a write. */
        suspend inline fun <T> withLockWritingIf(wrote: (T) -> Boolean, block: () -> T): T {
            val probe = NoteLockProbe.observer
            val diagnose = diagnosing(probe)
            val requested = if (probe != null) System.nanoTime() else 0L
            return mutex.withLock {
                val acquired = if (probe != null) System.nanoTime() else 0L
                if (diagnose) enterExclusive()
                try {
                    val result = try {
                        block()
                    } catch (failure: Throwable) {
                        traceWrite(writes.incrementAndGet())
                        if (probe != null) reportHold(probe, NoteLockMode.WRITE, requested, acquired)
                        throw failure
                    }
                    val written = wrote(result)
                    if (written) traceWrite(writes.incrementAndGet())
                    if (probe != null) reportHold(probe, if (written) NoteLockMode.WRITE else NoteLockMode.READ, requested, acquired)
                    result
                } finally {
                    if (diagnose) exclusiveHeld = false
                }
            }
        }

        fun enterExclusive() {
            exclusiveEntries.incrementAndGet()
            exclusiveHeld = true
        }

        /** Called before the mutex is released, so the hold ends a little early. */
        fun reportHold(
            probe: NoteLockObserver,
            mode: NoteLockMode,
            requestedNanos: Long,
            acquiredNanos: Long,
            waitedOnlyBehindReads: Boolean = false,
        ) {
            val released = System.nanoTime()
            probe.onReleased(
                NoteLockHold(
                    noteId, NoteLockProbe.holder(), mode, acquiredNanos - requestedNanos, released - acquiredNanos,
                    waitedOnlyBehindReads,
                ),
            )
        }

        /**
         * Profile measurement only, after the release: every [readLocked] with its wait,
         * and whether it waited only behind other reads. tools/device-test/count_read_on_read_waits.py counts them.
         */
        fun traceRead(waitNanos: Long, onlyReads: Boolean) {
            if (CanvasPerformanceMetrics.measurement == null) return
            // The holder is named from the stack only for a read that waited at least 0.1 ms.
            val holder = if (waitNanos >= 100_000L) NoteLockProbe.holder() else "-"
            android.util.Log.d("NoteLockRead", "noteId=$noteId holder=$holder waitUs=${waitNanos / 1000} onlyReads=$onlyReads")
        }

        /** For a write that cannot take the lock, such as deleting the note's files. */
        fun markWritten() {
            traceWrite(writes.incrementAndGet())
        }

        /** Profile measurement only: which holder moved the generation, on the probe clock. */
        fun traceWrite(generation: Long) {
            if (CanvasPerformanceMetrics.measurement == null) return
            val frames = Throwable().stackTrace.asSequence()
                .filter { it.className.startsWith("com.lavacrafter") && !it.className.contains("NoteLock") }
                .take(6)
                .joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
            android.util.Log.d(
                "NoteLockWrite",
                "noteId=$noteId generation=$generation atNanos=${SystemClock.elapsedRealtimeNanos()} " +
                    "thread=${Thread.currentThread().name} frames=$frames",
            )
        }
    }

    /**
     * Previews are rendered after the note lock is released, so they can finish out of
     * order. Each preview input gets a sequence number when it is taken under the lock; a render
     * older than the last one published is dropped, and only a render whose input was taken after
     * the last stale mark may clear the stale marker.
     */
    private class PreviewLedger {
        var captured = 0L
        /** The first input sequence that includes the last write that marked the preview stale. */
        var staleMark = 0L
        /**
         * Written only under the lock. Also read without it, by renders checking whether a newer
         * input has already been published (then they stop early and return this).
         */
        @Volatile var lastPublished: PublishedPreview? = null
    }

    private class PublishedPreview(val sequence: Long, val result: NotePreviewGenerationResult)

    /** A preview input taken under the note lock; [content] fails only the preview. */
    private class PreviewCapture(
        val noteId: Long,
        val branchId: String,
        val operation: String,
        val sequence: Long,
        /** Builds the input's native ink; called after the lock is released. */
        val content: Result<NotePreviewBuild>,
    )

    /** Creates all required default-branch files only for a genuinely new, empty note directory. */
    private fun initializeEmptyNoteIfNeeded(noteId: Long) {
        if (fileStore.branchesFile(noteId).exists() || fileStore.existingBranchIds(noteId).isNotEmpty()) {
            return
        }
        pageMetadataStore.initializeNote(noteId, NotePageDefaults())
    }

    private suspend fun activeBranchIdForOperation(noteId: Long): String = withContext(Dispatchers.IO) {
        // A plain read unless the note or its branch registry needs writing.
        mutexFor(noteId).readLocked { branchStore.readBranchesWithoutWrite(noteId) }
            ?.let { branches -> branches.firstOrNull { it.isActive }?.branchId ?: DEFAULT_NOTE_BRANCH_ID }
            ?: mutexFor(noteId).withLock {
                initializeEmptyNoteIfNeeded(noteId)
                branchStore.activeBranchId(noteId)
            }
    }

    override suspend fun loadNote(noteId: Long): NoteLoadResult =
        loadNote(noteId, activeBranchIdForOperation(noteId))

    override suspend fun loadNote(noteId: Long, branchId: String): NoteLoadResult =
        unsavedStrokes.startRead(noteId, branchId).use { unsaved ->
            readNote(noteId, branchId).let { it.copy(strokes = it.strokes.withUnsaved(unsaved.changes(), it.pageContents)) }
        }

    private suspend fun readNote(noteId: Long, branchId: String): NoteLoadResult = withContext(Dispatchers.IO) {
        val loadContext = currentCoroutineContext()
        // The lock covers reading; the ink is built after it is released.
        val build: () -> NoteLoadResult = mutexFor(noteId).withLock {
            initializeEmptyNoteIfNeeded(noteId)
            val branches = branchStore.ensureBranches(noteId)
            if (!pageStoreReadyLocked(noteId, branchId)) {
                reservePersistedStrokeIdsLocked(noteId, branches)
                val legacy = documentLoader.loadData(noteId, branchId, branches)
                runCatching { syncPageStoreFromLegacyLocked(noteId, branchId) }
                    .onFailure { failure ->
                        android.util.Log.e(
                            TAG,
                            "Page-store migration failed after legacy load noteId=$noteId branchId=$branchId",
                            failure,
                        )
                    }
                legacy::build
            } else {
                reservePersistedStrokeIdsLocked(noteId, branches)
                try {
                    val aggregate = withPageStoreRecoveryLocked(noteId, branchId) { readAggregateLocked(noteId, branchId, branches) }
                    return@withLock { aggregate.build(loadContext::ensureActive) }
                } catch (failure: StorageCorruptionException) {
                    // Neither copy rebuilt the page store; the legacy files are still a whole copy.
                    android.util.Log.e(TAG, "Page store unreadable; loading legacy noteId=$noteId branchId=$branchId", failure)
                    documentLoader.loadData(noteId, branchId, branches)::build
                }
            }
        }
        build()
    }

    override suspend fun loadPage(noteId: Long, pageIndex: Int): DocumentPageSnapshot =
        loadPage(noteId, activeBranchIdForOperation(noteId), pageIndex)

    override suspend fun loadPage(noteId: Long, branchId: String, pageIndex: Int): DocumentPageSnapshot =
        unsavedStrokes.startRead(noteId, branchId).use { unsaved ->
            readPage(noteId, branchId, pageIndex).withUnsaved(unsaved.changes())
        }

    private suspend fun readPage(noteId: Long, branchId: String, pageIndex: Int): DocumentPageSnapshot = withContext(Dispatchers.IO) {
        val build: () -> DocumentPageSnapshot = mutexFor(noteId).withLock {
            initializeEmptyNoteIfNeeded(noteId)
            val branches = branchStore.ensureBranches(noteId)
            if (preparePageStoreOrLegacyFallbackLocked(noteId, branchId)) {
                reservePersistedStrokeIdsLocked(noteId, branches)
                val data = withPageStoreRecoveryLocked(noteId, branchId) {
                    val manifest = branchPageStore.readManifest(noteId, branchId)
                    val page = manifest.pages.firstOrNull { it.pageIndex == pageIndex }
                        ?: throw IndexOutOfBoundsException("Unknown pageIndex=$pageIndex noteId=$noteId branchId=$branchId")
                    readResolvedPageLocked(noteId, branchId, manifest, page.pageId)
                }
                ({ branchPageStore.buildPage(data) })
            } else {
                readLegacyPageLocked(noteId, branchId, pageIndex, branches)
            }
        }
        build()
    }

    override fun openDocumentSession(noteId: Long, branchId: String): DocumentSession =
        PageBackedDocumentSession(
            noteId = noteId,
            branchId = branchId,
            onClosed = { closed -> liveDocumentSessions[noteId]?.remove(closed) },
            onRetainPageModels = { pages -> retainedPageModels.retain(noteId, branchId, pages) },
            retainedPageStrokes = { pageId -> retainedPageModels.take(noteId, branchId, pageId) },
            writeGeneration = { mutexFor(noteId).writeGeneration },
            readUnsavedStrokes = { unsavedStrokes.startRead(noteId, branchId) },
            manifestLoader = {
                withContext(Dispatchers.IO) {
                    // A first open may initialize or migrate, but only for the manifest it returns.
                    mutexFor(noteId).readLocked {
                        initializeEmptyNoteIfNeeded(noteId)
                        val branches = branchStore.ensureBranches(noteId)
                        if (preparePageStoreOrLegacyFallbackLocked(noteId, branchId, forRead = true)) {
                            reservePersistedStrokeIdsLocked(noteId, branches)
                            withPageStoreRecoveryLocked(noteId, branchId) {
                                branchPageStore.readManifest(noteId, branchId)
                            }.toNoteManifest(noteId, branches)
                        } else {
                            // Only the page list is needed: no ink is built.
                            reservePersistedStrokeIdsLocked(noteId, branches)
                            val legacy = documentLoader.loadData(noteId, branchId, branches)
                            NoteManifest(
                                noteId = noteId,
                                branchId = branchId,
                                revision = 0L,
                                pages = legacy.pageContents,
                                noteBranches = branches,
                                pendingOperationCount = legacy.pendingOperationCount,
                            )
                        }
                    }
                }
            },
            pageLoader = { manifest, pageId -> loadSessionPage(noteId, branchId, manifest, pageId, emptyList()) },
            pageReloader = { manifest, pageId, reusable -> loadSessionPage(noteId, branchId, manifest, pageId, reusable) },
            mathWidgetLoader = { manifest, pageId ->
                withContext(Dispatchers.IO) {
                    mutexFor(noteId).readLocked {
                        if (pageStoreReadyLocked(noteId, branchId, forRead = true)) {
                            // Damage met here is rebuilt as for a page load.
                            withPageStoreRecoveryLocked(noteId, branchId) {
                                val stored = branchPageStore.readManifest(noteId, branchId)
                                require(stored.revision >= manifest.revision) { "Page manifest revision moved backwards" }
                                val page = stored.pages.firstOrNull { it.pageId == pageId }
                                    ?: throw IndexOutOfBoundsException("Unknown pageId=$pageId")
                                sharedContentStore.resolveMathEmbeds(noteId, branchPageStore.readPageMathWidgets(noteId, branchId, stored, pageId))
                                    .filter { it.isRenderableOnMainNote() && it.matchesCanvasNotePage(page.pageIndex) }
                            }
                        } else {
                            val pageIndex = manifest.pages.firstOrNull { it.pageId == pageId }?.pageIndex
                                ?: throw IndexOutOfBoundsException("Unknown legacy pageId=$pageId")
                            mathWorkspaceService.loadMathWidgets(noteId, branchId)
                                .filter { it.isRenderableOnMainNote() && it.matchesCanvasNotePage(pageIndex) }
                        }
                    }
                }
            },
        ).also { session -> liveDocumentSessions.getOrPut(noteId) { ConcurrentHashMap.newKeySet() }.add(session) }

    override suspend fun saveMathWidgets(noteId: Long, widgets: List<MathWidget>): NotePreviewGenerationResult =
        saveMathWidgets(noteId, activeBranchIdForOperation(noteId), widgets)

    override suspend fun saveMathWidgets(noteId: Long, branchId: String, widgets: List<MathWidget>): NotePreviewGenerationResult = withContext(Dispatchers.IO) {
        val capture = mutexFor(noteId).withLock {
            // The whole branch: every page's math is read, and only pages whose math changes are written.
            val previewContent = withPageContentMutationLocked(
                noteId, branchId,
                read = { content -> content.pages.associate { it.pageId to content.math(it.pageId) } },
            ) { content, before ->
                saveMathPagesLocked(noteId, branchId, content.pages, before, widgets)
            }
            android.util.Log.d(TAG, "saveMathWidgets noteId=$noteId branchId=$branchId incoming=${widgets.size}")
            capturePreviewLocked(noteId, branchId, "full math save", previewContent)
        }
        renderAndPublishPreview(capture)
    }

    override suspend fun saveMathWidgetsForPages(
        noteId: Long,
        branchId: String,
        pageIds: Set<Long>,
        widgets: List<MathWidget>,
    ): NotePreviewGenerationResult = withContext(Dispatchers.IO) {
        if (pageIds.isEmpty()) return@withContext NotePreviewGenerationResult.Empty
        val capture = mutexFor(noteId).withLock {
            val previewContent = withPageContentMutationLocked(
                noteId, branchId,
                // Pages the list no longer has are left alone: their math went with them.
                read = { content -> content.pages.filter { it.pageId in pageIds }.associate { it.pageId to content.math(it.pageId) } },
            ) { content, before ->
                // The canvas has only a subset of the note in memory: only widgets of these pages are taken.
                saveMathPagesLocked(noteId, branchId, content.pages, before, widgets, withWorkspace = true)
            }
            capturePreviewLocked(noteId, branchId, "materialized math pages save", previewContent)
        }
        renderAndPublishPreview(capture)
    }

    override suspend fun placeMathOnPages(noteId: Long, branchId: String, pageGapPx: Float): Boolean = withContext(Dispatchers.IO) {
        // Most notes have nothing to place: find out with a plain read first. A page list that needs
        // writing (a new note) is left to the load that writes it: math in it is placed on a later open.
        // A branch already settled in this process (see mathPlacementSettled) is not read at all.
        if (mathPlacementSettledFor(noteId).contains(branchId)) return@withContext false
        val needsPlacing = mutexFor(noteId).readLocked {
            val needs = if (pageStoreReadyLocked(noteId, branchId, forRead = true)) {
                withPageStoreRecoveryLocked(noteId, branchId) {
                    val manifest = branchPageStore.readManifest(noteId, branchId)
                    val widgets = manifest.pages.flatMap { page -> branchPageStore.readPageMathWidgets(noteId, branchId, manifest, page.pageId) }
                    mathPlacedOnPagesIfSavedInDocumentCoordinates(widgets, manifest.pages, pageGapPx) != null
                }
            } else {
                branchPageContentStore.loadPageContentsWithoutWrite(noteId, branchId)?.let { pages ->
                    mathPlacedOnPagesIfSavedInDocumentCoordinates(documentLoader.loadResolvedMathWidgets(noteId, branchId, pages), pages, pageGapPx) != null
                }
            }
            // Under the same lock as the read: a save after it that writes math without a
            // placement takes the branch out again, which must not be undone here.
            if (needs == false) mathPlacementSettledFor(noteId) += branchId
            needs
        }
        if (needsPlacing != true) return@withContext false
        mutexFor(noteId).withLock {
            // Read again under the write lock, in one step with the write: a page operation in between
            // would move the pages the old coordinates belong to.
            withPageContentMutationLocked(
                noteId, branchId,
                read = { content -> content.pages.associate { it.pageId to content.math(it.pageId) } },
            ) { content, before ->
                val placed = mathPlacedOnPagesIfSavedInDocumentCoordinates(before.values.flatten(), content.pages, pageGapPx)
                if (placed == null) {
                    mathPlacementSettledFor(noteId) += branchId
                    return@withPageContentMutationLocked PageContentChange(false)
                }
                val change = saveMathPagesLocked(noteId, branchId, content.pages, before, placed, withWorkspace = true)
                android.util.Log.i(TAG, "Placed older math on its pages noteId=$noteId branchId=$branchId")
                // What could not be placed now cannot be placed on a later open either.
                mathPlacementSettledFor(noteId) += branchId
                PageContentChange(true, math = change.math)
            }
        }
    }

    private fun mathPlacementSettledFor(noteId: Long): MutableSet<String> =
        mathPlacementSettled.getOrPut(noteId) { ConcurrentHashMap.newKeySet() }

    /**
     * Saves [widgets] as the math of [before]'s pages, each a page of [pages]: page identities
     * from [pages], embeds resolved against the note's workspace, which is written too, as the
     * legacy save has always written them. [withWorkspace]: [widgets] holds only page widgets, so
     * the workspace's are added for resolving (and written back as they were). Widgets on other
     * pages are not taken. The legacy branch file gets every one of [before]'s pages; the page
     * store gets those whose math changes. The preview is read after both writes ([previewAfterWriteLocked]).
     */
    private fun saveMathPagesLocked(
        noteId: Long,
        branchId: String,
        pages: List<PageContentData>,
        before: Map<Long, List<MathWidget>>,
        widgets: List<MathWidget>,
        withWorkspace: Boolean = false,
    ): PageContentChange<NotePreviewInputReader> = sharedContentStore.mathTransaction(noteId) {
        // A canvas's copy of the workspace must not replace it: only page widgets are taken from it.
        val source = if (withWorkspace) sharedContentStore.readMathWorkspaceWidgets(noteId) + widgets.filter(MathWidget::isRenderableOnMainNote) else widgets
        val after = branchContentMutationCoordinator.mathByPage(pages, mathWorkspaceService.resolveAndWriteWorkspace(noteId, pages, source))
        val byPage = before.keys.associateWith { pageId -> after[pageId].orEmpty() }
        // Math in document coordinates written now is placed on the next open.
        if (byPage.values.any { widgets -> widgets.any { it.pagePlacement == null } }) mathPlacementSettledFor(noteId) -= branchId
        branchContentMutationCoordinator.writeLegacyMathPages(noteId, branchId, pages, byPage)
        val changed = byPage.filter { (pageId, math) -> math.map(MathWidget::toSnapshot) != before[pageId].orEmpty().map(MathWidget::toSnapshot) }
        PageContentChange({ previewAfterWriteLocked(noteId, branchId) }, math = changed)
    }

    override suspend fun loadMathWidgets(noteId: Long): List<MathWidget> =
        loadMathWidgets(noteId, activeBranchIdForOperation(noteId))

    override suspend fun loadMathWidgets(noteId: Long, branchId: String): List<MathWidget> = withContext(Dispatchers.IO) {
        // A plain read unless the page list needs writing first. Every page's math, resolved.
        mutexFor(noteId).readLocked {
            if (pageStoreReadyLocked(noteId, branchId, forRead = true)) {
                withPageStoreRecoveryLocked(noteId, branchId) {
                    val manifest = branchPageStore.readManifest(noteId, branchId)
                    sharedContentStore.resolveMathEmbeds(
                        noteId,
                        manifest.pages.flatMap { page -> branchPageStore.readPageMathWidgets(noteId, branchId, manifest, page.pageId) },
                    )
                }
            } else {
                branchPageContentStore.loadPageContentsWithoutWrite(noteId, branchId)
                    ?.let { pages -> documentLoader.loadResolvedMathWidgets(noteId, branchId, pages) }
            }
        } ?: mutexFor(noteId).withLock {
            mathWorkspaceService.loadMathWidgets(noteId, branchId)
        }
    }

    // The math workspace reads below write nothing (a missing default workspace is only
    // filled in memory), so they leave the write generation alone.
    override suspend fun loadMathWorkspaces(noteId: Long): List<MathWorkspaceData> = withContext(Dispatchers.IO) {
        mutexFor(noteId).readLocked { mathWorkspaceService.loadMathWorkspaces(noteId) }
    }

    override suspend fun loadMathWorkspacePages(noteId: Long, workspaceId: Long): List<MathWorkspacePageData> = withContext(Dispatchers.IO) {
        mutexFor(noteId).readLocked { mathWorkspaceService.loadMathWorkspacePages(noteId, workspaceId) }
    }

    override suspend fun ensureDefaultMathWorkspacePage(noteId: Long): MathWorkspacePageData = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock { mathWorkspaceService.ensureDefaultMathWorkspacePage(noteId) }
    }

    override suspend fun createMathWorkspace(noteId: Long, name: String): MathWorkspaceData = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock { mathWorkspaceService.createMathWorkspace(noteId, name) }
    }

    override suspend fun saveMathPageCoordinates(noteId: Long, workspaceId: Long, workspacePageId: Long,
        coordinates: com.lavacrafter.notes.math.MathCoordinateSettings?): MathWorkspacePageData = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock { mathWorkspaceService.saveMathPageCoordinates(noteId, workspaceId, workspacePageId, coordinates) }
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
        mutexFor(noteId).readLocked { mathWorkspaceService.loadMathWorkspaceWidgets(noteId, workspaceId, workspacePageId) }
    }

    override suspend fun saveMathWorkspaceWidgets(
        noteId: Long,
        workspaceId: Long,
        workspacePageId: Long,
        widgets: List<MathWidget>,
    ): NotePreviewGenerationResult = withContext(Dispatchers.IO) {
        val capture = mutexFor(noteId).withLock {
            val activeBranchId = branchStore.activeBranchId(noteId)
            mathWorkspaceService.saveMathWorkspaceContent(noteId, workspaceId, workspacePageId, widgets)
            capturePreviewLocked(noteId, activeBranchId, "math workspace save") { previewAfterWriteLocked(noteId, activeBranchId) }
        }
        renderAndPublishPreview(capture)
    }

    override suspend fun saveMathWorkspaceContent(
        noteId: Long,
        workspaceId: Long,
        workspacePageId: Long,
        widgets: List<MathWidget>,
    ) = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            // The preview follows separately and can be retired with the note; say so before the write.
            // Viewport-only saves keep the widgets and get no preview refresh, so they must not mark it.
            mathWorkspaceService.saveMathWorkspaceContent(noteId, workspaceId, workspacePageId, widgets) { widgetsChanged ->
                if (widgetsChanged) markPreviewStaleLocked(noteId)
            }
        }
    }

    override suspend fun deleteMathWorkspace(
        noteId: Long,
        workspaceId: Long,
        confirmReferencedEmbeds: Boolean,
    ): MathWorkspaceDeleteResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            deleteMathReferencesLocked(noteId, confirmReferencedEmbeds, { it.workspaceId == workspaceId }) {
                sharedContentStore.deleteMathWorkspaceSource(noteId, workspaceId)
            }
        }
    }

    override suspend fun deleteMathWorkspacePage(
        noteId: Long,
        workspaceId: Long,
        workspacePageId: Long,
        confirmReferencedEmbeds: Boolean,
    ): MathWorkspaceDeleteResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            deleteMathReferencesLocked(noteId, confirmReferencedEmbeds, { it.workspaceId == workspaceId && it.workspacePageId == workspacePageId }) {
                sharedContentStore.deleteMathWorkspacePageSource(noteId, workspaceId, workspacePageId)
            }
        }
    }

    /**
     * Deletes the math of every branch that [references] a workspace source, then the source with
     * [deleteSource]. Each branch's math is read from its page store when it is ready (every page's),
     * else from its legacy file. Counting writes nothing of its own (a pending replay it meets still
     * runs), so a delete that needs confirmation leaves the content as it was. Each branch is then changed on its own, as [withPageContentMutationLocked]
     * does: its legacy file loses every reference, its page store the pages that had one.
     */
    private suspend fun deleteMathReferencesLocked(
        noteId: Long,
        confirmed: Boolean,
        references: (MathWidget) -> Boolean,
        deleteSource: () -> Unit,
    ): MathWorkspaceDeleteResult {
        val branches = branchStore.ensureBranches(noteId).map(NoteBranchMeta::branchId)
        val referenceCount = branches.sumOf { branchId -> branchMathLocked(noteId, branchId).count(references) }
        if (referenceCount > 0 && !confirmed) {
            return MathWorkspaceDeleteResult(false, referenceCount, requiresConfirmation = true)
        }
        branches.forEach { branchId ->
            withPageContentMutationLocked(
                noteId, branchId,
                read = { content -> content.pages.associate { it.pageId to content.math(it.pageId) } },
            ) { content, before ->
                val after = before.mapValues { (_, math) -> math.filterNot(references) }
                branchContentMutationCoordinator.writeLegacyMathPages(noteId, branchId, content.pages, after, keep = { !references(it) })
                PageContentChange(Unit, math = after.filter { (pageId, math) -> math.size != before.getValue(pageId).size })
            }
        }
        deleteSource()
        return MathWorkspaceDeleteResult(true, referenceCount)
    }

    /** [branchId]'s math on its pages: the page store's when it is ready, else the legacy file's. */
    private fun branchMathLocked(noteId: Long, branchId: String): List<MathWidget> =
        if (pageStoreReadyLocked(noteId, branchId)) {
            withPageStoreRecoveryLocked(noteId, branchId) {
                val manifest = branchPageStore.readManifest(noteId, branchId)
                manifest.pages.flatMap { page -> branchPageStore.readPageMathWidgets(noteId, branchId, manifest, page.pageId) }
            }
        } else {
            branchMathEmbedStore.readWidgets(noteId, branchId)
        }

    override fun noteContentFileStore(): NoteContentFileStore = fileStore

    override suspend fun loadPageContents(noteId: Long): List<PageContentData> =
        loadPageContents(noteId, activeBranchIdForOperation(noteId))

    override suspend fun loadPageContents(noteId: Long, branchId: String): List<PageContentData> = withContext(Dispatchers.IO) {
        // A plain read unless the note is new or its page list needs writing: the page store's list
        // when reading it takes no write, as page operations start from it, else the legacy one.
        mutexFor(noteId).readLocked {
            pageStorePagesWithoutWriteLocked(noteId, branchId)?.map(PageContentData::withLegacyCornellAsBlank)
                ?: branchPageContentStore.loadPageContentsWithoutWrite(noteId, branchId)
        }
            ?: mutexFor(noteId).withLock {
                initializeEmptyNoteIfNeeded(noteId)
                notePageService.loadPageContents(noteId, branchId)
            }
    }

    override suspend fun savePageContents(noteId: Long, pageContents: List<PageContentData>) =
        savePageContents(noteId, activeBranchIdForOperation(noteId), pageContents)

    override suspend fun savePageContents(noteId: Long, branchId: String, pageContents: List<PageContentData>) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                withPageListMutationLocked(
                    noteId,
                    branchId,
                    // The list is replaced, so an unreadable one is overwritten rather than reported.
                    legacyPages = { loadPageContentsForReplaceLocked(noteId, branchId) },
                ) { pages ->
                    notePageService.savePageContents(
                        noteId, branchId, pages, pageContents,
                        quarantineDropped = branchPageStore.isActive(noteId, branchId),
                    )
                }
            }
        }
    }

    override suspend fun loadPageDefaults(noteId: Long): NotePageDefaults = withContext(Dispatchers.IO) {
        mutexFor(noteId).readLocked { notePageService.loadPageDefaults(noteId) }
    }

    override suspend fun updatePageDefaults(noteId: Long, defaults: NotePageDefaults) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock { notePageService.updatePageDefaults(noteId, defaults) }
        }
    }

    override suspend fun addStandardPage(noteId: Long, insertAtPageIndex: Int?): PageOperationResult =
        addStandardPage(noteId, activeBranchIdForOperation(noteId), insertAtPageIndex)

    override suspend fun addStandardPage(noteId: Long, branchId: String, insertAtPageIndex: Int?): PageOperationResult = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            withPageListMutationLocked(noteId, branchId) { pages ->
                notePageService.addStandardPage(noteId, branchId, pages, insertAtPageIndex)
            }
        }
    }

    override suspend fun movePage(noteId: Long, pageId: Long, targetPageIndex: Int): PageOperationResult? =
        movePage(noteId, activeBranchIdForOperation(noteId), pageId, targetPageIndex)

    override suspend fun movePage(noteId: Long, branchId: String, pageId: Long, targetPageIndex: Int): PageOperationResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            withPageListMutationLocked(noteId, branchId) { pages ->
                notePageService.movePage(noteId, branchId, pages, pageId, targetPageIndex)
            }
        }
    }

    override suspend fun deletePage(noteId: Long, pageId: Long): PageOperationResult? =
        deletePage(noteId, activeBranchIdForOperation(noteId), pageId)

    override suspend fun deletePage(noteId: Long, branchId: String, pageId: Long): PageOperationResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            withPageListMutationLocked(noteId, branchId) { pages ->
                notePageService.deletePage(noteId, branchId, pages, pageId)
            }
        }
    }

    override suspend fun copyPage(noteId: Long, pageId: Long, insertAtPageIndex: Int?): PageOperationResult? =
        copyPage(noteId, activeBranchIdForOperation(noteId), pageId, insertAtPageIndex)

    override suspend fun copyPage(noteId: Long, branchId: String, pageId: Long, insertAtPageIndex: Int?): PageOperationResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            // Before the pending-sync marker: it suspends, and a cancellation after the marker
            // would leave the marker set. The copy below does not suspend.
            val branches = branchStore.ensureBranches(noteId)
            copyPageLocked(noteId, branchId, branches, pageId, insertAtPageIndex)
        }
    }

    /**
     * A page copy, computed from the page store, as [withPageContentMutationLocked] computes image
     * and math changes: the page list and the source page's content come from it when it is ready,
     * else from the legacy files. Stroke and math IDs come from the counters that opening the note
     * moves past every branch's content ([reservePersistedStrokeIdsLocked]); stroke and image IDs
     * also start past the branch's legacy files, which are read anyway. A copy the page store would
     * refuse fails before anything is written. The legacy files get the copy added, then the page
     * store takes the same copy. The marker brackets both writes: any exception leaves it, so the
     * next open rebuilds from the legacy files.
     */
    private fun copyPageLocked(
        noteId: Long,
        branchId: String,
        branches: List<NoteBranchMeta>,
        pageId: Long,
        insertAtPageIndex: Int?,
    ): PageOperationResult? {
        val ready = pageStoreReadyLocked(noteId, branchId)
        // After the replay above: a branch reserved here sees the batch it published.
        reservePersistedStrokeIdsLocked(noteId, branches)
        val (reader, source) = if (ready) {
            // Rerun after a rebuild, which publishes a new generation: the manifest is read in here.
            withPageStoreRecoveryLocked(noteId, branchId) {
                val manifest = branchPageStore.readManifest(noteId, branchId)
                pageMetadataStore.ensureNextPageIdAtLeast(noteId, (manifest.pages.maxOfOrNull { it.pageId } ?: 0L) + 1L)
                PageContentReader(noteId, branchId, manifest.pages.map(PageContentData::withLegacyCornellAsBlank), manifest)
                    .let { it to it.content(pageId) }
            }
        } else {
            PageContentReader(noteId, branchId, branchPageContentStore.loadPageContents(noteId, branchId), null)
                .let { it to it.content(pageId) }
        }
        if (source == null) return null
        val stored = reader.manifest
        val legacy = branchContentMutationCoordinator.readLegacyContent(noteId, branchId)
        // The reservation above read the page store's stroke index, which lacks legacy strokes on
        // no page; a copy must not take one of their IDs.
        strokeManager.ensureNextIdAtLeast(maxOf(legacy.strokes.maxOfOrNull { it.id } ?: 0, source.strokes.maxOfOrNull { it.id } ?: 0) + 1)
        // As for an image import: the counter may have fallen behind an ID the branch holds.
        val imageIdFloor = maxOf(legacy.images.maxOfOrNull { it.id } ?: 0L, source.images.maxOfOrNull { it.id } ?: 0L) + 1L
        val copy = notePageService.copyPage(noteId, reader.pages, pageId, insertAtPageIndex, source, imageIdFloor)
        if (stored != null) {
            // Before anything is written: a copy the page store refuses must not reach the legacy files.
            branchPageStore.checkPageCopy(
                noteId, branchId, copy.result.pageContents, pageId, copy.result.affectedPageId,
                copy.strokes, copy.images, copy.math, stored,
            )
            writeDurableMarker(fileStore.branchPageLegacySyncFile(noteId, branchId))
        }
        val written = branchContentMutationCoordinator.writeCopiedPage(noteId, branchId, reader.pages, legacy, copy)
        if (stored != null) {
            mirrorOrRebuildLocked(noteId, branchId) {
                branchPageStore.copyPage(
                    noteId, branchId, written,
                    sourcePageId = pageId,
                    targetPageId = copy.result.affectedPageId,
                    strokes = copy.strokes,
                    images = copy.images,
                    math = copy.math,
                    manifest = stored,
                )
            }
            clearPendingPageSyncLocked(noteId, branchId)
        }
        return copy.result
    }

    /** Not called by the app (the canvas saves by page); reads every page's images. */
    override suspend fun saveImageObjects(noteId: Long, branchId: String, imageObjects: List<ImageObjectData>) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                raiseImageCounterPastLocked(noteId, imageObjects)
                withPageContentMutationLocked(
                    noteId, branchId,
                    // Without a page store the legacy file is read below, where an unreadable one is allowed.
                    read = { content -> content.manifest?.let { content.pages.associate { it.pageId to content.images(it.pageId) } } },
                ) { content, stored ->
                    // Every page is replaced, so an unreadable or missing legacy file is overwritten, as
                    // before the page store; the assets it named are unknown, so the asset GC is marked pending.
                    val legacy = try {
                        branchContentMutationCoordinator.readLegacyImages(noteId, branchId)
                    } catch (failure: IOException) {
                        android.util.Log.w(TAG, "Replacing unreadable images noteId=$noteId branchId=$branchId", failure)
                        markAssetGcPending(noteId)
                        null
                    }
                    val before = stored ?: branchContentMutationCoordinator.imagesByPage(content.pages, legacy.orEmpty()).let { byPage ->
                        content.pages.associate { it.pageId to byPage[it.pageId].orEmpty() }
                    }
                    val after = branchContentMutationCoordinator.imagesByPage(content.pages, imageObjects)
                    writeImagePagesLocked(
                        noteId, branchId, content.pages, before, before.mapValues { (pageId, _) -> after[pageId].orEmpty() },
                        legacy = legacy.orEmpty(),
                    )
                }
            }
        }
    }

    override suspend fun saveImageObjectsForPages(
        noteId: Long,
        branchId: String,
        pageIds: Set<Long>,
        imageObjects: List<ImageObjectData>,
    ) {
        if (pageIds.isEmpty()) return
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                raiseImageCounterPastLocked(noteId, imageObjects)
                withPageContentMutationLocked(
                    noteId, branchId,
                    // Pages the list no longer has are left alone: their images went with them.
                    read = { content -> content.pages.filter { it.pageId in pageIds }.associate { it.pageId to content.images(it.pageId) } },
                ) { content, before ->
                    val after = branchContentMutationCoordinator.imagesByPage(content.pages, imageObjects)
                    writeImagePagesLocked(noteId, branchId, content.pages, before, before.mapValues { (pageId, _) -> after[pageId].orEmpty() })
                }
            }
        }
    }

    /**
     * Writes [after], the new images of [before]'s pages, to the legacy files, and the pages whose
     * images change to the page store. An asset path that leaves those pages can free a file.
     * [legacy] is the legacy file's content when the caller has it (see [BranchContentMutationCoordinator.writeLegacyImagePages]).
     */
    private fun writeImagePagesLocked(
        noteId: Long,
        branchId: String,
        pages: List<PageContentData>,
        before: Map<Long, List<ImageObjectData>>,
        after: Map<Long, List<ImageObjectData>>,
        legacy: List<ImageObjectData>? = null,
    ): PageContentChange<Unit> {
        if (after.isEmpty()) return PageContentChange(Unit)
        // Moving, resizing or cropping keeps every source path; only a path that disappears can free an asset.
        if (assetPathsDropped(before.values.flatten().map { it.sourcePath }, after.values.flatten().map { it.sourcePath })) {
            markAssetGcPending(noteId)
        }
        branchContentMutationCoordinator.writeLegacyImagePages(
            noteId, branchId, pages, after, current = legacy ?: branchContentMutationCoordinator.readLegacyImages(noteId, branchId),
        )
        return PageContentChange(Unit, images = after.filter { (pageId, images) -> images != before[pageId] })
    }

    override suspend fun loadNoteBranches(noteId: Long): List<NoteBranchMeta> {
        val observation = if (ProfileCanvasAutomationBridge.enabled) ProfileCanvasAutomationBridge.beginBranchLoad(noteId) else 0L
        var failed = true
        try {
            return withContext(Dispatchers.IO) {
                if (ProfileCanvasAutomationBridge.enabled) ProfileCanvasAutomationBridge.branchLoadStage(observation, "waiting-note-lock")
                // A plain read unless the branch registry needs writing.
                (
                    mutexFor(noteId).readLocked {
                        if (ProfileCanvasAutomationBridge.enabled) ProfileCanvasAutomationBridge.branchLoadStage(observation, "reading-branch-index")
                        branchStore.readBranchesWithoutWrite(noteId)
                    } ?: mutexFor(noteId).withLock { noteBranchService.list(noteId) }
                ).also { failed = false }
            }
        } finally {
            if (ProfileCanvasAutomationBridge.enabled) ProfileCanvasAutomationBridge.finishBranchLoad(observation, failed)
        }
    }

    override suspend fun loadNoteBranchContent(noteId: Long, branchId: String): NoteBranchContent =
        unsavedStrokes.startRead(noteId, branchId).use { unsaved ->
            val read = readNoteBranchContent(noteId, branchId)
            // A branch that does not exist is answered with the active one.
            if (read.branchId != branchId) read
            else read.copy(strokes = read.strokes.withUnsaved(unsaved.changes(), read.pageContents))
        }

    private suspend fun readNoteBranchContent(noteId: Long, branchId: String): NoteBranchContent = withContext(Dispatchers.IO) {
        val loadContext = currentCoroutineContext()
        // The lock covers reading; the ink is built after it is released.
        val build: () -> NoteBranchContent = mutexFor(noteId).withLock {
            val branches = branchStore.ensureBranches(noteId)
            if (pageStoreReadyLocked(noteId, branchId)) {
                reservePersistedStrokeIdsLocked(noteId, branches)
                val read: () -> NoteLoadResult = try {
                    val aggregate = withPageStoreRecoveryLocked(noteId, branchId) { readAggregateLocked(noteId, branchId, branches) }
                    ({ aggregate.build(loadContext::ensureActive) })
                } catch (failure: StorageCorruptionException) {
                    // As loadNote: the legacy files are still a whole copy.
                    android.util.Log.e(TAG, "Page store unreadable; loading legacy branch noteId=$noteId branchId=$branchId", failure)
                    documentLoader.loadData(noteId, branchId, branches)::build
                }
                ({
                    val loaded = read()
                    NoteBranchContent(
                        branchId = branchId,
                        pageContents = loaded.pageContents,
                        strokes = loaded.strokes,
                        mathWidgets = loaded.mathWidgets,
                        imageObjects = loaded.imageObjects,
                        pendingOperationCount = loaded.pendingOperationCount,
                    )
                })
            } else {
                reservePersistedStrokeIdsLocked(noteId, branches)
                noteBranchService.loadContentData(noteId, branchId)
            }
        }
        build()
    }

    override suspend fun createNoteBranch(noteId: Long, displayName: String): NoteBranchMeta = withContext(Dispatchers.IO) {
        // The copy takes the branch's files as they are: strokes still waiting to be saved first, as for a note copy.
        unsavedStrokes.retry(noteId)
        mutexFor(noteId).withLock {
            pageStoreReadyLocked(noteId, branchStore.activeBranchId(noteId))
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
        // As createNoteBranch.
        unsavedStrokes.retry(noteId)
        mutexFor(noteId).withLock {
            val branches = branchStore.ensureBranches(noteId)
            val sourceId = sourceBranchId.takeIf { id -> branches.any { it.branchId == id } }
                ?: branchStore.activeBranchId(noteId)
            pageStoreReadyLocked(noteId, sourceId)
            noteBranchService.duplicate(noteId, sourceBranchId, displayName)
        }
    }

    override suspend fun deleteNoteBranch(noteId: Long, branchId: String): List<NoteBranchMeta> = withContext(Dispatchers.IO) {
        retainedPageModels.forget(noteId, branchId)
        // A retry waiting for the note lock would write the branch back after it is gone.
        unsavedStrokes.withoutWriting(noteId) {
            mutexFor(noteId).withLock {
                noteBranchService.delete(noteId, branchId).also { remaining ->
                    branchPageStore.delete(noteId, branchId)
                    if (remaining.none { it.branchId == branchId }) unsavedStrokes.drop(noteId, branchId)
                }
            }
        }
    }

    override suspend fun setActiveNoteBranch(noteId: Long, branchId: String): List<NoteBranchMeta> = withContext(Dispatchers.IO) {
        // Panes call this on every interaction start; re-selecting the active branch writes nothing.
        mutexFor(noteId).withLockWritingIf({ (before, after) -> before != after }) {
            branchStore.ensureBranches(noteId) to noteBranchService.setActive(noteId, branchId)
        }.second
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
        placement: ImageObjectData?,
    ): ImageImportResult? = withContext(Dispatchers.IO) {
        if (!ImageImportService.isValidPageSize(pageWidthPx, pageHeightPx)) return@withContext null
        // The copy or the WebP encoding runs without the note lock.
        val staged = imageImportService.stage(noteId, sourceUri, assetPolicy) ?: return@withContext null
        commitStagedImportLocked(noteId, staged) {
            // Before the pending-sync marker: it suspends, and a cancellation after the marker
            // would leave the marker set. The commit below does not suspend.
            branchStore.ensureBranches(noteId)
            // The page and its images come from the page store; only that page is written.
            withPageContentMutationLocked(
                noteId, branchId,
                read = { content -> content.page(pageId, pageIndex)?.let { page -> page to content.images(page.pageId) } },
            ) { content, target ->
                if (target == null) {
                    android.util.Log.w(TAG, "image import target page gone noteId=$noteId branchId=$branchId pageId=$pageId pageIndex=$pageIndex")
                    return@withPageContentMutationLocked PageContentChange(null)
                }
                val (page, pageImages) = target
                // The whole legacy file is read anyway, to keep the other pages' images; its largest ID
                // is the floor, so a counter that fell behind (a lost rename, a crash in an older
                // version) cannot hand out an ID another page of the branch already has.
                val legacyImages = branchContentMutationCoordinator.readLegacyImages(noteId, branchId)
                val floor = maxOf(legacyImages.maxOfOrNull { it.id } ?: 0L, pageImages.maxOfOrNull { it.id } ?: 0L) + 1L
                val imageId = allocateImageObjectIds(noteId, 1, floor).single()
                val (result, after) = imageImportService.commitLocked(
                    staged = staged,
                    branchId = branchId,
                    page = page,
                    pageImages = pageImages,
                    imageId = imageId,
                    pageWidthPx = pageWidthPx,
                    pageHeightPx = pageHeightPx,
                    centerXOnPage = centerXOnPage,
                    centerYOnPage = centerYOnPage,
                    placement = placement,
                ) { images ->
                    branchContentMutationCoordinator.writeLegacyImagePages(noteId, branchId, content.pages, mapOf(page.pageId to images), current = legacyImages)
                }
                PageContentChange(result, images = mapOf(page.pageId to after))
            }
        }
    }

    override suspend fun importPdf(noteId: Long, sourceUri: Uri, insertAtPageIndex: Int?): PdfImportResult? =
        importPdf(noteId, activeBranchIdForOperation(noteId), sourceUri, insertAtPageIndex)

    override suspend fun importPdf(noteId: Long, branchId: String, sourceUri: Uri, insertAtPageIndex: Int?): PdfImportResult? {
        val anchor = insertAtPageIndex?.let { index -> pageInsertionAnchor(noteId, branchId, index) }
        return importPdfStaged(noteId, branchId, stage = { pdfImportService.stage(noteId, sourceUri) }, canCommit = { true }) { staged, pages ->
            pdfImportService.commitLocked(staged, branchId, pages, insertAtPageIndex, insertionAnchor = anchor)
        }
    }

    override suspend fun stagePdfImportPreview(sourceUri: Uri): PdfImportPreview? = withContext(Dispatchers.IO) {
        pdfImportService.stagePreview(sourceUri, queryDisplayName(context, sourceUri))
    }

    override suspend fun importPdfPages(
        noteId: Long,
        branchId: String,
        preview: PdfImportPreview,
        insertAtPageIndex: Int?,
        sourcePageIndexes: List<Int>,
    ): PdfImportResult? = preview.use {
        val anchor = insertAtPageIndex?.let { index -> pageInsertionAnchor(noteId, branchId, index) }
        importPdfStaged(noteId, branchId, stage = { pdfImportService.adopt(preview, noteId) }, canCommit = { true }) { staged, pages ->
            pdfImportService.commitLocked(staged, branchId, pages, insertAtPageIndex, sourcePageIndexes, insertionAnchor = anchor)
        }
    }

    /**
     * The pages around [index] as the caller saw them, read before staging, from the list the
     * commit starts from (see [currentManifestLocked]). A plain read: no counter, conversion or repair
     * write. Null, so the commit uses [index], when the list is unreadable.
     */
    private suspend fun pageInsertionAnchor(noteId: Long, branchId: String, index: Int): PageInsertionAnchor? =
        withContext(Dispatchers.IO) {
            mutexFor(noteId).readLocked {
                try {
                    val pages = pageStorePagesWithoutWriteLocked(noteId, branchId)
                        ?: branchPageContentStore.readPageContents(noteId, branchId)
                    PageInsertionAnchor.at(pages, index)
                } catch (failure: IOException) {
                    android.util.Log.w(TAG, "No insertion anchor noteId=$noteId branchId=$branchId", failure)
                    null
                }
            }
        }

    /**
     * The page store's list for a plain read ([pageInsertionAnchor], [loadPageContents]), or null to
     * read the legacy list: when there
     * is no page store, when the next write would rebuild it from the legacy files (a pending marker
     * or a torn commit), when it is still in the older format or mid-conversion, or when it is
     * unreadable.
     */
    private fun pageStorePagesWithoutWriteLocked(noteId: Long, branchId: String): List<PageContentData>? {
        if (!branchPageStore.isActive(noteId, branchId)) return null
        if (fileStore.branchPageLegacySyncFile(noteId, branchId).exists() || branchPageStore.hasTornCommit(noteId, branchId)) return null
        return try {
            branchPageStore.readPagesWithoutWrite(noteId, branchId)
        } catch (failure: IOException) {
            android.util.Log.w(TAG, "Reading the legacy list noteId=$noteId branchId=$branchId", failure)
            null
        }
    }

    override suspend fun importPdfReplacingPage(noteId: Long, branchId: String, sourceUri: Uri, replacePageId: Long): PdfImportResult? =
        // One page-list write. The replaced page holds nothing, so the legacy strokes, images and
        // math are not rewritten and no asset loses a reference (no GC mark); the page store drops
        // the page as it drops any page leaving the list.
        importPdfStaged(
            noteId, branchId,
            stage = { pdfImportService.stage(noteId, sourceUri) },
            canCommit = { pageReplaceableLocked(noteId, branchId, replacePageId) },
        ) { staged, pages ->
            pdfImportService.commitLocked(staged, branchId, pages, insertAtPageIndex = null, replacePageId = replacePageId)
        }

    override suspend fun importPdfPagesReplacingPage(
        noteId: Long,
        branchId: String,
        preview: PdfImportPreview,
        replacePageId: Long,
        sourcePageIndexes: List<Int>,
    ): PdfImportResult? = preview.use {
        importPdfStaged(
            noteId, branchId,
            stage = { pdfImportService.adopt(preview, noteId) },
            canCommit = { pageReplaceableLocked(noteId, branchId, replacePageId) },
        ) { staged, pages ->
            pdfImportService.commitLocked(
                staged, branchId, pages, insertAtPageIndex = null, sourcePageIndexes = sourcePageIndexes, replacePageId = replacePageId,
            )
        }
    }

    /**
     * [stage] (the copy and the Pdfium inspection, or adopting a preview's copy) runs without the
     * note lock; under it, [commit] publishes the asset and changes only the page list, starting
     * from the list [withPageListMutationLocked] reads, unless [canCommit] says no.
     */
    private suspend fun importPdfStaged(
        noteId: Long,
        branchId: String,
        stage: suspend () -> StagedPdf?,
        canCommit: () -> Boolean,
        commit: (StagedPdf, List<PageContentData>) -> PageListChange<PdfImportResult?>,
    ): PdfImportResult? = withContext(Dispatchers.IO) {
        val staged = stage() ?: return@withContext null
        commitStagedImportLocked(noteId, staged) {
            if (!canCommit()) return@commitStagedImportLocked null
            try {
                withPageListMutationLocked(noteId, branchId) { pages -> commit(staged, pages) }
            } catch (uncertain: UncertainPageListWriteException) {
                // The marker stays, so the page store is rebuilt from whichever list the legacy files hold.
                android.util.Log.w(TAG, "PDF import not committed noteId=$noteId branchId=$branchId", uncertain)
                null
            }
        }
    }

    /**
     * True when [pageId] is a standard page of [branchId] whose background references no asset and
     * which holds no strokes, images or math, by the page store when the branch has one (see
     * [BranchPageStore.pageHoldsNothing]), else by the legacy files.
     */
    private fun pageReplaceableLocked(noteId: Long, branchId: String, pageId: Long): Boolean {
        val empty = if (pageStoreReadyLocked(noteId, branchId)) {
            withPageStoreRecoveryLocked(noteId, branchId) {
                val page = branchPageStore.readManifest(noteId, branchId).pages.firstOrNull { it.pageId == pageId }
                page != null && page.isBlankStandardPage() && branchPageStore.pageHoldsNothing(noteId, branchId, pageId)
            }
        } else {
            // Reads only: a reconciling read (loadAndReconcile) would rewrite legacy files.
            val page = branchContentMutationCoordinator.readPages(noteId, branchId).firstOrNull { it.pageId == pageId }
            page != null && page.isBlankStandardPage() && !branchContentMutationCoordinator.pageHasContent(noteId, branchId, pageId)
        }
        if (!empty) android.util.Log.w(TAG, "Page not replaceable by an import noteId=$noteId branchId=$branchId pageId=$pageId")
        return empty
    }

    private fun PageContentData.isBlankStandardPage(): Boolean =
        pageKind == NotePageKind.STANDARD && background.assetPath.isNullOrBlank()

    /**
     * Takes the note lock and runs [commit] for an import staged outside it. The last
     * cancellation point is taking the lock; [commit] does not suspend once it has published the
     * asset. A note deleted while the import staged gets nothing: the staging file goes, and so do
     * the directories staging recreated. [staged] is closed on every path, which deletes it unless
     * [commit] published it.
     */
    private suspend inline fun <T : Any> commitStagedImportLocked(noteId: Long, staged: java.io.Closeable, commit: () -> T?): T? =
        staged.use {
            mutexFor(noteId).withLock {
                currentCoroutineContext().ensureActive()
                if (!noteFilesPresentLocked(noteId)) {
                    // Deleted first, so the directories staging recreated are empty again.
                    staged.close()
                    removeStagingDirectoriesLocked(noteId)
                    return@withLock null
                }
                commit()
            }
        }

    /** Tests only: runs [block] holding [noteId]'s lock, as a writer would. */
    @androidx.annotation.VisibleForTesting
    internal suspend fun <T> withNoteLockForTest(noteId: Long, block: () -> T): T = mutexFor(noteId).withLock(block)

    private fun noteFilesPresentLocked(noteId: Long): Boolean =
        fileStore.branchesFile(noteId).exists() || fileStore.existingBranchIds(noteId).isNotEmpty()

    /** For a note that has no files: removes the empty directories an import's staging created. */
    private fun removeStagingDirectoriesLocked(noteId: Long) {
        listOf(fileStore.pdfAssetsDir(noteId), fileStore.imageAssetsDir(noteId), fileStore.noteDir(noteId)).forEach { directory ->
            if (directory.isDirectory && directory.listFiles().isNullOrEmpty()) directory.delete()
        }
    }

    override suspend fun saveMathWidgets(noteId: Long, pageIndex: Int, widgets: List<MathWidget>): NotePreviewGenerationResult =
        saveMathWidgets(noteId, activeBranchIdForOperation(noteId), pageIndex, widgets)

    /** Not called by the app (the canvas saves by page ID). The widgets are placed on that page. */
    override suspend fun saveMathWidgets(noteId: Long, branchId: String, pageIndex: Int, widgets: List<MathWidget>): NotePreviewGenerationResult = withContext(Dispatchers.IO) {
        val capture = mutexFor(noteId).withLock {
            val previewContent = withPageContentMutationLocked(
                noteId, branchId,
                read = { content -> content.pages.getOrNull(pageIndex)?.let { page -> mapOf(page.pageId to content.math(page.pageId)) }.orEmpty() },
            ) { content, before ->
                val pageId = before.keys.singleOrNull()
                    ?: return@withPageContentMutationLocked PageContentChange<NotePreviewInputReader>({ previewAfterWriteLocked(noteId, branchId) })
                val onPage = widgets.map { it.copy(notePageId = pageId, pageIndex = notePageIndexToStoredMathPageIndex(pageIndex)) }
                saveMathPagesLocked(noteId, branchId, content.pages, before, onPage, withWorkspace = true)
            }
            android.util.Log.d(TAG, "saveMathWidgets noteId=$noteId branchId=$branchId pageIndex=$pageIndex incoming=${widgets.size}")
            capturePreviewLocked(noteId, branchId, "math", previewContent)
        }
        renderAndPublishPreview(capture)
    }

    /**
     * The preview input after a content write, read under the note lock: the branch's first page
     * from the page store when it is ready (as after a compaction), else the legacy files. Called
     * once both stores are written.
     */
    private fun previewAfterWriteLocked(noteId: Long, branchId: String): NotePreviewBuild =
        if (pageStoreReadyLocked(noteId, branchId, forRead = true)) {
            withPageStoreRecoveryLocked(noteId, branchId) { readPreviewInputLocked(noteId, branchId) }
        } else {
            mathWorkspaceService.legacyPreviewBuild(
                noteId,
                branchId,
                branchPageContentStore.loadPageContents(noteId, branchId),
                sharedContentStore.resolveMathEmbeds(noteId, branchMathEmbedStore.readWidgets(noteId, branchId)),
            )
        }

    /**
     * Takes a preview input under the note lock. [previewContent] runs inside the guard:
     * failing to build preview input fails only the preview.
     */
    private fun capturePreviewLocked(
        noteId: Long,
        branchId: String,
        operation: String,
        previewContent: NotePreviewInputReader,
    ): PreviewCapture {
        val sequence = ++mutexFor(noteId).preview.captured
        val content = try {
            Result.success(previewContent())
        } catch (error: Throwable) {
            if (error is java.util.concurrent.CancellationException) throw error
            Result.failure(error)
        }
        return PreviewCapture(noteId, branchId, operation, sequence, content)
    }

    /**
     * Renders [capture] without the note lock, then publishes it under the lock without moving the
     * write generation: the preview is derived data no session reads. Nothing suspends between
     * the publication and the return.
     */
    private suspend fun renderAndPublishPreview(capture: PreviewCapture): NotePreviewGenerationResult {
        val noteId = capture.noteId
        val ledger = mutexFor(noteId).preview
        // Once a newer input is published, finishing this one would only be dropped at publication:
        // stop between steps instead (building ink, preparing functions with the plugin, drawing).
        fun overtaken(): NotePreviewGenerationResult? =
            ledger.lastPublished?.takeIf { it.sequence > capture.sequence }?.result
        val rendered = try {
            // Building the ink and drawing both run without the note lock.
            if (overtaken() != null) {
                NotePreviewRender.Superseded
            } else {
                val content = capture.content.getOrThrow().invoke()
                previewGenerator.render(noteId, content) { overtaken() != null }
            }
        } catch (error: Throwable) {
            if (error is java.util.concurrent.CancellationException) throw error
            NotePreviewRender.Failed(error)
        }
        val result = when (rendered) {
            // Overtaken: the file already shows newer content, so this returns what was published
            // for it, as publication does. That holds for a failed older render as well.
            NotePreviewRender.Superseded -> requireNotNull(overtaken())
            is NotePreviewRender.Failed -> overtaken() ?: NotePreviewGenerationResult.Failed(rendered.cause)
            else -> mutexFor(noteId).readLocked {
                // An uncontended lock is taken without suspending, so without this a caller
                // cancelled during the encode would still publish and clear the stale marker,
                // and nobody would tell the library about the new file.
                currentCoroutineContext().ensureActive()
                publishPreviewLocked(capture, rendered)
            }
        }
        if (result is NotePreviewGenerationResult.Failed) {
            android.util.Log.w(TAG, "generatePreview for ${capture.operation} failed noteId=$noteId branchId=${capture.branchId}", result.cause)
        }
        return result
    }

    private fun publishPreviewLocked(capture: PreviewCapture, rendered: NotePreviewRender): NotePreviewGenerationResult {
        val noteId = capture.noteId
        val ledger = mutexFor(noteId).preview
        // A newer input was published while this one rendered: the file already shows newer content.
        ledger.lastPublished?.takeIf { it.sequence > capture.sequence }?.let { return it.result }
        // Deleted while this rendered (deleting does not take the lock): do not create the note again.
        if (!fileStore.noteDir(noteId).isDirectory) {
            return NotePreviewGenerationResult.Failed(IOException("Note files gone before the preview was published noteId=$noteId"))
        }
        val result = previewGenerator.publish(noteId, rendered)
        if (result !is NotePreviewGenerationResult.Failed) {
            ledger.lastPublished = PublishedPreview(capture.sequence, result)
            if (capture.sequence >= ledger.staleMark) clearPreviewStaleLocked(noteId)
        }
        return result
    }

    /**
     * IDs a canvas chose (lasso paste, duplicate) move the image counter past them before they are
     * written, so the counter stays above every saved image ID (see [PageMetadataStore.allocateImageObjectIds]).
     */
    private fun raiseImageCounterPastLocked(noteId: Long, images: List<ImageObjectData>) {
        images.maxOfOrNull { it.id }?.let { pageMetadataStore.ensureNextImageObjectIdAtLeast(noteId, it + 1L) }
    }

    private fun allocateImageObjectIds(noteId: Long, count: Int, floor: Long): List<Long> =
        pageMetadataStore.allocateImageObjectIds(noteId, count, floor) { recoverNextImageObjectId(noteId) }

    /**
     * The note's largest image ID plus one, from both stores of every branch. An unreadable branch
     * is skipped: IDs only need to be unique within a branch, and each allocation's floor covers
     * the branch it writes to.
     */
    private fun recoverNextImageObjectId(noteId: Long): Long {
        var max = 0L
        // Every branch directory, as the page ID recovery reads them.
        fileStore.branchesDir(noteId).listFiles().orEmpty().filter { it.isDirectory }.map { it.name }.forEach { branchId ->
            try {
                max = maxOf(max, imageBranchStore.readImageObjects(noteId, branchId).maxOfOrNull { it.id } ?: 0L)
                if (branchPageStore.isActive(noteId, branchId)) {
                    max = maxOf(max, branchPageStore.readAssetSourcesForScan(noteId, branchId).images.maxOfOrNull { it.id } ?: 0L)
                }
            } catch (error: IOException) {
                android.util.Log.w(TAG, "image ID recovery skipped noteId=$noteId branchId=$branchId", error)
            }
        }
        return max + 1L
    }

    override suspend fun imageObjectIdFloor(noteId: Long): Long = withContext(Dispatchers.IO) {
        // A read lock, so opening a document does not move the write generation; only the
        // first call for a note without a counter writes, recovering it from every branch.
        mutexFor(noteId).readLocked { pageMetadataStore.peekNextImageObjectId(noteId) }.takeIf { it > 0L }
            ?: mutexFor(noteId).withLock {
                pageMetadataStore.initializeNextImageObjectId(noteId) { recoverNextImageObjectId(noteId) }
            }
    }

    /** Not durable: a lost marker only leaves unreferenced assets until the next possible reduction. */
    private fun markAssetGcPending(noteId: Long) {
        val marker = fileStore.assetGcPendingFile(noteId)
        if (marker.exists()) return
        try {
            marker.parentFile?.mkdirs()
            StorageWriteProbe.bracket(StorageWriteKind.MARKER_WRITE, marker) { marker.createNewFile() }
        } catch (error: IOException) {
            android.util.Log.w(TAG, "Cannot mark asset GC pending noteId=$noteId", error)
        }
    }

    override suspend fun collectPendingAssetGarbage(noteId: Long) {
        runPendingAssetGc(noteId)
    }

    /** Null when nothing ran: no marker, or a document session of the note is still open. */
    internal suspend fun runPendingAssetGc(noteId: Long): AssetGcResult? = withContext(Dispatchers.IO) {
        mutexFor(noteId).withLock {
            // Staging files of imports a dead process left; never referenced, so safe even
            // while a session is open. A live import's staging file is kept. Only a dead process
            // leaves them, so one sweep per note per process finds them all.
            if (stagingLeftoversSwept.add(noteId)) {
                ImportStaging.removeLeftovers(listOf(fileStore.pdfAssetsDir(noteId), fileStore.imageAssetsDir(noteId)))
                    .takeIf { it.isNotEmpty() }
                    ?.let { android.util.Log.i(TAG, "Removed ${it.size} leftover import staging files noteId=$noteId") }
            }
            val marker = fileStore.assetGcPendingFile(noteId)
            if (!marker.exists()) return@withLock null
            // An open session's undo history can still restore a reference the stores no longer hold.
            if (liveDocumentSessions[noteId].orEmpty().isNotEmpty()) return@withLock null
            val result = assetGarbageCollector.collect(noteId, branchStore.ensureBranches(noteId).map(NoteBranchMeta::branchId))
            if (result.skippedReason == null) {
                StorageWriteProbe.bracket(StorageWriteKind.MARKER_CLEAR, marker) { marker.delete() }
            }
            result
        }
    }

    override suspend fun isPreviewStale(noteId: Long): Boolean = withContext(Dispatchers.IO) {
        fileStore.previewStaleMarkerFile(noteId).exists()
    }

    /** A preview is derived data: failing to record that it is stale must not fail the content write. */
    private fun markPreviewStaleLocked(noteId: Long) {
        // An input taken before this write cannot clear the marker once it is rendered.
        mutexFor(noteId).preview.let { it.staleMark = it.captured + 1 }
        val marker = fileStore.previewStaleMarkerFile(noteId)
        if (marker.exists()) return
        try {
            writeDurableMarker(marker)
        } catch (error: IOException) {
            android.util.Log.w(TAG, "Cannot mark preview stale noteId=$noteId", error)
        }
    }

    private fun clearPreviewStaleLocked(noteId: Long) {
        try {
            clearDurableMarker(fileStore.previewStaleMarkerFile(noteId))
        } catch (error: IOException) {
            android.util.Log.w(TAG, "Cannot clear stale preview marker noteId=$noteId", error)
        }
    }

    override suspend fun appendAdd(noteId: Long, stroke: Stroke) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                val branchId = branchStore.activeBranchId(noteId)
                appendMirroredLocked(noteId, listOf(BranchNoteMutation(branchId, OpType.ADD, stroke))) {
                    strokeMutationService.appendAdd(noteId, branchId, stroke)
                }
            }
        }
    }

    override suspend fun appendMutations(noteId: Long, mutations: List<BranchNoteMutation>) {
        if (mutations.isEmpty()) {
            return
        }
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                appendMirroredLocked(noteId, mutations) {
                    strokeMutationService.appendMutations(noteId, mutations)
                }
            }
        }
    }

    override suspend fun saveStrokes(noteId: Long, mutations: List<BranchNoteMutation>) = unsavedStrokes.save(noteId, mutations)

    override fun saveStrokesLater(noteId: Long, mutations: List<BranchNoteMutation>) = unsavedStrokes.saveLater(noteId, mutations)

    override fun hasUnsavedStrokes(noteId: Long): Boolean = unsavedStrokes.hasUnsaved(noteId)

    override suspend fun retryUnsavedStrokes(noteId: Long, branchId: String?) = unsavedStrokes.retry(noteId, branchId)

    override suspend fun trySaveStrokes(noteId: Long): Boolean = try {
        unsavedStrokes.retry(noteId)
        true
    } catch (_: UnsavedStrokesException) {
        false
    }

    override suspend fun appendAdd(noteId: Long, branchId: String, stroke: Stroke) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                appendMirroredLocked(noteId, listOf(BranchNoteMutation(branchId, OpType.ADD, stroke))) {
                    strokeMutationService.appendAdd(noteId, branchId, stroke)
                }
            }
        }
    }

    override suspend fun appendRemoveMany(noteId: Long, targetIds: List<Int>) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                val branchId = branchStore.activeBranchId(noteId)
                appendMirroredLocked(noteId, listOf(BranchNoteMutation(branchId, OpType.REMOVE_MANY, targetIds = targetIds))) {
                    strokeMutationService.appendRemoveMany(noteId, branchId, targetIds)
                }
            }
        }
    }

    override suspend fun appendRemoveMany(noteId: Long, branchId: String, targetIds: List<Int>) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                appendMirroredLocked(noteId, listOf(BranchNoteMutation(branchId, OpType.REMOVE_MANY, targetIds = targetIds))) {
                    strokeMutationService.appendRemoveMany(noteId, branchId, targetIds)
                }
            }
        }
    }

    override suspend fun appendClear(noteId: Long) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                val branchId = branchStore.activeBranchId(noteId)
                appendMirroredLocked(noteId, listOf(BranchNoteMutation(branchId, OpType.CLEAR))) {
                    strokeMutationService.appendClear(noteId, branchId)
                }
            }
        }
    }

    override suspend fun appendClear(noteId: Long, branchId: String) {
        withContext(Dispatchers.IO) {
            mutexFor(noteId).withLock {
                appendMirroredLocked(noteId, listOf(BranchNoteMutation(branchId, OpType.CLEAR))) {
                    strokeMutationService.appendClear(noteId, branchId)
                }
            }
        }
    }

    override suspend fun compact(noteId: Long, strokes: List<Stroke>): NotePreviewGenerationResult = withContext(Dispatchers.IO) {
        val capture = mutexFor(noteId).withLock {
            compactLocked(noteId, branchStore.activeBranchId(noteId), strokes)
        }
        renderAndPublishPreview(capture)
    }

    override suspend fun compact(noteId: Long, branchId: String, strokes: List<Stroke>): NotePreviewGenerationResult = withContext(Dispatchers.IO) {
        val capture = mutexFor(noteId).withLock { compactLocked(noteId, branchId, strokes) }
        renderAndPublishPreview(capture)
    }

    private fun compactLocked(noteId: Long, branchId: String, strokes: List<Stroke>): PreviewCapture =
        if (pageStoreReadyLocked(noteId, branchId)) {
            compactPageStoreAndCapturePreviewLocked(noteId, branchId)
        } else {
            val previewContent = strokeMutationService.compact(noteId, branchId, strokes)
            capturePreviewLocked(noteId, branchId, "compaction") { { previewContent } }
        }

    override suspend fun refreshPreview(noteId: Long, branchId: String): NotePreviewGenerationResult =
        refreshPreview(noteId, branchId) {}

    override suspend fun refreshPreview(
        noteId: Long,
        branchId: String,
        onCommitted: (NotePreviewGenerationResult) -> Unit,
    ): NotePreviewGenerationResult = withContext(Dispatchers.IO) {
        val previewContext = currentCoroutineContext()
        val capture = mutexFor(noteId).withLock {
            previewContext.ensureActive()
            initializeEmptyNoteIfNeeded(noteId)
            if (pageStoreReadyLocked(noteId, branchId)) {
                val build = withPageStoreRecoveryLocked(noteId, branchId) {
                    readPreviewInputLocked(noteId, branchId) { previewContext.ensureActive() }
                }
                return@withLock capturePreviewLocked(noteId, branchId, "explicit page-stream refresh") { build }
            }
            capturePreviewLocked(noteId, branchId, "explicit refresh") {
                mathWorkspaceService.legacyPreviewBuild(
                    noteId,
                    branchId,
                    branchPageContentStore.loadPageContents(noteId, branchId),
                    branchMathEmbedStore.readWidgets(noteId, branchId),
                )
            }
        }
        // No suspension after the publication: withContext may still discard the result on return
        // if the caller was cancelled, so hand it over here.
        renderAndPublishPreview(capture).also { result ->
            if (result !is NotePreviewGenerationResult.Failed) onCommitted(result)
        }
    }

    override suspend fun refreshPreview(noteId: Long): NotePreviewGenerationResult =
        refreshPreview(noteId, activeBranchIdForOperation(noteId))

    override fun deleteNoteFiles(noteId: Long) {
        retainedPageModels.forget(noteId)
        unsavedStrokes.drop(noteId)
        // Marked after the write, as withLock does: a manifest read during it must not keep this generation.
        try {
            fileStore.deleteNoteFiles(noteId)
        } finally {
            mutexFor(noteId).markWritten()
        }
        strokeIdsReservedForBranches.remove(noteId)
        mathPlacementSettled.remove(noteId)
    }

    /**
     * The source is captured while its lock is held, so the copy never has half of a write;
     * the copy itself runs after the lock is released, under the target's lock.
     */
    override suspend fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long) = withContext(Dispatchers.IO) {
        fileStore.requireDistinctNotes(sourceNoteId, targetNoteId)
        unsavedStrokes.retry(sourceNoteId)
        val frozen = mutexFor(sourceNoteId).readLocked {
            noteFileFreezer.freeze(sourceNoteId, NoteFileFreezer.Scope.COPY)
        }
        frozen?.use {
            mutexFor(targetNoteId).withLock { fileStore.copyFrozenNoteFiles(it, targetNoteId) }
        }
        strokeIdsReservedForBranches.remove(targetNoteId)
        mathPlacementSettled.remove(targetNoteId)
        Unit
    }

    /** Captured under the note's lock; [read] (packing a backup) runs after it is released. */
    override suspend fun <T> readFrozenNoteFiles(noteId: Long, read: suspend (FrozenNoteFiles) -> T): T? {
        // Captured and handed over in one block: a cancellation on the way out of withContext
        // would otherwise leave open files nobody closes.
        var frozen: FrozenNoteFiles? = null
        try {
            withContext(Dispatchers.IO) {
                frozen = mutexFor(noteId).readLocked { noteFileFreezer.freeze(noteId, NoteFileFreezer.Scope.BACKUP) }
            }
            return frozen?.let { read(it) }
        } finally {
            frozen?.let { withContext(NonCancellable + Dispatchers.IO) { it.close() } }
        }
    }

    /** The marker is installed before any legacy append and removed only after page publication. */
    private fun appendMirroredLocked(
        noteId: Long,
        mutations: List<BranchNoteMutation>,
        appendLegacy: () -> Unit,
    ) {
        val byBranch = mutations.groupBy(BranchNoteMutation::branchId)
        val mirrored = byBranch.keys.filter { pageStoreReadyLocked(noteId, it) }
        mirrored.forEach { branchId ->
            writeDurableMarker(fileStore.branchPageLegacySyncFile(noteId, branchId))
        }
        try {
            appendLegacy()
        } catch (refused: CorruptOperationLogException) {
            // Nothing was written to the damaged log, and the page store held everything up to this
            // batch (it was synced above). Rebuild the legacy strokes from it and try once more.
            val branchId = mirrored.firstOrNull { isLegacyStrokeFile(noteId, it, refused.file) } ?: throw refused
            if (!repairLegacyStrokesFromPageStoreLocked(noteId, branchId, refused)) throw refused
            appendLegacy()
        }
        mirrored.forEach { branchId ->
            try {
                branchPageStore.appendMutations(noteId, branchId, byBranch.getValue(branchId))
            } catch (tooLarge: PageStoreCommitTooLargeException) {
                rebuildPageStoreForLargeChangeLocked(noteId, branchId, tooLarge)
            } catch (failure: StorageCorruptionException) {
                // The legacy log already has this batch, so a rebuild from it includes the batch.
                if (!isPageStoreFile(noteId, branchId, failure.file)) throw failure
                rebuildPageStoreFromLegacyLocked(noteId, branchId, failure)
            }
            clearPendingPageSyncLocked(noteId, branchId)
        }
    }

    /**
     * Runs [block]; if it hits damage in [branchId]'s page store, rebuilds the store from the legacy
     * files and runs [block] once more. A failed rebuild rethrows the original damage.
     */
    private inline fun <T> withPageStoreRecoveryLocked(noteId: Long, branchId: String, block: () -> T): T {
        val damage = try {
            return block()
        } catch (failure: StorageCorruptionException) {
            if (!isPageStoreFile(noteId, branchId, failure.file)) throw failure
            failure
        }
        if (!tryRebuildPageStoreFromLegacyLocked(noteId, branchId, damage)) throw damage
        // A reader holding the note lock with readLocked has written now.
        mutexFor(noteId).markWritten()
        return block()
    }

    /**
     * An incremental mirror write that meets a damaged page store, or a change too large for one
     * commit record, replaces the store from the legacy files.
     */
    private inline fun mirrorOrRebuildLocked(noteId: Long, branchId: String, mirror: () -> Unit) {
        try {
            mirror()
        } catch (tooLarge: PageStoreCommitTooLargeException) {
            rebuildPageStoreForLargeChangeLocked(noteId, branchId, tooLarge)
        } catch (failure: StorageCorruptionException) {
            if (!isPageStoreFile(noteId, branchId, failure.file)) throw failure
            rebuildPageStoreFromLegacyLocked(noteId, branchId, failure)
        }
    }

    /**
     * The page store wrote nothing of a change whose commit record would not fit; the legacy files
     * already hold it, and a new generation built from them needs no commit. Nothing is damaged,
     * so nothing goes to quarantine.
     */
    private fun rebuildPageStoreForLargeChangeLocked(noteId: Long, branchId: String, tooLarge: PageStoreCommitTooLargeException) {
        android.util.Log.w(TAG, "Rebuilding page store from legacy for a large change: ${tooLarge.message}")
        syncPageStoreFromLegacyLocked(noteId, branchId)
    }

    private fun tryRebuildPageStoreFromLegacyLocked(noteId: Long, branchId: String, damage: StorageCorruptionException): Boolean =
        try {
            rebuildPageStoreFromLegacyLocked(noteId, branchId, damage)
            true
        } catch (failure: Exception) {
            if (failure is java.util.concurrent.CancellationException) throw failure
            if (failure !== damage) damage.addSuppressed(failure)
            android.util.Log.e(TAG, "Page-store rebuild failed noteId=$noteId branchId=$branchId", failure)
            false
        }

    /**
     * Replaces [branchId]'s page store with a new generation built from the legacy files, which
     * still hold every acknowledged write. The damaged file is copied into quarantine
     * first; if that copy fails nothing is rebuilt, since the rebuild deletes the old generation.
     */
    private fun rebuildPageStoreFromLegacyLocked(noteId: Long, branchId: String, damage: StorageCorruptionException) {
        val key = damage.file.absolutePath
        val signature = damage.file.length() to damage.file.lastModified()
        // Until the damaged file changes, another attempt meets the same damaged legacy copy. A
        // page operation that rebuilds through its own sync replaces the file and so ends this.
        if (failedRebuilds[key] == signature) throw damage
        // An interrupted legacy compaction may have left a log whose CLEARs are not idempotent over
        // the snapshot it already published; the legacy strokes are not a copy to rebuild from.
        if (fileStore.branchLegacyCompactionFile(noteId, branchId).exists()) throw damage
        android.util.Log.w(TAG, "Rebuilding page store from legacy noteId=$noteId branchId=$branchId: ${damage.message}")
        // A retry after a failure that was not damage keeps the copy it already made.
        if (quarantinedDamage[key] != signature) {
            val entry = quarantine.newEntry(noteId, "page-store", "branch=$branchId ${damage.message}")
            quarantine.copyFile(entry, damage.file)
            quarantinedDamage[key] = signature
        }
        try {
            syncPageStoreFromLegacyLocked(noteId, branchId)
        } catch (failure: Throwable) {
            if (failure is StorageCorruptionException) failedRebuilds[key] = signature
            throw failure
        }
        failedRebuilds.remove(key)
        quarantinedDamage.remove(key)
        clearPendingPageSyncLocked(noteId, branchId)
    }

    /**
     * Rewrites [branchId]'s legacy stroke snapshot from the page store and empties its log, after
     * [damage] to either. Both originals are copied into quarantine first. Returns false when the
     * page store cannot be read either.
     *
     * With no pending marker the page store has every batch. With one, the batch it may lack was
     * appended to the legacy log after the damage and could not be read from there anyway; the
     * damaged log in quarantine is the only place it still exists.
     */
    private fun repairLegacyStrokesFromPageStoreLocked(noteId: Long, branchId: String, damage: StorageCorruptionException): Boolean {
        if (!branchPageStore.isActive(noteId, branchId)) return false
        val strokes = try {
            readPageStoreStrokesLocked(noteId, branchId)
        } catch (failure: IOException) {
            damage.addSuppressed(failure)
            android.util.Log.e(TAG, "Legacy stroke repair impossible noteId=$noteId branchId=$branchId", failure)
            return false
        }
        android.util.Log.w(TAG, "Repairing legacy strokes from page store noteId=$noteId branchId=$branchId: ${damage.message}")
        val entry = quarantine.newEntry(noteId, "legacy-strokes", "branch=$branchId ${damage.message}")
        quarantine.copyFile(entry, fileStore.branchSnapshotFile(noteId, branchId))
        quarantine.copyFile(entry, fileStore.branchOperationFile(noteId, branchId))
        strokeBranchStore.restoreSnapshot(noteId, branchId, strokes)
        return true
    }

    /** Every stroke in [branchId]'s page store, page-local and global, each once. */
    private fun readPageStoreStrokesLocked(noteId: Long, branchId: String): List<StrokeData> {
        val manifest = branchPageStore.readManifest(noteId, branchId)
        return manifest.pages.flatMap { page -> branchPageStore.readPageStrokeData(noteId, branchId, page.pageId) }
            .distinctBy(StrokeData::id)
    }

    private fun isPageStoreFile(noteId: Long, branchId: String, file: File): Boolean {
        val path = file.absoluteFile
        return path == fileStore.branchPageManifestFile(noteId, branchId).absoluteFile ||
            path == fileStore.branchPageCommitLogFile(noteId, branchId).absoluteFile ||
            listOf(
                fileStore.branchPageShardsDir(noteId, branchId),
                fileStore.branchGlobalShardDir(noteId, branchId),
                fileStore.branchPageTransactionsDir(noteId, branchId),
            ).any { directory -> path.startsWith(directory.absoluteFile) }
    }

    private fun isLegacyStrokeFile(noteId: Long, branchId: String, file: File): Boolean =
        file.absoluteFile == fileStore.branchSnapshotFile(noteId, branchId).absoluteFile ||
            file.absoluteFile == fileStore.branchOperationFile(noteId, branchId).absoluteFile

    private fun clearPendingPageSyncLocked(noteId: Long, branchId: String) {
        clearDurableMarker(fileStore.branchPageLegacySyncFile(noteId, branchId))
    }

    private fun writeDurableMarker(marker: File) {
        marker.parentFile?.mkdirs()
        StorageWriteProbe.bracket(StorageWriteKind.MARKER_WRITE, marker, bytes = 1L, fsyncs = 1) {
            FileOutputStream(marker).use { output ->
                output.write(1)
                // The marker arms recovery for the writes that follow; if it may not be durable,
                // those writes must not go ahead.
                output.fd.sync()
            }
        }
    }

    private fun clearDurableMarker(marker: File) {
        if (!marker.exists()) return
        StorageWriteProbe.bracket(StorageWriteKind.MARKER_CLEAR, marker) {
            if (!marker.delete()) throw IOException("Unable to clear pending marker $marker")
        }
    }

    /**
     * [forRead]: the caller only reads. Then a pending marker whose replay fails does not fail the
     * read: the page store is served as it is (it lacks at most the interrupted write, which was
     * never acknowledged), and the replay is not attempted again until the marker changes. Writers
     * still fail, so nothing is published on top of the gap.
     */
    private fun pageStoreReadyLocked(noteId: Long, branchId: String, forRead: Boolean = false): Boolean {
        if (!branchPageStore.isActive(noteId, branchId)) return false
        val legacyCompaction = fileStore.branchLegacyCompactionFile(noteId, branchId)
        if (legacyCompaction.exists()) {
            // The legacy snapshot may have been published without truncating its old log.
            // Replaying a CLEAR over that snapshot is not safe: restore from the page store.
            check(!fileStore.branchPageLegacySyncFile(noteId, branchId).exists()) {
                "Conflicting pending legacy writes for noteId=$noteId branchId=$branchId"
            }
            val key = legacyCompaction.absolutePath
            val stamp = legacyCompaction.lastModified()
            if (forRead && failedLegacySyncs[key] == stamp) return true
            val strokes = try {
                readPageStoreStrokesLocked(noteId, branchId)
            } catch (damage: StorageCorruptionException) {
                // Neither copy can restore the other now (rebuildPageStoreFromLegacyLocked refuses
                // while this marker exists). Readers get the page store as it is, its damaged pages
                // failing alone; writers fail, as for a failed pending replay below.
                failedLegacySyncs[key] = stamp
                if (!forRead) throw damage
                android.util.Log.e(TAG, "Legacy compaction restore failed; serving the page store noteId=$noteId branchId=$branchId", damage)
                return true
            }
            strokeBranchStore.restoreSnapshot(noteId, branchId, strokes)
            failedLegacySyncs.remove(key)
            clearDurableMarker(legacyCompaction)
        }
        val marker = fileStore.branchPageLegacySyncFile(noteId, branchId)
        if (!marker.exists() && branchPageStore.hasTornCommit(noteId, branchId)) {
            // An append cut short leaves its marker, so this is an acknowledged commit, damaged later. The
            // legacy files have what it changed, as they have what an interrupted write changed.
            android.util.Log.w(TAG, "Last page commit is damaged; rebuilding from legacy noteId=$noteId branchId=$branchId")
            writeDurableMarker(marker)
            // This may be a reader holding the note lock with readLocked.
            mutexFor(noteId).markWritten()
        }
        if (marker.exists()) {
            val key = marker.absolutePath
            val stamp = marker.lastModified()
            if (forRead && failedLegacySyncs[key] == stamp) return true
            try {
                syncPageStoreFromLegacyLocked(noteId, branchId)
            } catch (failure: Exception) {
                if (failure is java.util.concurrent.CancellationException) throw failure
                failedLegacySyncs[key] = stamp
                if (!forRead) throw failure
                android.util.Log.e(TAG, "Pending legacy replay failed; serving the page store noteId=$noteId branchId=$branchId", failure)
                return true
            }
            failedLegacySyncs.remove(key)
            clearPendingPageSyncLocked(noteId, branchId)
        }
        return true
    }

    private fun ensurePageStoreLocked(noteId: Long, branchId: String, forRead: Boolean) {
        if (!branchPageStore.isActive(noteId, branchId)) {
            syncPageStoreFromLegacyLocked(noteId, branchId)
            clearPendingPageSyncLocked(noteId, branchId)
        } else {
            pageStoreReadyLocked(noteId, branchId, forRead)
        }
    }

    private fun preparePageStoreOrLegacyFallbackLocked(noteId: Long, branchId: String, forRead: Boolean = false): Boolean {
        return try {
            ensurePageStoreLocked(noteId, branchId, forRead)
            true
        } catch (failure: Exception) {
            if (branchPageStore.isActive(noteId, branchId)) throw failure
            android.util.Log.e(TAG, "Page-store migration failed; legacy remains authoritative noteId=$noteId branchId=$branchId", failure)
            false
        }
    }

    /**
     * A change to [branchId]'s page list, computed from the page store. [mutation] gets the
     * current list from [currentManifestLocked], writes the legacy page list and returns the list it
     * wrote; the page store then takes that list. New pages have no shard files until written, and
     * a deleted page's strokes, index entries and directory go. The pending-sync marker brackets
     * both writes: any exception leaves it, so the next open rebuilds the page store from the
     * legacy files. Without a page store the legacy list, read by [legacyPages], is the
     * input and the only output. Cornell backgrounds in the page store's list are read as blank, as
     * the legacy read and write do, so the list the mutation returns is the one written.
     */
    private suspend fun <T> withPageListMutationLocked(
        noteId: Long,
        branchId: String,
        legacyPages: () -> List<PageContentData> = { branchPageContentStore.loadPageContents(noteId, branchId) },
        mutation: suspend (pages: List<PageContentData>) -> PageListChange<T>,
    ): T {
        // Read once: the manifest carries the whole stroke index, and only the legacy files and
        // assets are written before applyPageList takes it.
        val manifest = if (pageStoreReadyLocked(noteId, branchId)) currentManifestLocked(noteId, branchId) else null
        val pages = manifest?.pages?.map(PageContentData::withLegacyCornellAsBlank) ?: legacyPages()
        if (manifest != null) writeDurableMarker(fileStore.branchPageLegacySyncFile(noteId, branchId))
        val change = mutation(pages)
        if (manifest != null) {
            change.written?.let { written ->
                mirrorOrRebuildLocked(noteId, branchId) { branchPageStore.applyPageList(noteId, branchId, written, manifest) }
            }
            clearPendingPageSyncLocked(noteId, branchId)
        }
        return change.result
    }

    /**
     * What an image or math change starts from: [branchId]'s page list and, page by page, its
     * images and math, from the page store when it is ready, else from the legacy files.
     */
    private inner class PageContentReader(
        private val noteId: Long,
        private val branchId: String,
        val pages: List<PageContentData>,
        /** Null when the branch has no page store ready: then the legacy files are read. */
        val manifest: PageStoreManifestSnapshot?,
    ) {
        private val legacyImages by lazy { branchContentMutationCoordinator.readLegacyImagesByPage(noteId, branchId, pages) }
        private val legacyMath by lazy { branchContentMutationCoordinator.readLegacyMathByPage(noteId, branchId, pages) }
        private val legacyStrokes by lazy { branchContentMutationCoordinator.readLegacyStrokesByPage(noteId, branchId, pages) }

        /** [pageId] when given, else the page at [pageIndex]; null when it is not in the list. */
        fun page(pageId: Long?, pageIndex: Int): PageContentData? =
            if (pageId != null) pages.firstOrNull { it.pageId == pageId } else pages.getOrNull(pageIndex)

        /** The images on [pageId], a page of [pages], as a rebuild would write them. */
        fun images(pageId: Long): List<ImageObjectData> =
            if (manifest == null) legacyImages[pageId].orEmpty()
            else branchContentMutationCoordinator.imagesByPage(pages, branchPageStore.readPageImages(noteId, branchId, manifest, pageId))[pageId].orEmpty()

        /** The math on [pageId], a page of [pages]. */
        fun math(pageId: Long): List<MathWidget> =
            if (manifest == null) legacyMath[pageId].orEmpty()
            else branchPageStore.readPageMathWidgets(noteId, branchId, manifest, pageId)

        /** The strokes on [pageId], a page of [pages]; in the page store, global ones included. */
        fun strokes(pageId: Long): List<StrokeData> =
            if (manifest == null) legacyStrokes[pageId].orEmpty()
            else branchPageStore.readPageStrokeData(noteId, branchId, manifest, pageId)

        /** [pageId]'s strokes, images and math; null when it is not in [pages]. */
        fun content(pageId: Long): PageContent? =
            pages.firstOrNull { it.pageId == pageId }?.let { PageContent(strokes(pageId), images(pageId), math(pageId)) }
    }

    /**
     * A change to some pages' images or math on [branchId], computed from the page store. [read]
     * takes what the change needs through a [PageContentReader]; damage met there rebuilds the page
     * store from the legacy files and runs it again. [write] then writes the legacy files and returns
     * the pages' new content, which the page store takes with one manifest write. The marker
     * brackets both writes, as in [withPageListMutationLocked]. Without a page store the legacy
     * files are the input and the only output.
     */
    private suspend fun <I, T> withPageContentMutationLocked(
        noteId: Long,
        branchId: String,
        read: (PageContentReader) -> I,
        write: suspend (PageContentReader, I) -> PageContentChange<T>,
    ): T {
        val (reader, input) = if (pageStoreReadyLocked(noteId, branchId)) {
            // Rerun after a rebuild, which publishes a new generation: the manifest is read in here.
            withPageStoreRecoveryLocked(noteId, branchId) {
                val manifest = branchPageStore.readManifest(noteId, branchId)
                PageContentReader(noteId, branchId, manifest.pages, manifest).let { it to read(it) }
            }
        } else {
            PageContentReader(noteId, branchId, branchPageContentStore.loadPageContents(noteId, branchId), null).let { it to read(it) }
        }
        val stored = reader.manifest
        if (stored != null) writeDurableMarker(fileStore.branchPageLegacySyncFile(noteId, branchId))
        val change = write(reader, input)
        if (stored != null) {
            check(change.images == null || change.math == null) { "One kind of content per change" }
            change.images?.takeIf { it.isNotEmpty() }?.let { byPage ->
                mirrorOrRebuildLocked(noteId, branchId) {
                    branchPageStore.replaceImagePages(noteId, branchId, byPage.keys, byPage.values.flatten(), stored)
                }
            }
            change.math?.takeIf { it.isNotEmpty() }?.let { byPage ->
                mirrorOrRebuildLocked(noteId, branchId) { branchPageStore.replaceMathPages(noteId, branchId, byPage, stored) }
            }
            clearPendingPageSyncLocked(noteId, branchId)
        }
        return change.result
    }

    /**
     * The legacy page list for a whole-list save on a branch without a page store. An unreadable
     * list gives none, as before the page store: the save overwrites it, and since the assets it
     * named are unknown, the asset GC is marked pending.
     */
    private fun loadPageContentsForReplaceLocked(noteId: Long, branchId: String): List<PageContentData> =
        try {
            branchPageContentStore.loadPageContents(noteId, branchId)
        } catch (failure: IOException) {
            android.util.Log.w(TAG, "Replacing an unreadable page list noteId=$noteId branchId=$branchId", failure)
            markAssetGcPending(noteId)
            emptyList()
        }

    /**
     * [branchId]'s manifest as a page operation starts from (rebuilt from the legacy files if
     * damaged). The page ID counter is moved past every listed page, as reading the legacy list does.
     */
    private fun currentManifestLocked(noteId: Long, branchId: String): PageStoreManifestSnapshot {
        val manifest = withPageStoreRecoveryLocked(noteId, branchId) { branchPageStore.readManifest(noteId, branchId) }
        pageMetadataStore.ensureNextPageIdAtLeast(noteId, (manifest.pages.maxOfOrNull { it.pageId } ?: 0L) + 1L)
        return manifest
    }

    private fun syncPageStoreFromLegacyLocked(noteId: Long, branchId: String) {
        val content = try {
            branchContentMutationCoordinator.loadAndReconcile(noteId, branchId)
        } catch (damage: StorageCorruptionException) {
            // Damaged legacy strokes: the page store, when it exists, is the other copy of them.
            if (!isLegacyStrokeFile(noteId, branchId, damage.file)) throw damage
            if (!repairLegacyStrokesFromPageStoreLocked(noteId, branchId, damage)) throw damage
            branchContentMutationCoordinator.loadAndReconcile(noteId, branchId)
        }
        // The legacy files may hold IDs the counter never saw: a branch skipped when the counter was
        // recovered, or a write that predates raising the counter first.
        raiseImageCounterPastLocked(noteId, content.images)
        branchPageStore.replaceFromLegacy(
            noteId = noteId,
            branchId = branchId,
            pages = content.pages,
            strokes = content.strokes,
            images = content.images,
            mathWidgets = content.mathWidgets,
            pendingOperationCount = strokeBranchStore.readOperations(noteId, branchId).size,
        )
    }

    /** Reserve stroke and math IDs from every branch before a partially loaded document can accept new content. */
    private fun reservePersistedStrokeIdsLocked(noteId: Long, branches: List<NoteBranchMeta>) {
        val reserved = strokeIdsReservedForBranches.getOrPut(noteId) { ConcurrentHashMap.newKeySet() }
        val pending = branches.map(NoteBranchMeta::branchId).filterNot(reserved::contains)
        if (pending.isEmpty()) return
        val reservations = pending.mapNotNull { branchId ->
            try {
                persistedStrokeIdReservationLocked(noteId, branchId)
            } catch (damage: StorageCorruptionException) {
                // An unreadable branch must not keep the others from opening. It is left
                // unreserved: opening it, or any later reservation, reads it again first.
                android.util.Log.e(TAG, "Stroke IDs of an unreadable branch skipped noteId=$noteId branchId=$branchId", damage)
                null
            }
        }
        strokeManager.ensureNextIdAtLeast((reservations.maxOfOrNull(StrokeIdReservation::maximum) ?: 0) + 1)
        val manifests = reservations.mapNotNull { reservation -> reservation.manifest?.let { reservation.branchId to it } }.toMap()
        pending.forEach { branchId -> reservePersistedMathIdsLocked(noteId, branchId, manifests[branchId]) }
        reservations.filter(StrokeIdReservation::complete).forEach { reserved += it.branchId }
    }

    /**
     * New math widgets take IDs from a process-wide counter, which reading math moves past what it
     * read. A document reads its pages one at a time and saves only those, so a widget made before
     * every page was read could take the ID of one on a page not read yet; read the branch's math
     * once as it opens: every written page of [manifest], the page store as the stroke reservation
     * read it, else the legacy file (also when a pending batch is in it alone). A branch whose math
     * all has a page placement is settled for [placeMathOnPages]. This runs under the read lock, so
     * an unreadable file is only skipped, never set aside and replaced.
     */
    private fun reservePersistedMathIdsLocked(noteId: Long, branchId: String, manifest: PageStoreManifestSnapshot?) {
        try {
            val widgets = if (manifest != null) {
                manifest.pages.flatMap { page -> branchPageStore.readPageMathWidgets(noteId, branchId, manifest, page.pageId) }
            } else {
                branchMathEmbedStore.reserveWidgetIds(noteId, branchId)
            }
            if (widgets.none { it.pagePlacement == null }) mathPlacementSettledFor(noteId) += branchId
        } catch (failure: IOException) {
            android.util.Log.e(TAG, "Math IDs of an unreadable branch skipped noteId=$noteId branchId=$branchId", failure)
        }
    }

    /**
     * [complete] is false when IDs may exist above [maximum] that could not be read. [manifest] is
     * the page store's, when the IDs came from it alone: it then holds every widget too.
     */
    private class StrokeIdReservation(
        val branchId: String,
        val maximum: Int,
        val complete: Boolean,
        val manifest: PageStoreManifestSnapshot? = null,
    )

    /** The page store when it can be read or rebuilt, else the legacy strokes: both hold every ID. */
    private fun persistedStrokeIdReservationLocked(noteId: Long, branchId: String): StrokeIdReservation {
        if (!pageStoreReadyLocked(noteId, branchId, forRead = true)) {
            val legacyMaximum = strokeBranchStore.readMergedStrokeData(noteId, branchId).keys.maxOrNull() ?: 0
            return StrokeIdReservation(branchId, legacyMaximum, complete = true)
        }
        val manifest = try {
            withPageStoreRecoveryLocked(noteId, branchId) { branchPageStore.readManifest(noteId, branchId) }
        } catch (damage: StorageCorruptionException) {
            try {
                return StrokeIdReservation(
                    branchId,
                    strokeBranchStore.readMergedStrokeData(noteId, branchId).keys.maxOrNull() ?: 0,
                    complete = true,
                )
            } catch (legacyDamage: StorageCorruptionException) {
                damage.addSuppressed(legacyDamage)
                throw damage
            }
        }
        val maximum = manifest.strokePageIndex.keys.maxOrNull() ?: 0
        // A pending marker still there means its replay failed and the page store was served
        // without the last batch. That batch, with the newest IDs, is only in the legacy files; a
        // writer's replay publishes it later, and a new stroke or widget must not have taken its IDs
        // by then. So the math is read from the legacy file too (no manifest).
        if (!fileStore.branchPageLegacySyncFile(noteId, branchId).exists()) {
            return StrokeIdReservation(branchId, maximum, complete = true, manifest)
        }
        return try {
            val legacyMaximum = strokeBranchStore.readMergedStrokeData(noteId, branchId).keys.maxOrNull() ?: 0
            StrokeIdReservation(branchId, maxOf(maximum, legacyMaximum), complete = true)
        } catch (failure: IOException) {
            // Left unreserved, so the next reservation reads the legacy log again.
            android.util.Log.e(TAG, "Pending batch IDs unreadable noteId=$noteId branchId=$branchId", failure)
            StrokeIdReservation(branchId, maximum, complete = false)
        }
    }

    /** A page-store branch read under the note lock; [build] makes its ink without the lock. */
    private inner class AggregateRead(
        private val branchId: String,
        private val branches: List<NoteBranchMeta>,
        private val data: PageStoreAggregateData,
        private val mathWidgets: List<com.lavacrafter.notes.math.MathWidget>,
    ) {
        fun build(checkActive: () -> Unit): NoteLoadResult {
            val aggregate = branchPageStore.buildAggregate(data, checkActive)
            return NoteLoadResult(
                strokes = aggregate.strokes,
                mathWidgets = mathWidgets,
                pageContents = aggregate.manifest.pages,
                imageObjects = aggregate.imageObjects,
                noteBranches = branches,
                activeNoteBranchId = branchId,
                pendingOperationCount = aggregate.manifest.pendingOperationCount,
            )
        }
    }

    private fun readAggregateLocked(
        noteId: Long,
        branchId: String,
        branches: List<NoteBranchMeta>,
    ): AggregateRead {
        require(branches.any { it.branchId == branchId }) { "Unknown branch $branchId for note $noteId" }
        val data = branchPageStore.readAggregateData(noteId, branchId)
        strokeManager.ensureNextIdAtLeast((data.manifest.strokePageIndex.keys.maxOrNull() ?: 0) + 1)
        // Resolved here: the math source is read under the lock, with the page settings of the same read.
        val mathWidgets = sharedContentStore.resolveMathEmbeds(
            noteId,
            data.pages.flatMap(PageStoreReadPage::mathWidgets).distinctBy(com.lavacrafter.notes.math.MathWidget::id),
        )
        return AggregateRead(branchId, branches, data, mathWidgets)
    }

    /** A page as [BranchPageStore.readPageData] reads it, with its math resolved as the canvas shows it. */
    private fun readResolvedPageLocked(
        noteId: Long,
        branchId: String,
        manifest: PageStoreManifestSnapshot,
        pageId: Long,
    ): PageStoreReadPage {
        val page = branchPageStore.readPageData(noteId, branchId, manifest, pageId)
        val resolved = sharedContentStore.resolveMathEmbeds(noteId, page.mathWidgets)
            .filter { widget -> widget.isRenderableOnMainNote() && widget.matchesCanvasNotePage(page.page.pageIndex) }
        return page.withMathWidgets(resolved)
    }

    private suspend fun loadSessionPage(
        noteId: Long,
        branchId: String,
        manifest: NoteManifest,
        pageId: Long,
        reusable: List<Stroke>,
    ): DocumentPageSnapshot = withContext(Dispatchers.IO) {
        val loadContext = currentCoroutineContext()
        // The lock covers reading; the ink is built after it is released.
        val build: () -> DocumentPageSnapshot = mutexFor(noteId).readLocked {
            if (pageStoreReadyLocked(noteId, branchId, forRead = true)) {
                val data = withPageStoreRecoveryLocked(noteId, branchId) {
                    val stored = branchPageStore.readManifest(noteId, branchId)
                    require(stored.revision >= manifest.revision) {
                        "Page manifest revision moved backwards"
                    }
                    readResolvedPageLocked(noteId, branchId, stored, pageId)
                }
                ({ branchPageStore.buildPage(data, loadContext::ensureActive, reusable) })
            } else {
                val pageIndex = manifest.pages.firstOrNull { it.pageId == pageId }?.pageIndex
                    ?: throw IndexOutOfBoundsException("Unknown legacy pageId=$pageId")
                readLegacyPageLocked(
                    noteId,
                    branchId,
                    pageIndex,
                    branchStore.ensureBranches(noteId),
                )
            }
        }
        build()
    }

    /**
     * Preview input for the branch's first page, read under the note lock. Reuses page models an
     * open session already built for the same content revision; math is always re-read because
     * math-workspace edits skip the manifest. With no page the input is empty and renders Empty.
     * The returned build makes any ink still needed, without the lock.
     */
    private fun readPreviewInputLocked(
        noteId: Long,
        branchId: String,
        checkActive: () -> Unit = {},
    ): NotePreviewBuild {
        val manifest = branchPageStore.readManifest(noteId, branchId)
        val pageId = manifest.pages.minByOrNull(PageContentData::pageIndex)?.pageId
            ?: return { NotePreviewContent(emptyList(), emptyList()) }
        val reused = liveDocumentSessions[noteId].orEmpty().firstNotNullOfOrNull { session ->
            session.readyStrokesIfCurrent(branchId, pageId, manifest.effectiveContentRevision)
        }
        if (reused == null) {
            val data = readResolvedPageLocked(noteId, branchId, manifest, pageId)
            val reusable = retainedPageModels.peek(noteId, branchId, pageId).orEmpty()
            return {
                val page = branchPageStore.buildPage(data, checkActive, reusable)
                NotePreviewContent(strokes = page.strokes, pageContents = manifest.pages, mathWidgets = page.mathWidgets)
            }
        }
        checkActive()
        val page = manifest.pages.first { it.pageId == pageId }
        val math = sharedContentStore.resolveMathEmbeds(noteId, branchPageStore.readPageMathWidgets(noteId, branchId, manifest, pageId))
            .filter { widget -> widget.isRenderableOnMainNote() && widget.matchesCanvasNotePage(page.pageIndex) }
        return { NotePreviewContent(strokes = reused, pageContents = manifest.pages, mathWidgets = math) }
    }

    /** One legacy page, read under the note lock; the returned build makes the branch's ink. */
    private fun readLegacyPageLocked(
        noteId: Long,
        branchId: String,
        pageIndex: Int,
        branches: List<NoteBranchMeta>,
    ): () -> DocumentPageSnapshot {
        reservePersistedStrokeIdsLocked(noteId, branches)
        val read = documentLoader.loadData(noteId, branchId, branches)
        val page = read.pageContents.firstOrNull { it.pageIndex == pageIndex }
            ?: throw IndexOutOfBoundsException("Unknown legacy pageIndex=$pageIndex")
        return {
            val result = read.build()
            DocumentPageSnapshot(
                pageIndex = pageIndex,
                pageId = page.pageId,
                pageContent = page,
                strokes = result.strokes.filter { it.pageId == page.pageId },
                mathWidgets = result.mathWidgets.filter { it.isRenderableOnMainNote() && it.matchesCanvasNotePage(pageIndex) },
                imageObjects = result.imageObjects.filter { it.pageId == page.pageId },
            )
        }
    }

    private fun compactPageStoreAndCapturePreviewLocked(
        noteId: Long,
        branchId: String,
    ): PreviewCapture {
        // Legacy remains the recovery/copy source. Keep its append log bounded as well.
        val legacyCompaction = fileStore.branchLegacyCompactionFile(noteId, branchId)
        writeDurableMarker(legacyCompaction)
        try {
            strokeBranchStore.compactPersistedOperations(noteId, branchId)
        } catch (damage: StorageCorruptionException) {
            // Damage is only met while reading, before anything is written: the legacy files are
            // as they were, so the marker can go whatever happens next. Left in place, it would
            // make every later open restore the legacy strokes from a page store that cannot be
            // read in full, and fail the whole branch instead of one page.
            clearDurableMarker(legacyCompaction)
            // The repair writes the same snapshot a compaction would, from the other copy.
            if (!isLegacyStrokeFile(noteId, branchId, damage.file)) throw damage
            if (!repairLegacyStrokesFromPageStoreLocked(noteId, branchId, damage)) {
                // Both copies are damaged. The legacy log stays as it is; the page store's
                // readable shards still compact below.
                android.util.Log.e(TAG, "Legacy compaction skipped noteId=$noteId branchId=$branchId", damage)
            }
        }
        clearDurableMarker(legacyCompaction)
        val compaction = withPageStoreRecoveryLocked(noteId, branchId) { branchPageStore.compact(noteId, branchId) }
        // Damaged shards were skipped, the rest compacted. The legacy files were just read in
        // full, so they can usually replace the damaged shards now; if not, the pages stay Failed
        // and the compaction that did happen still counts.
        compaction.skipped.firstOrNull()?.let { damage -> tryRebuildPageStoreFromLegacyLocked(noteId, branchId, damage) }
        val build = try {
            withPageStoreRecoveryLocked(noteId, branchId) { readPreviewInputLocked(noteId, branchId) }
        } catch (damage: StorageCorruptionException) {
            // The first page is one of those Failed pages. Only the preview is lost: throwing would
            // tell the caller the compaction failed, and it would compact again straight away.
            if (!isPageStoreFile(noteId, branchId, damage.file)) throw damage
            android.util.Log.e(TAG, "Preview page unreadable after compaction noteId=$noteId branchId=$branchId", damage)
            return capturePreviewLocked(noteId, branchId, "page-stream compaction") { throw damage }
        }
        return capturePreviewLocked(noteId, branchId, "page-stream compaction") { build }
    }

    private fun PageStoreManifestSnapshot.toNoteManifest(
        noteId: Long,
        branches: List<NoteBranchMeta>,
    ): NoteManifest = NoteManifest(
        noteId = noteId,
        branchId = branchId,
        revision = revision,
        pages = pages,
        noteBranches = branches,
        pendingOperationCount = pendingOperationCount,
        contentRevision = effectiveContentRevision,
    )

}
