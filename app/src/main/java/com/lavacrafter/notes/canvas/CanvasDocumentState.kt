// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteBranchContent
import com.lavacrafter.notes.data.NoteBranchMeta
import com.lavacrafter.notes.data.NoteLoadResult
import com.lavacrafter.notes.data.DocumentMaterialization
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DocumentPageState
import com.lavacrafter.notes.data.NoteManifest
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.toSnapshot
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.isRenderableOnMainNote
import com.lavacrafter.notes.math.matchesCanvasNotePage
import com.lavacrafter.notes.math.notePageIndexForCanvas
import com.lavacrafter.notes.math.placedAt
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import com.lavacrafter.notes.math.resolveMathEmbedWidgets
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.canvas.pdf.CanvasPdfExportSnapshot
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.hasSameStoredContentAs
import com.lavacrafter.notes.performance.CanvasPerformanceMetrics
import java.util.RandomAccess

@Stable
internal class CanvasDocumentState(initialActiveBranchId: String = DEFAULT_NOTE_BRANCH_ID) {
    var sceneContentRevision by mutableLongStateOf(0L)
        private set

    val drawingData = DrawingData(onContentChanged = ::bumpSceneContentRevision)
    val mathWidgets: MutableList<MathWidget> = sceneRevisionStateListOf(::bumpSceneContentRevision)
    val pageContents: MutableList<PageContentData> = sceneRevisionStateListOf(::bumpSceneContentRevision)
    val imageObjects: MutableList<ImageObjectData> = sceneRevisionStateListOf(::bumpSceneContentRevision)
    /**
     * The note's image ID counter when this document loaded, then moved past every ID handed out
     * here. [imageObjects] holds only ready pages, so its maximum alone can repeat an
     * image ID on a page that is not loaded, or one an undo can still restore.
     */
    var imageObjectIdFloor: Long = 0L

    /**
     * Never lowers the floor: a kept document may have handed out IDs that no save has recorded yet,
     * and storage may have handed out IDs (page copy, import) that this document has not loaded.
     */
    fun raiseImageObjectIdFloor(next: Long) {
        imageObjectIdFloor = maxOf(imageObjectIdFloor, next)
    }

    fun allocateImageObjectId(): Long {
        val maximum = imageObjects.maxOfOrNull(ImageObjectData::id) ?: 0L
        if (maximum == Long.MAX_VALUE) {
            return generateSequence(1L) { it + 1L }.first { candidate -> imageObjects.none { it.id == candidate } }
        }
        return maxOf(imageObjectIdFloor, maximum + 1L).also { imageObjectIdFloor = it + 1L }
    }
    val noteBranches = mutableStateListOf<NoteBranchMeta>()
    private var activeNoteBranchIdState by mutableStateOf(initialActiveBranchId)
    var activeNoteBranchId: String
        get() = activeNoteBranchIdState
        private set(value) {
            if (activeNoteBranchIdState == value) return
            activeNoteBranchIdState = value
            bumpSceneContentRevision()
        }
    var layoutRevision by mutableIntStateOf(0)
        private set
    private val loadedPageIds = linkedSetOf<Long>()

    /**
     * Pages the document session could not load. Panes draw a placeholder over them and
     * refuse input on them, so nothing is written to a page whose stored content is not shown.
     */
    var failedPageIds by mutableStateOf<Set<Long>>(emptySet())
        private set

    /**
     * The session's last manifest read failed, so no page can be saved right now: every write
     * reads that manifest first. Loaded pages stay shown but take no input until a demand succeeds.
     */
    var manifestUnreadable by mutableStateOf(false)
        private set
    private var lastMaterializedManifest: NoteManifest? = null
    private var lastMaterializedSnapshots: List<DocumentPageSnapshot> = emptyList()

    /**
     * The canvas gap between pages. Math widgets are kept in document coordinates of the page layout
     * these pages and this gap give, and are moved with their page whenever that layout changes.
     */
    var pageGapPx: Float = 0f
        set(value) {
            if (field == value) return
            field = value
            placeMathWidgets()
        }

    /**
     * Counts loads that brought math saved in document coordinates (by an older version). Such math
     * is written again, relative to its page, so it no longer depends on the page layout.
     */
    var mathBoundsMigrationRequests by mutableIntStateOf(0)
        private set

    private var pageOriginsKey: Pair<List<Triple<Long, Float, Float>>, Float>? = null
    private var pageOrigins: Map<Long, Pair<Float, Float>> = emptyMap()

