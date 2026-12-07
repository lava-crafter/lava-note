// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.performance.PageDemandProbe
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** L0 metadata. Page IDs are authoritative; pageIndex is only the current manifest order. */
data class NoteManifest(
    val noteId: Long,
    val branchId: String,
    val revision: Long,
    val pages: List<PageContentData>,
    val noteBranches: List<NoteBranchMeta>,
    val pendingOperationCount: Int,
    /** Last revision that changed page content; storage-only rewrites such as compaction keep it. */
    val contentRevision: Long = revision,
)

sealed interface DocumentPageState {
    data object Unloaded : DocumentPageState
    data class Loading(val demandRevision: Long) : DocumentPageState
    data class Ready(
        val snapshot: DocumentPageSnapshot,
        val estimatedBytes: Long,
        val lastAccessSequence: Long,
    ) : DocumentPageState
    /**
     * The page could not be loaded. Other pages are unaffected. A [StorageCorruptionException]
     * is not retried until the manifest's content revision changes, e.g. after the repository
     * rebuilt the damaged shard; any other exception is retried by the next demand. An [Error]
     * is never recorded here: it propagates and leaves the page unloaded.
     */
    data class Failed(val cause: Throwable, val demandRevision: Long) : DocumentPageState
}

enum class DocumentPagePinReason {
    Visible,
    Editing,
    Selection,
    DirtyJournal,
    UndoRedo,
    Export,
    LoadJob,
}

enum class DocumentViewportMotion {
    Settled,
    SlowPan,
    FastFling,
    Pinch,
    PowerSaver,
    Background,
}

data class DocumentPageDemand(
    val ownerId: String,
    val visiblePageIds: Set<Long>,
    val predictedLandingPageIds: Set<Long> = emptySet(),
    val motion: DocumentViewportMotion = DocumentViewportMotion.Settled,
    val pins: Map<DocumentPagePinReason, Set<Long>> = emptyMap(),
    val adjacentPageCount: Int = 1,
)

data class DocumentMaterialization(
    val manifest: NoteManifest,
    val readyPages: List<DocumentPageSnapshot>,
    val states: Map<Long, DocumentPageState>,
    val evictedPageIds: Set<Long> = emptySet(),
)

interface DocumentSession : Closeable {
    suspend fun manifest(refresh: Boolean = false): NoteManifest
    /**
     * Loads what [demand] needs. A page that cannot be loaded is reported as
     * [DocumentPageState.Failed] in the result rather than thrown; only a manifest that cannot be
     * read, or a closed session, throws.
     */
    suspend fun updateDemand(demand: DocumentPageDemand): DocumentMaterialization
    suspend fun removeDemand(ownerId: String): DocumentMaterialization
    suspend fun loadPagesForAggregate(pageIds: Set<Long>): List<DocumentPageSnapshot>
    /** Reloads resolved math from storage without replacing cached ink or images. */
    suspend fun refreshMathWidgets(pageIds: Set<Long>): List<DocumentPageSnapshot>
    suspend fun evictUnpinned(): Set<Long>
    fun pageStates(): Map<Long, DocumentPageState>
    /** True when demanding [pageIds] now would read no storage: each is ready or warm for an unwritten note. */
    fun servesFromMemory(pageIds: Set<Long>): Boolean = false
    fun estimatedMaterializedBytes(): Long
    /** Close after the note left the workspace; page models may be kept for a reopen. */
    fun closeRetainingPageModels() = close()
}

internal class DocumentSessionClosedException(val cancelledInFlight: Boolean = false) :
    CancellationException("DocumentSession is closed")

/**
 * One instance is retained per note/branch and shared by every pane. It merges owner demands,
 * keeps explicit page states and never evicts a demanded or pinned page to satisfy its soft cap.
 */
