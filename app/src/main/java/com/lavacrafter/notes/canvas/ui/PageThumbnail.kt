// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import com.lavacrafter.notes.NotePdfPagePainter
import com.lavacrafter.notes.data.DocumentPageSnapshot
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteDocumentReader
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.StoredPage
import com.lavacrafter.notes.data.StoredPageVersion
import com.lavacrafter.notes.data.toSnapshot
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.resolveRenderableMathWidgetsForPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What the thumbnails of one branch are drawn from: the pages the editor has loaded, and storage for the others. */
internal class PageThumbnailSource(
    val noteId: Long,
    val branchId: String,
    val pageLayout: PageLayout,
    val pageContents: List<PageContentData>,
    val loadedPageIds: Set<Long>,
    val drawingData: DrawingData,
    val imageObjects: List<ImageObjectData>,
    val mathWidgets: List<MathWidget>,
    val mathRenderConfig: MathRenderConfig,
    val canvasConfig: CanvasConfig,
    val noteContentFileStore: NoteContentFileStore?,
    val reader: NoteDocumentReader?,
    /** Changes when pages that are not loaded may have changed in storage. */
    val storageRefreshKey: Any? = null,
    /** Whether the editor still has a page now: it may have let go of one of [loadedPageIds] since. */
    val isStillLoaded: (Long) -> Boolean = { it in loadedPageIds },
)

/** The picture of [spec]'s page, [widthPx] wide, as last drawn; null until there is one. */
@Composable
internal fun rememberPageThumbnail(source: PageThumbnailSource, spec: PageSpec, widthPx: Int): Bitmap? {
    val context = LocalContext.current.applicationContext
    val key = PageThumbnailKey(source.noteId, source.branchId, spec.pageId, widthPx)
    val thumbnail = remember(key) { PageThumbnail(key) }
    val page = SourcePage(context, source, spec, widthPx)
    LaunchedEffect(
        thumbnail,
        spec,
        page.look,
        page.isLoaded,
        // An edit is always on a loaded page: the others are not looked up in storage after each stroke.
        if (page.isLoaded) {
            // By hash, because snapshot lists are the same instance after a change.
            Triple(source.drawingData.contentRevision, source.imageObjects.hashCode(), source.mathWidgets.hashCode())
        } else {
            source.storageRefreshKey
        },
    ) {
        thumbnail.update(page)
    }
    return thumbnail.bitmap
}

internal data class PageThumbnailKey(val noteId: Long, val branchId: String, val pageId: Long, val widthPx: Int)

/** What a thumbnail shows besides the ink, images and math on the page. */
internal data class PageThumbnailLook(
    /** Without what does not show, such as its place in the note. */
    val page: PageContentData?,
    val size: IntSize,
    val mathRenderConfig: MathRenderConfig,
    val canvasConfig: CanvasConfig,
)

/** One page as [PageThumbnail] needs it. */
internal interface PageThumbnailPage {
    val look: PageThumbnailLook
    val isLoaded: Boolean

    /** For a loaded page: changes with what is on it, not with what is on other pages. */
    fun loadedMark(): Long

    /** Null when the editor has let go of the page since [isLoaded] was read. */
    fun loadedContent(): DocumentPageSnapshot?

    /** The same for the same [content] however often it is loaded, unlike [loadedMark]. */
    fun contentMark(content: DocumentPageSnapshot): Long

    /** See [NoteDocumentReader.storedWriteGeneration]. */
    fun writeGeneration(): Long?
    suspend fun storedVersion(): StoredPageVersion?
    suspend fun readStored(): StoredPage?

    suspend fun draw(content: DocumentPageSnapshot): Bitmap
}

/**
 * Keeps one page's picture up to date, and draws it again only when that page changed. A page that is
 * loaded or let go by the editor has not changed by that, so its picture is kept then too.
 */