    /** Page ID to the top-left corner of the page in document coordinates, as the canvas lays [pages] out. */
    private fun pageOriginsFor(pages: List<PageContentData>): Map<Long, Pair<Float, Float>> {
        val key = pages.map { Triple(it.pageId, it.pageSize.width, it.pageSize.height) } to pageGapPx
        if (key == pageOriginsKey) return pageOrigins
        val layout = PageLayout.build(
            pageContents = pages,
            defaultPageWidthPx = 1f,
            defaultPageHeightPx = 1f,
            pageGapPx = pageGapPx,
            minimumPageCount = 0,
        )
        return layout.orderedPageSpecs().associate { spec -> spec.pageId to (layout.pageLeft(spec) to spec.topPx) }
            .also {
                pageOriginsKey = key
                pageOrigins = it
            }
    }

    private fun MathWidget.placedOn(pages: List<PageContentData>, origins: Map<Long, Pair<Float, Float>>): MathWidget {
        if (!isRenderableOnMainNote()) return this
        val pageId = notePageId ?: notePageIndexForCanvas()?.let { pages.getOrNull(it)?.pageId } ?: return this
        val (originX, originY) = origins[pageId] ?: return this
        return placedAt(originX, originY)
    }

    private fun placedOn(widgets: List<MathWidget>, pages: List<PageContentData>): List<MathWidget> {
        val origins = pageOriginsFor(pages)
        return widgets.map { it.placedOn(pages, origins) }
    }

    /** Puts every math widget at its page's place in the current layout. */
    fun placeMathWidgets() {
        val pages = pageContents.toList()
        val origins = pageOriginsFor(pages)
        for (index in mathWidgets.indices) {
            val widget = mathWidgets[index]
            val placed = widget.placedOn(pages, origins)
            if (placed !== widget) mathWidgets[index] = placed
        }
    }

    private fun requestMathBoundsMigrationIfNeeded(loaded: List<MathWidget>) {
        if (loaded.any { it.pagePlacement == null && it.isRenderableOnMainNote() }) mathBoundsMigrationRequests += 1
    }

    private fun invalidateMaterializationFingerprint() {
        lastMaterializedManifest = null
        lastMaterializedSnapshots = emptyList()
    }

    /** [source]/[detail] are measurement evidence only, recorded while a trace is armed. */
    fun bumpLayoutRevision(source: String = "external", detail: Map<String, Any?>? = null) {
        placeMathWidgets()
        layoutRevision += 1
        bumpSceneContentRevision()
        CanvasPerformanceMetrics.measurement?.layoutRevisionBumped(System.identityHashCode(this), layoutRevision, source, detail)
    }

    private fun bumpSceneContentRevision() {
        sceneContentRevision += 1L
    }

    fun clearForReload() {
        invalidateMaterializationFingerprint()
        synchronized(drawingData.lock) {
            drawingData.strokes.clear()
        }
        mathWidgets.clear()
        pageContents.clear()
        imageObjects.clear()
        noteBranches.clear()
        loadedPageIds.clear()
        failedPageIds = emptySet()
        manifestUnreadable = false
        activeNoteBranchId = DEFAULT_NOTE_BRANCH_ID
        bumpLayoutRevision("clear-for-reload")
    }

    fun applyLoadResult(result: NoteLoadResult) {
        invalidateMaterializationFingerprint()
        synchronized(drawingData.lock) {
            drawingData.strokes.replaceAll(result.strokes)
        }
        requestMathBoundsMigrationIfNeeded(result.mathWidgets)
        mathWidgets.clear()
        mathWidgets.addAll(result.mathWidgets)
        pageContents.clear()
        pageContents.addAll(result.pageContents)
        imageObjects.clear()
        imageObjects.addAll(result.imageObjects)
        noteBranches.clear()
        noteBranches.addAll(result.noteBranches)
        loadedPageIds.clear()
        loadedPageIds.addAll(result.pageContents.map(PageContentData::pageId))
        failedPageIds = emptySet()
        manifestUnreadable = false
        activeNoteBranchId = result.activeNoteBranchId
        bumpLayoutRevision("apply-load-result")
    }