internal class PageBackedDocumentSession(
    private val noteId: Long,
    private val branchId: String,
    private val manifestLoader: suspend () -> NoteManifest,
    private val pageLoader: suspend (NoteManifest, Long) -> DocumentPageSnapshot,
    private val maxMaterializedBytes: Long = defaultDocumentMaterializedBytes(),
    private val mathWidgetLoader: (suspend (NoteManifest, Long) -> List<MathWidget>)? = null,
    private val onClosed: (PageBackedDocumentSession) -> Unit = {},
    private val onRetainPageModels: (List<DocumentPageSnapshot>) -> Unit = {},
    /** Page models a closed session of this note retained, offered to a first load. */
    private val retainedPageStrokes: (Long) -> List<Stroke>? = { null },
    /** Reload after a content change, reusing strokes the page's previous snapshot held. */
    private val pageReloader: (suspend (NoteManifest, Long, List<Stroke>) -> DocumentPageSnapshot)? = null,
    /** Moves on every possible write to this note; without it each demand re-reads the manifest. */
    private val writeGeneration: (() -> Long)? = null,
    /** Stroke changes of this branch that are not on disk yet; what a demand returns includes them. */
    private val readUnsavedStrokes: () -> UnsavedStrokes.Read? = { null },
) : DocumentSession {
    private val mutex = Mutex()
    // close() is synchronous and may race a suspending loader holding mutex.
    // Only publication is locked here; never hold this monitor across I/O.
    private val retirementLock = Any()
    private val activeOperations = linkedSetOf<Job>()
    private val demands = ConcurrentHashMap<String, DocumentPageDemand>()
    private val states = ConcurrentHashMap<Long, DocumentPageState>()
    // Strokes of pages invalidated by a content change, offered to their next reload only.
    private val retiredPageStrokes = ConcurrentHashMap<Long, List<Stroke>>()
    // Models of pages that left every demand, eldest first, so returning to a page skips storage.
    // Never published to panes. Guarded by retirementLock.
    private val warmPages = LinkedHashMap<Long, WarmPage>()
    @Volatile private var currentManifest: NoteManifest? = null
    // Write generation read just before currentManifest was loaded.
    @Volatile private var manifestGeneration: Long? = null
    private var demandRevision = 0L
    private var accessSequence = 0L
    @Volatile private var closed = false


    override suspend fun manifest(refresh: Boolean): NoteManifest = whileOpen { mutex.withLock {
        checkOpen()
        loadManifestLocked(refresh)
    } }

    override suspend fun updateDemand(demand: DocumentPageDemand): DocumentMaterialization = whileOpen { mutex.withLock {
        val probe = currentCoroutineContext()[PageDemandProbe]
        probe?.stage("session-locked")
        checkOpen()
        readUnsavedStrokes().use { unsavedRead ->
            val materialized = materializeDemandLocked(demand, probe)
            val unsaved = unsavedRead?.changes().orEmpty()
            if (unsaved.isEmpty()) materialized
            else materialized.copy(readyPages = materialized.readyPages.map { it.withUnsaved(unsaved) })
        }
    } }

    private suspend fun materializeDemandLocked(demand: DocumentPageDemand, probe: PageDemandProbe?): DocumentMaterialization {
        publishIfOpen { demands[demand.ownerId] = demand }
        demandRevision += 1L
        // Only a write changes the manifest, so navigation keeps the one already read.
        val unwritten = manifestGeneration != null && writeGeneration?.invoke() == manifestGeneration
        val manifest = loadManifestLocked(refresh = !unwritten)
        probe?.stage(if (unwritten) "manifest-cached" else "manifest-loaded")
        return materializeLocked(manifest)
    }

    override suspend fun removeDemand(ownerId: String): DocumentMaterialization = whileOpen { mutex.withLock {
        checkOpen()
        publishIfOpen { demands.remove(ownerId) }
        demandRevision += 1L
        materializeLocked(loadManifestLocked(refresh = false))
    } }

    override suspend fun loadPagesForAggregate(pageIds: Set<Long>): List<DocumentPageSnapshot> = whileOpen { mutex.withLock {
        checkOpen()
        val manifest = loadManifestLocked(refresh = false)
        val validIds = manifest.pages.asSequence().map(PageContentData::pageId).filter(pageIds::contains).toList()
        validIds.map { pageId ->
            val ready = states[pageId] as? DocumentPageState.Ready
            (ready?.snapshot ?: pageLoader(manifest, pageId)).also { checkOpen() }
        }
    } }

    override suspend fun refreshMathWidgets(pageIds: Set<Long>): List<DocumentPageSnapshot> = whileOpen { mutex.withLock {
        checkOpen()
        val manifest = loadManifestLocked(refresh = false)
        val validIds = manifest.pages.map(PageContentData::pageId).filter(pageIds::contains)
        val reloadedPages = validIds.map { pageId ->
            val ready = states[pageId] as? DocumentPageState.Ready
            val mathLoader = mathWidgetLoader
            val reloaded = if (ready != null && mathLoader != null) {
                val widgets = try {
                    mathLoader(manifest, pageId)
                } catch (failure: IOException) {
                    // One page's unreadable math must not keep the others from refreshing.
                    // It keeps the math it shows; the repository logged the damage and the rebuild.
                    ready.snapshot.mathWidgets
                }
                ready.snapshot.copy(mathWidgets = widgets)
            } else {
                pageLoader(manifest, pageId)
            }
            reloaded.also {
                checkOpen()
                if (reloaded.pageId != pageId) {
                    throw IOException("Page loader returned ${reloaded.pageId} for requested page $pageId")
                }
            }
        }
        publishIfOpen {
            // Math-workspace edits skip the manifest, so a warm page's math may be stale.
            warmPages.clear()
            reloadedPages.map { reloaded ->
                val ready = states[reloaded.pageId] as? DocumentPageState.Ready
                if (ready == null) {
                    reloaded
                } else {
                    // A math-only refresh must not discard ink/images from the retained page snapshot.
                    val refreshed = ready.snapshot.copy(mathWidgets = reloaded.mathWidgets)
                    states[reloaded.pageId] = ready.copy(snapshot = refreshed, estimatedBytes = estimatePageBytes(refreshed))
                    refreshed
                }
            }
        }
    } }

    override suspend fun evictUnpinned(): Set<Long> = whileOpen { mutex.withLock {
        checkOpen()
        val protected = protectedPageIds(loadManifestLocked(refresh = false))
        val evicted = states.entries
            .filter { (pageId, state) -> state is DocumentPageState.Ready && pageId !in protected }
            .mapTo(linkedSetOf()) { it.key }
        publishIfOpen {
            evicted.forEach { states[it] = DocumentPageState.Unloaded }
            warmPages.clear()
        }
        evicted
    } }

    override fun pageStates(): Map<Long, DocumentPageState> = states.toMap()

    override fun servesFromMemory(pageIds: Set<Long>): Boolean = synchronized(retirementLock) {
        val manifest = currentManifest ?: return false
        // Without an unmoved generation the next demand re-reads the manifest, which may retire them.
        val generation = writeGeneration ?: return false
        if (closed || manifestGeneration == null || generation() != manifestGeneration) return false
        pageIds.all { pageId ->
            states[pageId] is DocumentPageState.Ready ||
                warmPages[pageId]?.contentRevision == manifest.contentRevision
        }
    }

    /**
     * Strokes of a ready page built for exactly [contentRevision], or null. Lets derived work such
     * as previews reuse the shared page models instead of rebuilding them from storage.
     */
    fun readyStrokesIfCurrent(branchId: String, pageId: Long, contentRevision: Long): List<Stroke>? =
        synchronized(retirementLock) {
            if (closed || branchId != this.branchId) return null
            if (currentManifest?.contentRevision != contentRevision) return null
            (states[pageId] as? DocumentPageState.Ready)?.snapshot?.strokes
        }

    override fun estimatedMaterializedBytes(): Long =
        readyBytes() + synchronized(retirementLock) { warmPages.values.sumOf(WarmPage::estimatedBytes) }

    private fun readyBytes(): Long =
        states.values.sumOf { (it as? DocumentPageState.Ready)?.estimatedBytes ?: 0L }

    override fun closeRetainingPageModels() {
        val ready = synchronized(retirementLock) {
            if (closed) emptyList()
            else states.values.mapNotNull { (it as? DocumentPageState.Ready)?.snapshot }
        }
        close()
        if (ready.isNotEmpty()) onRetainPageModels(ready)
    }

    override fun close() {
        val cancel = synchronized(retirementLock) {
            closed = true
            states.clear()
            retiredPageStrokes.clear()
            warmPages.clear()
            demands.clear()
            currentManifest = null
            manifestGeneration = null
            activeOperations.toList()
        }
        // Cancel only session-owned children, never the consumer's scope or under our lock.
        cancel.forEach { it.cancel(DocumentSessionClosedException(cancelledInFlight = true)) }
        onClosed(this)
    }

    private suspend fun <T> whileOpen(block: suspend () -> T): T {
        val result = coroutineScope {
            val operation = currentCoroutineContext().job
            synchronized(retirementLock) {
                checkOpen(cancelledInFlight = false)
                activeOperations += operation
            }
            try {
                Result.success(block())
            } catch (failure: Throwable) {
                if (failure is CancellationException) throw failure
                // Keep original loader failure identity; coroutine recovery may otherwise copy it.
                Result.failure(failure)
            } finally {
                synchronized(retirementLock) { activeOperations -= operation }
            }
        }
        return result.getOrThrow()
    }

    private inline fun <T> publishIfOpen(block: () -> T): T = synchronized(retirementLock) {
        checkOpen()
        block()
    }

    private suspend fun loadManifestLocked(refresh: Boolean): NoteManifest {
        if (!refresh) currentManifest?.let { return it }
        val previous = currentManifest
        // Read first: a write landing during the load moves it on, so the next demand re-reads.
        val generation = writeGeneration?.invoke()
        val loaded = manifestLoader()
        require(loaded.noteId == noteId && loaded.branchId == branchId)
        publishIfOpen {
            currentManifest = loaded
            manifestGeneration = generation
            val validIds = loaded.pages.mapTo(hashSetOf(), PageContentData::pageId)
            states.keys.retainAll(validIds)
            warmPages.keys.retainAll(validIds)
            if (previous != null && previous.contentRevision != loaded.contentRevision) {
                states.replaceAll { pageId, state ->
                    if (state is DocumentPageState.Ready) retiredPageStrokes[pageId] = state.snapshot.strokes
                    if (state is DocumentPageState.Ready || state is DocumentPageState.Failed) {
                        DocumentPageState.Unloaded
                    } else {
                        state
                    }
                }
            }
            loaded.pages.forEach { states.putIfAbsent(it.pageId, DocumentPageState.Unloaded) }
        }
        return loaded
    }

    private suspend fun materializeLocked(manifest: NoteManifest): DocumentMaterialization {
        val protected = protectedPageIds(manifest)
        val revision = demandRevision
        val probe = currentCoroutineContext()[PageDemandProbe]
        protected.forEach { pageId ->
            val alreadyReady = publishIfOpen {
                (states[pageId] as? DocumentPageState.Ready)?.also { ready ->
                    states[pageId] = ready.copy(lastAccessSequence = ++accessSequence)
                } != null
            }
            if (alreadyReady) return@forEach
            // Damage reads the same way on every demand until something is written; anything else
            // (an I/O error, a race with a write) may not, so the next demand tries it again.
            if ((states[pageId] as? DocumentPageState.Failed)?.cause is StorageCorruptionException) return@forEach
            val loadStartedAt = probe?.now()
            val warm = publishIfOpen {
                warmPages.remove(pageId)?.also { warm ->
                    // Ready pages are trusted for one content revision; a warm page is no different.
                    if (warm.contentRevision == manifest.contentRevision) {
                        states[pageId] = DocumentPageState.Ready(warm.snapshot, warm.estimatedBytes, ++accessSequence)
                    }
                }
            }
            if (warm != null && warm.contentRevision == manifest.contentRevision) {
                if (loadStartedAt != null) probe.pageLoaded(pageId, loadStartedAt, "warm", warm.estimatedBytes)
                return@forEach
            }
            publishIfOpen { states[pageId] = DocumentPageState.Loading(revision) }
            val reusable = retiredPageStrokes.remove(pageId) ?: warm?.snapshot?.strokes ?: retainedPageStrokes(pageId)
            try {
                val reloader = pageReloader
                val snapshot = if (reusable != null && reloader != null) {
                    reloader(manifest, pageId, reusable)
                } else {
                    pageLoader(manifest, pageId)
                }
                val estimatedBytes = estimatePageBytes(snapshot)
                if (loadStartedAt != null) {
                    probe.pageLoaded(pageId, loadStartedAt, if (reusable != null) "reused-strokes" else "storage", estimatedBytes)
                }
                if (snapshot.pageId != pageId) {
                    throw IOException("Page loader returned ${snapshot.pageId} for requested page $pageId")
                }
                publishIfOpen {
                    states[pageId] = DocumentPageState.Ready(
                        snapshot = snapshot,
                        estimatedBytes = estimatedBytes,
                        lastAccessSequence = ++accessSequence,
                    )
                }
            } catch (failure: Throwable) {
                // Out of memory and the like say nothing about the page: it is not marked Failed.
                if (failure is CancellationException || failure is Error) {
                    synchronized(retirementLock) {
                        if (!closed) {
                            states[pageId] = DocumentPageState.Unloaded
                            // A superseded reload (e.g. the next edit) still deserves the pool.
                            if (reusable != null) retiredPageStrokes.putIfAbsent(pageId, reusable)
                        }
                    }
                    throw failure
                }
                // One unreadable page must not take the document down with it: record it and
                // go on with the others. Panes show a placeholder and refuse input for it. The
                // repository logs the damage and any rebuild attempt; the state keeps the cause.
                publishIfOpen { states[pageId] = DocumentPageState.Failed(failure, revision) }
            }
        }

        // Retired strokes of pages nobody demands now would only delay their release.
        retiredPageStrokes.clear()
        val evicted = linkedSetOf<Long>()
        val (warmBytes, readyBytes) = publishIfOpen {
            states.entries
                .filter { (pageId, state) -> state is DocumentPageState.Ready && pageId !in protected }
                .sortedBy { (_, state) -> (state as DocumentPageState.Ready).lastAccessSequence }
                .forEach { (pageId, state) ->
                    state as DocumentPageState.Ready
                    states[pageId] = DocumentPageState.Unloaded
                    warmPages[pageId] = WarmPage(state.snapshot, state.estimatedBytes, manifest.contentRevision)
                    evicted += pageId
                }
            // A hidden workspace keeps only what its panes show.
            if (demands.values.all { it.motion == DocumentViewportMotion.Background }) warmPages.clear()

            // The cap is soft for protected demand: visible/pinned pages are never silently
            // degraded. Warm pages only use what is left, least recently shown first out.
            val readyBytes = readyBytes()
            var warmBytes = warmPages.values.sumOf(WarmPage::estimatedBytes)
            val eldest = warmPages.values.iterator()
            while (warmBytes > maxMaterializedBytes - readyBytes && eldest.hasNext()) {
                warmBytes -= eldest.next().estimatedBytes
                eldest.remove()
            }
            warmBytes to readyBytes
        }
        probe?.retained(publishIfOpen { warmPages.keys.toList() }, warmBytes, readyBytes)
        return publishIfOpen { snapshot(manifest, evicted) }
    }

    private fun protectedPageIds(manifest: NoteManifest): Set<Long> {
        val ordered = manifest.pages.sortedBy(PageContentData::pageIndex)
        val indexById = ordered.mapIndexed { index, page -> page.pageId to index }.toMap()
        val result = linkedSetOf<Long>()
        fun neighbours(pageIds: Set<Long>, distance: Int): List<Long> = pageIds.flatMap { pageId ->
            val index = indexById.getValue(pageId)
            (1..distance.coerceAtLeast(0)).flatMap { step ->
                listOfNotNull(ordered.getOrNull(index - step)?.pageId, ordered.getOrNull(index + step)?.pageId)
            }
        }
        demands.values.forEach { demand ->
            val visible = demand.visiblePageIds.filterTo(linkedSetOf(), indexById::containsKey)
            when (demand.motion) {
                DocumentViewportMotion.Settled, DocumentViewportMotion.SlowPan -> {
                    result += visible
                    result += neighbours(visible, demand.adjacentPageCount)
                }
                DocumentViewportMotion.FastFling -> {
                    val landing = demand.predictedLandingPageIds.ifEmpty { visible }
                    result += landing
                    // A brief fast pass (a pan's first sample) must not unpublish neighbours a pane
                    // already has. A neighbour still warm costs no read, so it is shown again before
                    // it scrolls in rather than one frame after; the pass still loads none from storage.
                    neighbours(landing.filterTo(linkedSetOf(), indexById::containsKey), demand.adjacentPageCount)
                        .filterTo(result) { states[it] is DocumentPageState.Ready || isWarmCurrent(it, manifest) }
                }
                DocumentViewportMotion.Pinch -> {
                    result += visible
                    states.filterValues { it is DocumentPageState.Ready }.keys.forEach(result::add)
                }
                DocumentViewportMotion.PowerSaver -> result += visible
                // A hidden pane keeps the page models it already shows, so returning needs no
                // reload, and it loads nothing new.
                DocumentViewportMotion.Background ->
                    visible.filterTo(result) { states[it] is DocumentPageState.Ready }
            }
            demand.pins.values.forEach { pinned ->
                pinned.filterTo(result, indexById::containsKey)
            }
        }
        return result
    }

    private fun isWarmCurrent(pageId: Long, manifest: NoteManifest): Boolean = synchronized(retirementLock) {
        warmPages[pageId]?.contentRevision == manifest.contentRevision
    }

    private fun snapshot(manifest: NoteManifest, evicted: Set<Long>): DocumentMaterialization {
        val readyById = states.mapNotNull { (pageId, state) ->
            (state as? DocumentPageState.Ready)?.snapshot?.let { pageId to it }
        }.toMap()
        return DocumentMaterialization(
            manifest = manifest,
            readyPages = manifest.pages.mapNotNull { readyById[it.pageId] },
            states = states.toMap(),
            evictedPageIds = evicted,
        )
    }

    private fun checkOpen(cancelledInFlight: Boolean = true) {
        if (closed) throw DocumentSessionClosedException(cancelledInFlight)
    }

    /** Valid as a page only for [contentRevision]; after a content change its strokes are a reuse offer. */
    private class WarmPage(val snapshot: DocumentPageSnapshot, val estimatedBytes: Long, val contentRevision: Long)
}

internal fun estimatePageBytes(page: DocumentPageSnapshot): Long {
    val strokeBytes = page.strokes.sumOf { stroke ->
        160L + stroke.points.size.toLong() * 32L
    }
    return 512L + strokeBytes + page.mathWidgets.size * 1_024L + page.imageObjects.size * 512L
}

internal fun defaultDocumentMaterializedBytes(): Long =
    (Runtime.getRuntime().maxMemory() / 10L).coerceIn(16L * 1024L * 1024L, 128L * 1024L * 1024L)