@Stable
internal class PageThumbnail(
    private val key: PageThumbnailKey,
    private val cache: PageThumbnailCache = PageThumbnailCache.shared,
) {
    /** Never recycled: the cache shares it. */
    var bitmap by mutableStateOf(cache[key]?.bitmap)
        private set

    /** Whether the page was loaded when the picture was last found to be up to date; null when it may not be. */
    private var upToDateWhileLoaded: Boolean? = null

    suspend fun update(page: PageThumbnailPage) {
        val before = upToDateWhileLoaded
        upToDateWhileLoaded = null
        val drawn = cache[key]?.takeIf { it.look == page.look }
        if (drawn != null) bitmap = drawn.bitmap
        try {
            val current = if (page.isLoaded) updateLoaded(page, drawn, before) else updateStored(page, drawn, before)
            if (current) upToDateWhileLoaded = page.isLoaded
        } catch (failure: Throwable) {
            if (failure is CancellationException) throw failure
            // The page keeps the picture it has, or the placeholder.
            Log.w(TAG, "Thumbnail not drawn pageId=${key.pageId}", failure)
        }
    }

    private suspend fun updateLoaded(page: PageThumbnailPage, drawn: DrawnPageThumbnail?, before: Boolean?): Boolean {
        val mark = page.loadedMark()
        if (drawn != null) {
            // A page let go meanwhile has the mark of an empty one.
            if (drawn.loadedMark == mark) return page.loadedContent() != null
            // Just loaded, and storage still holds what was drawn. The editor may show more: an embed that
            // overhangs from another page, or an edit it has not saved.
            val content = if (before == false) page.loadedContent() else null
            if (content != null && page.contentMark(content) == drawn.contentMark && storedVersionIfSame(page, drawn) != null) {
                cache[key] = drawn.copy(loadedMark = mark)
                return true
            }
        }
        delay(SETTLE_MILLIS)
        val content = page.loadedContent() ?: return false
        val drawnMark = page.loadedMark()
        val contentMark = page.contentMark(content)
        show(DrawnPageThumbnail(page.draw(content), page.look, contentMark, loadedMark = drawnMark))
        return true
    }

    private suspend fun updateStored(page: PageThumbnailPage, drawn: DrawnPageThumbnail?, before: Boolean?): Boolean {
        if (drawn != null) {
            storedVersionIfSame(page, drawn)?.let {
                cache[key] = drawn.copy(storedVersion = it)
                return true
            }
            // Just let go: the editor saves a page before that, so storage holds what was drawn.
            if (before == true) {
                page.storedVersion()?.let {
                    cache[key] = drawn.copy(storedVersion = it)
                    return true
                }
            }
        }
        delay(SETTLE_MILLIS)
        return oneStoredPageAtATime.withLock {
            val stored = page.readStored() ?: return@withLock false
            show(DrawnPageThumbnail(page.draw(stored.content), page.look, page.contentMark(stored.content), storedVersion = stored.version))
            true
        }
    }

    /** The present version of the page if storage still holds what was [drawn]. Its generation and stamp were read together. */
    private suspend fun storedVersionIfSame(page: PageThumbnailPage, drawn: DrawnPageThumbnail): StoredPageVersion? {
        val version = drawn.storedVersion ?: return null
        if (page.writeGeneration() == version.writeGeneration) return version
        return page.storedVersion()?.takeIf { it.stamp == version.stamp }
    }

    private fun show(drawn: DrawnPageThumbnail) {
        cache[key] = drawn
        bitmap = drawn.bitmap
    }

    companion object {
        private const val TAG = "PageThumbnail"

        /** Pages that only pass by in a fling, and strokes of a word being written, are not drawn one by one. */
        const val SETTLE_MILLIS = 300L

        /** Reading holds the note's lock, which the canvas needs for its own pages in between. */
        private val oneStoredPageAtATime = Mutex()
    }
}

/** A thumbnail and what it was drawn from. */
internal data class DrawnPageThumbnail(
    val bitmap: Bitmap,
    val look: PageThumbnailLook,
    /** See [PageThumbnailPage.contentMark]. */
    val contentMark: Long,
    val loadedMark: Long? = null,
    val storedVersion: StoredPageVersion? = null,
)

/** The thumbnails drawn last, for pages scrolled out of the list and for a sidebar that is opened again. */
internal class PageThumbnailCache(maxBytes: Int) {
    private val entries = object : LruCache<PageThumbnailKey, DrawnPageThumbnail>(maxBytes) {
        override fun sizeOf(key: PageThumbnailKey, value: DrawnPageThumbnail): Int = value.bitmap.allocationByteCount
    }

    operator fun get(key: PageThumbnailKey): DrawnPageThumbnail? = entries.get(key)

    operator fun set(key: PageThumbnailKey, value: DrawnPageThumbnail) {
        entries.put(key, value)
    }

    /** Lets the thumbnails go when memory is short; the ones on screen stay until they leave it. */
    fun trimMemory(level: Int) {
        val runningLow = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (runningLow || level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) entries.evictAll()
    }

    companion object {
        /** About 40 A4 pages at 120dp on a phone with three pixels per dp. */
        val shared = PageThumbnailCache((Runtime.getRuntime().maxMemory() / 8).coerceAtMost(32L * 1024 * 1024).toInt())
    }
}