    /**
     * A page operation's result, applied without reloading the note. [pages] is the new page
     * list; [removedPageId] is a page that left it, whose content goes too. Content that stays is
     * moved to its page's new index, as the page store's reads would deliver it, because the scene
     * places ink, images and math by index. Pages that are new or not loaded come through the
     * page demand as usual.
     */
    fun applyPageOperation(pages: List<PageContentData>, removedPageId: Long?) {
        val indexById = pages.associate { it.pageId to it.pageIndex }
        fun keeps(pageId: Long) = pageId != removedPageId || pageId <= 0L
        fun Stroke.reindexed(): Stroke = indexById[pageId]?.takeIf { pageId > 0L && it != pageIndex }
            ?.let { copy(pageIndex = it) } ?: this
        fun ImageObjectData.reindexed(): ImageObjectData = indexById[pageId]?.takeIf { pageId > 0L && it != pageIndex }
            ?.let { copy(pageIndex = it) } ?: this
        fun MathWidget.reindexed(): MathWidget = notePageId?.let(indexById::get)
            ?.let(::notePageIndexToStoredMathPageIndex)?.takeIf { it != pageIndex }
            ?.let { copy(pageIndex = it) } ?: this
        synchronized(drawingData.lock) {
            drawingData.strokes.replaceAll(drawingData.strokes.filter { keeps(it.pageId) }.map { it.reindexed() })
        }
        val nextMath = mathWidgets.filter { widget -> widget.notePageId?.let(::keeps) ?: true }.map { it.reindexed() }
        if (nextMath != mathWidgets) {
            mathWidgets.clear()
            mathWidgets.addAll(nextMath)
        }
        val nextImages = imageObjects.filter { keeps(it.pageId) }.map { it.reindexed() }
        if (nextImages != imageObjects) {
            imageObjects.clear()
            imageObjects.addAll(nextImages)
        }
        pageContents.clear()
        pageContents.addAll(pages)
        if (removedPageId != null) {
            loadedPageIds.remove(removedPageId)
            if (removedPageId in failedPageIds) failedPageIds = failedPageIds - removedPageId
        }
        // The snapshots are what changedMathPageIds compares against: keep them in step.
        lastMaterializedSnapshots = lastMaterializedSnapshots.filter { it.pageId != removedPageId }.map { snapshot ->
            val index = indexById[snapshot.pageId] ?: return@map snapshot
            if (index == snapshot.pageIndex) snapshot
            else snapshot.copy(
                pageIndex = index,
                pageContent = pages.first { it.pageId == snapshot.pageId },
                strokes = snapshot.strokes.map { it.reindexed() },
                mathWidgets = snapshot.mathWidgets.map { it.reindexed() },
                imageObjects = snapshot.imageObjects.map { it.reindexed() },
            )
        }
        bumpLayoutRevision("apply-page-operation")
    }

    fun applyNoteBranchContent(
        content: NoteBranchContent,
        branches: List<NoteBranchMeta>,
    ) {
        invalidateMaterializationFingerprint()
        synchronized(drawingData.lock) {
            drawingData.strokes.replaceAll(content.strokes)
        }
        requestMathBoundsMigrationIfNeeded(content.mathWidgets)
        mathWidgets.clear()
        mathWidgets.addAll(content.mathWidgets)
        pageContents.clear()
        pageContents.addAll(content.pageContents)
        imageObjects.clear()
        imageObjects.addAll(content.imageObjects)
        noteBranches.clear()
        noteBranches.addAll(branches)
        loadedPageIds.clear()
        loadedPageIds.addAll(content.pageContents.map(PageContentData::pageId))
        failedPageIds = emptySet()
        manifestUnreadable = false
        activeNoteBranchId = content.branchId
        bumpLayoutRevision("apply-note-branch-content")
    }

    fun applyNoteBranches(branches: List<NoteBranchMeta>) {
        noteBranches.clear()
        noteBranches.addAll(branches)
        activeNoteBranchId = branches.firstOrNull { it.isActive }?.branchId ?: DEFAULT_NOTE_BRANCH_ID
    }

    /** Refreshes branch metadata without changing the branch whose content this state holds. */
    fun updateNoteBranches(branches: List<NoteBranchMeta>) {
        noteBranches.clear()
        noteBranches.addAll(branches)
    }

    /** Returns false when the same page demand produced no document change. */
    fun applyMaterialization(materialization: DocumentMaterialization): Boolean {
        val manifest = materialization.manifest
        // Not scene content: a page turning Failed changes no ink, only the placeholder and input.
        val nextFailed = materialization.states.filterValues { it is DocumentPageState.Failed }.keys
        if (failedPageIds != nextFailed) failedPageIds = nextFailed.toSet()
        if (manifestUnreadable) manifestUnreadable = false
        if (lastMaterializedManifest == manifest &&
            lastMaterializedSnapshots.size == materialization.readyPages.size &&
            lastMaterializedSnapshots.indices.all { index ->
                lastMaterializedSnapshots[index] === materialization.readyPages[index]
            }
        ) return false
        val nextStrokes = withLiveStrokeInstances(materialization.readyPages.flatMap { it.strokes }.distinctBy(Stroke::id))
        val loadedMath = materialization.readyPages.flatMap { it.mathWidgets }.distinctBy(MathWidget::id)
        // Placed as the scene will show them, so math that did not change compares equal.
        val nextMath = placedOn(loadedMath, manifest.pages)
        val nextImages = materialization.readyPages.flatMap { it.imageObjects }.distinctBy(ImageObjectData::id)
        val nextLoadedIds = materialization.readyPages.mapTo(linkedSetOf(), DocumentPageSnapshot::pageId)
        val strokesChanged = synchronized(drawingData.lock) {
            drawingData.strokes != nextStrokes
        }
        if (!strokesChanged && mathWidgets == nextMath && imageObjects == nextImages &&
            pageContents == manifest.pages && noteBranches.toList() == manifest.noteBranches &&
            activeNoteBranchId == manifest.branchId && loadedPageIds == nextLoadedIds
        ) {
            lastMaterializedManifest = manifest
            lastMaterializedSnapshots = materialization.readyPages.toList()
            return false
        }
        val traceDetail = if (CanvasPerformanceMetrics.measurement?.traceArmed == true) mapOf(
            "readyPageIds" to nextLoadedIds.toList(),
            "addedPageIds" to (nextLoadedIds - loadedPageIds).toList(),
            "removedPageIds" to (loadedPageIds - nextLoadedIds).toList(),
            "strokesChanged" to strokesChanged, "mathChanged" to (mathWidgets != nextMath),
            "imagesChanged" to (imageObjects != nextImages), "pagesChanged" to (pageContents != manifest.pages),
            "branchChanged" to (activeNoteBranchId != manifest.branchId || noteBranches.toList() != manifest.noteBranches),
        ) else null
        synchronized(drawingData.lock) {
            drawingData.strokes.replaceAll(nextStrokes)
        }
        requestMathBoundsMigrationIfNeeded(loadedMath)
        mathWidgets.clear()
        mathWidgets.addAll(nextMath)
        imageObjects.clear()
        imageObjects.addAll(nextImages)
        pageContents.clear()
        pageContents.addAll(manifest.pages)
        noteBranches.clear()
        noteBranches.addAll(manifest.noteBranches)
        activeNoteBranchId = manifest.branchId
        loadedPageIds.clear()
        loadedPageIds.addAll(nextLoadedIds)
        bumpLayoutRevision("apply-materialization", traceDetail)
        lastMaterializedManifest = manifest
        lastMaterializedSnapshots = materialization.readyPages.toList()
        return true
    }

    /**
     * A page re-read after a local edit rebuilds the edited strokes from storage as new objects: the session's reuse
     * pool only holds what the previous load built, not what was moved, resized or written since. Their stored
     * content equals the live strokes, so keep the live instances. Otherwise replacing them changes the content
     * revision and the strokes' identities, and history evicts every HIGH tile of those pages for an unchanged
     * document (a few seconds after a lasso edit).
     */
    private fun withLiveStrokeInstances(loaded: List<Stroke>): List<Stroke> {
        val live = synchronized(drawingData.lock) {
            if (drawingData.strokes.isEmpty()) return loaded
            drawingData.strokes.associateBy(Stroke::id)
        }
        return loaded.map { stroke ->
            live[stroke.id]?.takeIf { it !== stroke && it.hasSameStoredContentAs(stroke) } ?: stroke
        }
    }

    /** A page load started before a local edit must never replace that edit with older disk data. */
    fun applyMaterializationIfCurrent(
        materialization: DocumentMaterialization,
        expectedSceneContentRevision: Long,
    ): Boolean? = synchronized(drawingData.lock) {
        if (sceneContentRevision != expectedSceneContentRevision) null
        else applyMaterialization(materialization)
    }

    fun materializedPageIds(): Set<Long> = loadedPageIds.toSet()

    /**
     * The session could not read its manifest. None of the visible [pageIds] that is not
     * loaded yet can be read: they get the placeholder like Failed pages. No page can be saved
     * either, so loaded ones keep their content but refuse input too. Both last until a demand
     * succeeds again and [applyMaterialization] replaces them.
     */
    fun markManifestUnreadable(pageIds: Set<Long>) {
        val next = failedPageIds + (pageIds - loadedPageIds)
        if (next != failedPageIds) failedPageIds = next
        manifestUnreadable = true
    }