internal class SourcePage(
    private val context: Context,
    private val source: PageThumbnailSource,
    private val spec: PageSpec,
    widthPx: Int,
) : PageThumbnailPage {
    override val look = PageThumbnailLook(
        page = source.pageContents.firstOrNull { it.pageId == spec.pageId }?.copy(pageIndex = 0, createdAt = 0L, updatedAt = 0L),
        size = resolvePageThumbnailSize(widthPx, spec.widthPx, spec.heightPx),
        mathRenderConfig = source.mathRenderConfig,
        canvasConfig = source.canvasConfig,
    )
    override val isLoaded = spec.pageId in source.loadedPageIds

    private fun strokes() = synchronized(source.drawingData.lock) {
        source.drawingData.strokesInPage(spec.pageId, spec.index)
    }

    private fun images() = source.imageObjects.filter { if (it.pageId > 0L) it.pageId == spec.pageId else it.pageIndex == spec.index }

    /** Also what overhangs the page from others. */
    private fun math(widgets: List<MathWidget> = source.mathWidgets.toList()): List<MathWidget> =
        resolveRenderableMathWidgetsForPage(widgets, spec.pageId, spec.index, source.pageLayout.pageRect(spec), source.pageLayout)

    // Any change to the ink makes a new native stroke, and comparing points would cost far more.
    override fun loadedMark(): Long = mark(strokes(), images(), math()) { System.identityHashCode(it.inkStroke) }

    // A stroke loaded again is a new native one. Changed points with the same id are left to the stored version.
    override fun contentMark(content: DocumentPageSnapshot): Long =
        mark(content.strokes, content.imageObjects, math(content.mathWidgets)) { 0 }

    private fun mark(strokes: List<Stroke>, images: List<ImageObjectData>, math: List<MathWidget>, ink: (Stroke) -> Int): Long {
        var mark = 17L
        fun add(value: Any?) {
            mark = mark * 1_000_003L + value.hashCode()
        }
        strokes.forEach { stroke ->
            add(stroke.id)
            add(ink(stroke))
            add(stroke.brush)
            if (stroke.coordinateSpace == StrokeCoordinateSpace.DocumentGlobal) add(spec.topPx)
        }
        images.forEach { add(it.copy(pageIndex = 0)) }
        val pageRect = source.pageLayout.pageRect(spec)
        math.forEach { widget ->
            add(widget.copy(pageIndex = 0).toSnapshot())
            // Drawn, but not saved with the widget: what an embed shows of its source page.
            add(widget.embedDisplaySources)
            add(widget.embedCoordinates)
            add(widget.embedSourceMissing)
            add(widget.outdated)
            val bounds = widget.documentBounds()
            add(bounds.left - pageRect.left)
            add(bounds.top - pageRect.top)
        }
        return mark
    }

    override fun loadedContent(): DocumentPageSnapshot? {
        if (!source.isStillLoaded(spec.pageId)) return null
        return DocumentPageSnapshot(
            pageIndex = spec.index,
            pageId = spec.pageId,
            strokes = strokes(),
            mathWidgets = math(),
            imageObjects = images(),
        )
    }

    override fun writeGeneration(): Long? = source.reader?.storedWriteGeneration(source.noteId)

    override suspend fun storedVersion(): StoredPageVersion? =
        source.reader?.storedPageVersion(source.noteId, source.branchId, spec.pageId)

    override suspend fun readStored(): StoredPage? = source.reader?.readStoredPage(source.noteId, source.branchId, spec.pageId)

    override suspend fun draw(content: DocumentPageSnapshot): Bitmap {
        // Not the live list: after a page was inserted or moved, spec.index is another page's there.
        val pageContents = listOfNotNull(look.page?.copy(pageIndex = spec.index))
        return withContext(Dispatchers.Default) {
            val drawing = DrawingData()
            // The page may have moved since it was read, and it is drawn by its place in this layout.
            drawing.strokes.addAll(content.strokes.map { if (it.pageIndex == spec.index) it else it.copy(pageIndex = spec.index) })
            val bitmap = Bitmap.createBitmap(look.size.width, look.size.height, Bitmap.Config.ARGB_8888)
            val handlesByPath = linkedMapOf<String, PdfiumDocumentHandle>()
            try {
                NotePdfPagePainter(context).drawPage(
                    canvas = Canvas(bitmap),
                    noteId = source.noteId,
                    drawingData = drawing,
                    mathWidgets = content.mathWidgets,
                    pageLayout = source.pageLayout,
                    pageSpec = spec,
                    canvasConfig = source.canvasConfig,
                    pageContents = pageContents,
                    imageObjects = content.imageObjects.map { it.copy(pageIndex = spec.index) },
                    noteContentFileStore = source.noteContentFileStore,
                    handlesByPath = handlesByPath,
                    outputScale = look.size.width.toFloat() / spec.widthPx.coerceAtLeast(1f),
                    mathRenderConfig = source.mathRenderConfig,
                )
            } catch (failure: Throwable) {
                bitmap.recycle()
                throw failure
            } finally {
                handlesByPath.values.forEach { handle -> runCatching(handle::close) }
            }
            bitmap
        }
    }
}

internal fun resolvePageThumbnailSize(
    thumbnailWidthPx: Int,
    pageWidthPx: Float,
    pageHeightPx: Float,
): IntSize {
    val width = thumbnailWidthPx.coerceAtLeast(1)
    val safePageWidth = pageWidthPx.coerceAtLeast(1f)
    val safePageHeight = pageHeightPx.coerceAtLeast(1f)
    return IntSize(
        width = width,
        height = (width * safePageHeight / safePageWidth).toInt().coerceAtLeast(1),
    )
}