    /** Whether ink may start on [pageId]: its content is shown and could be saved. */
    fun isPageWritable(pageId: Long): Boolean = !manifestUnreadable && pageId !in failedPageIds

    /** Do not write an untouched neighbor (possibly edited in another pane) with this pane's copy. */
    fun changedMathPageIds(): Set<Long> {
        if (lastMaterializedManifest == null) return materializedPageIds()
        val snapshotsById = lastMaterializedSnapshots.associateBy(DocumentPageSnapshot::pageId)
        return pageContents.asSequence()
            .filter { it.pageId in loadedPageIds }
            .filter { page ->
                // As stored (bounds relative to the page), so a page that only moved is not changed.
                mathWidgets.filter { it.matchesCanvasNotePage(page.pageId, page.pageIndex) }.map(MathWidget::toSnapshot) !=
                    snapshotsById[page.pageId]?.mathWidgets.orEmpty().map(MathWidget::toSnapshot)
            }
            .mapTo(linkedSetOf(), PageContentData::pageId)
    }

    /**
     * The math of [pageIds] has been handed to storage as [widgets]. Later edits are compared with
     * what is saved, not with what was loaded: otherwise undoing an addition (or redoing a deletion)
     * returns the page to its loaded state, it is no longer "changed", and the removal is never saved.
     */
    fun recordMathPersisted(pageIds: Set<Long>, widgets: List<MathWidget>) {
        if (lastMaterializedManifest == null || pageIds.isEmpty()) return
        val pagesById = pageContents.associateBy(PageContentData::pageId)
        lastMaterializedSnapshots = lastMaterializedSnapshots.map { snapshot ->
            val page = pagesById[snapshot.pageId]
            if (snapshot.pageId !in pageIds || page == null) snapshot
            else snapshot.copy(mathWidgets = widgets.filter { it.matchesCanvasNotePage(page.pageId, page.pageIndex) })
        }
    }

    fun clearHeavyweightState() {
        invalidateMaterializationFingerprint()
        synchronized(drawingData.lock) { drawingData.strokes.clear() }
        mathWidgets.clear()
        imageObjects.clear()
        loadedPageIds.clear()
        failedPageIds = emptySet()
        manifestUnreadable = false
        bumpLayoutRevision("clear-heavyweight-state")
    }

    fun snapshotCurrentStrokes(): List<Stroke> = synchronized(drawingData.lock) {
        drawingData.strokes.toList()
    }

    /** Capture edited, currently materialized pages before export leaves the UI thread. */
    fun materializedPagesForExport(): Map<Long, DocumentPageSnapshot> {
        val pages = pageContents.filter { it.pageId in loadedPageIds }
        val strokes = snapshotCurrentStrokes()
        val widgets = currentMainNoteMathWidgets()
        val images = imageObjects.toList()
        return pages.associate { page ->
            val matchesPage: (Long, Int) -> Boolean = { id, index ->
                if (id > 0L) id == page.pageId else index == page.pageIndex
            }
            page.pageId to DocumentPageSnapshot(
                pageId = page.pageId,
                pageIndex = page.pageIndex,
                pageContent = page,
                strokes = strokes.filter { matchesPage(it.pageId, it.pageIndex) },
                mathWidgets = widgets.filter { it.matchesCanvasNotePage(page.pageId, page.pageIndex) },
                imageObjects = images.filter { matchesPage(it.pageId, it.pageIndex) },
            )
        }
    }

    fun currentMathPageWidgets(pageIndex: Int): List<MathWidget> {
        return mathWidgets.filter { it.matchesCanvasNotePage(pageIndex) }
    }

    fun currentMainNoteMathWidgets(): List<MathWidget> {
        val widgets = mathWidgets.toList()
        // Page-backed loads already resolve embeds against the note-owned workspace before
        // materializing them. Their page snapshots intentionally contain no workspace widgets;
        // resolving that partial list again would mark every embed as missing and erase its points.
        val resolved = if (widgets.any { !it.isRenderableOnMainNote() }) {
            resolveMathEmbedWidgets(widgets)
        } else {
            widgets
        }
        return resolved.filter { it.isRenderableOnMainNote() }
    }

    fun updateMathWidget(index: Int, updater: (MathWidget) -> MathWidget) {
        if (index in mathWidgets.indices) {
            mathWidgets[index] = updater(mathWidgets[index])
            bumpLayoutRevision("update-math-widget")
        }
    }

    fun updateMathWidgetById(widgetId: Long, updater: (MathWidget) -> MathWidget) {
        val index = mathWidgets.indexOfFirst { it.id == widgetId }
        if (index >= 0) {
            mathWidgets[index] = updater(mathWidgets[index])
            bumpLayoutRevision("update-math-widget")
        }
    }

    fun removeMathWidgetById(widgetId: Long): Boolean {
        val index = mathWidgets.indexOfFirst { it.id == widgetId }
        if (index < 0) {
            return false
        }
        mathWidgets.removeAt(index)
        bumpLayoutRevision("remove-math-widget")
        return true
    }

    fun addMathWidgets(newWidgets: List<MathWidget>) {
        if (newWidgets.isEmpty()) {
            return
        }
        mathWidgets.addAll(newWidgets)
        bumpLayoutRevision("add-math-widgets")
    }

    fun replaceMathWidgets(newWidgets: List<MathWidget>) {
        requestMathBoundsMigrationIfNeeded(newWidgets)
        mathWidgets.clear()
        mathWidgets.addAll(newWidgets)
        bumpLayoutRevision("replace-math-widgets")
    }

    fun replaceMathWidgetsFromStorage(newWidgets: List<MathWidget>, refreshedPages: List<DocumentPageSnapshot>) {
        replaceMathWidgets(newWidgets)
        if (lastMaterializedManifest != null) {
            val refreshedById = refreshedPages.associateBy(DocumentPageSnapshot::pageId)
            lastMaterializedSnapshots = lastMaterializedSnapshots.map { refreshedById[it.pageId] ?: it }
        }
    }

    /**
     * The stored math of [refreshedPages] (a math page saved in another pane changed their embeds),
     * except pages whose math this pane has changed and not saved yet: those keep their widgets, so an edit in
     * progress is neither reverted on screen nor saved back reverted.
     */
    fun mergeMathWidgetsFromStorage(refreshedPages: List<DocumentPageSnapshot>) {
        val unsaved = changedMathPageIds()
        val pages = refreshedPages.filter { it.pageId !in unsaved }
        if (pages.isEmpty()) return
        val kept = mathWidgets.filterNot { widget -> pages.any { widget.matchesCanvasNotePage(it.pageId, it.pageIndex) } }
        replaceMathWidgetsFromStorage((kept + pages.flatMap { it.mathWidgets }).distinctBy { it.id }, pages)
    }

    fun snapshotForExport(
        pageLayout: PageLayout?,
        canvasConfig: CanvasConfig,
        noteContentFileStore: com.lavacrafter.notes.data.NoteContentFileStore?,
    ): CanvasPdfExportSnapshot? {
        val layout = pageLayout ?: return null
        return CanvasPdfExportSnapshot(
            drawingData = drawingData,
            mathWidgets = mathWidgets.toList(),
            pageLayout = layout,
            canvasConfig = canvasConfig,
            pageContents = pageContents.toList(),
            imageObjects = imageObjects.toList(),
            noteContentFileStore = noteContentFileStore,
        )
    }
}

/** Snapshot-observable list that also advances the document-wide scene revision on mutation. */
private class SceneRevisionStateList<T>(
    private val values: SnapshotStateList<T>,
    private val onChanged: () -> Unit,
) : AbstractMutableList<T>(), RandomAccess {
    override val size: Int
        get() = values.size

    override fun get(index: Int): T = values[index]

    override fun add(index: Int, element: T) {
        values.add(index, element)
        onChanged()
    }

    override fun addAll(index: Int, elements: Collection<T>): Boolean {
        if (elements.isEmpty()) return false
        val changed = values.addAll(index, elements)
        if (changed) onChanged()
        return changed
    }

    override fun removeAt(index: Int): T {
        return values.removeAt(index).also { onChanged() }
    }

    override fun set(index: Int, element: T): T {
        val previous = values[index]
        if (previous == element) return previous
        values[index] = element
        onChanged()
        return previous
    }

    override fun clear() {
        if (values.isEmpty()) return
        values.clear()
        onChanged()
    }
}

private fun <T> sceneRevisionStateListOf(onChanged: () -> Unit): MutableList<T> =
    SceneRevisionStateList(mutableStateListOf(), onChanged)

@Composable
internal fun rememberCanvasDocumentState(noteId: Long): CanvasDocumentState {
    return remember(noteId) { CanvasDocumentState() }
}
