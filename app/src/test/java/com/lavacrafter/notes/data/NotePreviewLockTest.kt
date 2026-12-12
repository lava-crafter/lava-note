// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.RectF
import com.lavacrafter.notes.NotePreviewPagePainter
import com.lavacrafter.notes.PdfBackgroundRenderStatus
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Previews are drawn without the note lock and published under it. The painter fills
 * the page with a colour picked by the first math widget's ID, so the preview file tells which
 * input it was drawn from, and it can be held inside the draw for chosen widget IDs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalSerializationApi::class)
class NotePreviewLockTest {
    private lateinit var context: Context
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var repository: NoteContentRepository
    private val painter = GatedPainter()
    private lateinit var preparer: GatedPreparer
    private val branch = DEFAULT_NOTE_BRANCH_ID
    private var noteId = 0L
    private lateinit var firstPage: PageContentData

    @Before
    fun setUp() = runBlocking {
        context = RuntimeEnvironment.getApplication()
        fileStore = NoteContentFileStore(context)
        preparer = GatedPreparer(com.lavacrafter.notes.math.compute.MathFunctionPreparer(context)::prepareViewport)
        repository = NoteContentRepository(context, StrokeManager(), null) { store ->
            NotePreviewGenerator(context, store, painter, preparer::prepare) { MathRenderConfig.Default }
        }
        noteId = UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE
        PageMetadataStore(fileStore, ProtoBuf).initializeNote(noteId, NotePageDefaults())
        firstPage = repository.loadPageContents(noteId, branch).single()
        repository.loadPage(noteId, branch, 0) // Migrate to page storage.
        assertTrue(repository.saveMathWidgets(noteId, branch, 0, listOf(widget(1L))) is NotePreviewGenerationResult.Generated)
    }

    @After
    fun tearDown() {
        painter.releaseAll()
        preparer.releaseAll()
        fileStore.deleteNoteFiles(noteId)
    }

    @Test
    fun aStrokeWriteAndAPageReadDoNotWaitForAPreviewRefresh() = runBlocking {
        assertWritesProceedWhileDrawing(1L) { repository.refreshPreview(noteId, branch) }
    }

    @Test
    fun aStrokeWriteDoesNotWaitForTheMathSavesPreview() = runBlocking {
        assertWritesProceedWhileDrawing(2L) { repository.saveMathWidgets(noteId, branch, 0, listOf(widget(2L))) }
    }

    /** The preview after a math save is the page store's first page: the legacy strokes are not read. */
    @Test
    fun mathSavePreviewsReadThePageStoreNotTheLegacyStrokes() = runBlocking {
        fileStore.branchSnapshotFile(noteId, branch).writeBytes(byteArrayOf(1, 2, 3))

        assertTrue(repository.saveMathWidgets(noteId, branch, 0, listOf(widget(3L))) is NotePreviewGenerationResult.Generated)
        assertTrue(
            repository.saveMathWidgetsForPages(noteId, branch, setOf(firstPage.pageId), listOf(widget(4L)))
                is NotePreviewGenerationResult.Generated,
        )
        val workspacePage = repository.ensureDefaultMathWorkspacePage(noteId)
        assertTrue(
            repository.saveMathWorkspaceWidgets(noteId, workspacePage.workspaceId, workspacePage.workspacePageId, emptyList())
                is NotePreviewGenerationResult.Generated,
        )
    }

    @Test
    fun aStrokeWriteDoesNotWaitForTheCompactionsPreview() = runBlocking {
        assertWritesProceedWhileDrawing(1L) { repository.compact(noteId, branch, emptyList()) }
    }

    @Test
    fun anOlderPreviewFinishingLastDoesNotReplaceANewerOne() = runBlocking {
        painter.hold(1L)
        val older = async(Dispatchers.Default) { repository.refreshPreview(noteId, branch) }
        painter.awaitDrawing(1L)
        val newer = async(Dispatchers.Default) { repository.saveMathWidgets(noteId, branch, 0, listOf(widget(2L))) }
        // The newer save is not held; on a lock-held preview it waits for the older one.
        painter.release(1L)
        assertTrue(newer.await() is NotePreviewGenerationResult.Generated)
        assertTrue(older.await() is NotePreviewGenerationResult.Generated)

        assertEquals(colorFor(2L), previewColor())
    }

    @Test
    fun anOlderPreviewFinishingLastDoesNotRestoreADeletedOne() = runBlocking {
        painter.hold(1L)
        val older = async(Dispatchers.Default) { repository.refreshPreview(noteId, branch) }
        painter.awaitDrawing(1L)
        val newer = async(Dispatchers.Default) { repository.saveMathWidgets(noteId, branch, 0, emptyList()) }
        painter.release(1L)
        assertEquals(NotePreviewGenerationResult.Empty, newer.await())

        assertEquals("the database follows the file", NotePreviewGenerationResult.Empty, older.await())
        assertFalse(fileStore.previewFile(noteId).exists())
    }

    /** Overtaken before it draws, an older preview stops there and returns what was published. */
    @Test
    fun anOlderPreviewOvertakenBeforeItDrawsStopsWithoutDrawing() = runBlocking {
        preparer.hold(1L)
        val older = async(Dispatchers.Default) { repository.refreshPreview(noteId, branch) }
        preparer.awaitPreparing(1L)
        val drawsBefore = painter.draws(1L)
        val newer = withContext(Dispatchers.Default) { repository.saveMathWidgets(noteId, branch, 0, listOf(widget(2L))) }
        assertTrue(newer is NotePreviewGenerationResult.Generated)
        preparer.release(1L)

        assertEquals(newer, older.await())
        assertEquals("the older input is never drawn", drawsBefore, painter.draws(1L))
        assertEquals(colorFor(2L), previewColor())
    }

    @Test
    fun aSaveWhileAPreviewDrawsKeepsTheStaleMarker() = runBlocking {
        painter.hold(1L)
        val drawing = async(Dispatchers.Default) { repository.refreshPreview(noteId, branch) }
        painter.awaitDrawing(1L)
        val saved = async(Dispatchers.Default) { saveWorkspaceWidget(90L) }
        painter.release(1L)
        saved.await()
        assertTrue(drawing.await() is NotePreviewGenerationResult.Generated)

        assertTrue("the preview predates the save", repository.isPreviewStale(noteId))
        repository.refreshPreview(noteId, branch)
        assertFalse(repository.isPreviewStale(noteId))
    }

    @Test
    fun aPreviewOfADeletedNoteDoesNotCreateTheNoteAgain() = runBlocking {
        painter.hold(1L)
        val drawing = async(Dispatchers.Default) { repository.refreshPreview(noteId, branch) }
        painter.awaitDrawing(1L)
        repository.deleteNoteFiles(noteId)
        painter.release(1L)

        assertFalse(drawing.await() is NotePreviewGenerationResult.Generated)
        assertFalse(fileStore.noteDir(noteId).exists())
    }

    @Test
    fun aPreviewCancelledWhileDrawingChangesNothing() = runBlocking {
        val before = fileStore.previewFile(noteId).readBytes()
        saveWorkspaceWidget(91L)
        val committed = AtomicInteger()
        painter.hold(1L)
        val drawing = CoroutineScope(Dispatchers.Default).async {
            repository.refreshPreview(noteId, branch) { committed.incrementAndGet() }
        }
        painter.awaitDrawing(1L)
        drawing.cancel()
        painter.release(1L)
        runCatching { drawing.await() }

        assertTrue(drawing.isCancelled)
        assertEquals(0, committed.get())
        assertTrue(before.contentEquals(fileStore.previewFile(noteId).readBytes()))
        assertTrue(repository.isPreviewStale(noteId))
    }

    /** A page store without pages removes the preview and the marker. */
    @Test
    fun aRefreshWithNoPagesRemovesThePreviewAndTheStaleMarker() = runBlocking {
        val manifestFile = fileStore.branchPageManifestFile(noteId, branch)
        val store = RecoverableCompressedSnapshotStore(ProtoBuf)
        val manifest = (store.read(manifestFile, PageStoreManifestSnapshot.serializer()) as SnapshotReadResult.Present).value
        store.write(
            manifestFile,
            PageStoreManifestSnapshot.serializer(),
            manifest.copy(revision = manifest.revision + 1, contentRevision = manifest.effectiveContentRevision + 1, pages = emptyList(),
                strokePageIndex = emptyMap(), unwrittenPageIds = emptySet()),
        )
        fileStore.previewStaleMarkerFile(noteId).apply { parentFile?.mkdirs(); createNewFile() }
        assertTrue(fileStore.previewFile(noteId).exists())

        assertEquals(NotePreviewGenerationResult.Empty, NoteContentRepository(context, StrokeManager()).refreshPreview(noteId, branch))

        assertFalse(fileStore.previewFile(noteId).exists())
        assertFalse(fileStore.previewStaleMarkerFile(noteId).exists())
    }

    private suspend fun assertWritesProceedWhileDrawing(widgetId: Long, drawsPreview: suspend () -> NotePreviewGenerationResult) =
        withContext(Dispatchers.Default) {
            painter.hold(widgetId)
            val drawing = async { drawsPreview() }
            try {
                painter.awaitDrawing(widgetId)
                withTimeout(3_000) {
                    repository.appendClear(noteId, branch)
                    repository.loadPageContents(noteId, branch)
                }
            } finally {
                painter.release(widgetId)
            }
            assertTrue(drawing.await() is NotePreviewGenerationResult.Generated)
        }

    private suspend fun saveWorkspaceWidget(id: Long) {
        val page = repository.ensureDefaultMathWorkspacePage(noteId)
        repository.saveMathWorkspaceContent(noteId, page.workspaceId, page.workspacePageId,
            listOf(MathWidget(id = id, pageIndex = 0, storageRole = MathWidgetStorageRole.WORKSPACE)))
    }

    private fun widget(id: Long) = MathWidget(
        id = id,
        bounds = RectF(10f, 10f, 80f, 80f),
        pageIndex = notePageIndexToStoredMathPageIndex(firstPage.pageIndex),
        notePageId = firstPage.pageId,
        storageRole = MathWidgetStorageRole.NOTE_PAGE,
    )

    private fun previewColor(): Int {
        val bitmap = requireNotNull(BitmapFactory.decodeFile(fileStore.previewFile(noteId).path))
        return bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
    }

    /** Holds function preparation (the plugin call) for chosen widget IDs, then delegates. */
    private class GatedPreparer(
        private val delegate: suspend (List<MathWidget>, RectF, Float) -> com.lavacrafter.notes.math.MathPreparedFunctions,
    ) {
        private val holds = ConcurrentHashMap<Long, CountDownLatch>()
        private val preparing = ConcurrentHashMap<Long, CountDownLatch>()

        fun hold(widgetId: Long) {
            holds[widgetId] = CountDownLatch(1)
            preparing[widgetId] = CountDownLatch(1)
        }

        fun awaitPreparing(widgetId: Long) =
            check(requireNotNull(preparing[widgetId]).await(5, TimeUnit.SECONDS)) { "widget $widgetId never prepared" }

        fun release(widgetId: Long) {
            holds.remove(widgetId)?.countDown()
        }

        fun releaseAll() = holds.keys.toList().forEach(::release)

        suspend fun prepare(widgets: List<MathWidget>, viewport: RectF, zoom: Float): com.lavacrafter.notes.math.MathPreparedFunctions {
            val id = widgets.firstOrNull()?.id ?: 0L
            preparing[id]?.countDown()
            holds[id]?.await(10, TimeUnit.SECONDS)
            return delegate(widgets, viewport, zoom)
        }
    }

    private class GatedPainter : NotePreviewPagePainter {
        private val holds = ConcurrentHashMap<Long, CountDownLatch>()
        private val drawing = ConcurrentHashMap<Long, CountDownLatch>()
        private val drawCounts = ConcurrentHashMap<Long, AtomicInteger>()

        fun draws(widgetId: Long): Int = drawCounts[widgetId]?.get() ?: 0

        fun hold(widgetId: Long) {
            holds[widgetId] = CountDownLatch(1)
            drawing[widgetId] = CountDownLatch(1)
        }

        fun awaitDrawing(widgetId: Long) =
            check(requireNotNull(drawing[widgetId]).await(5, TimeUnit.SECONDS)) { "widget $widgetId never drawn" }

        /** One held draw only: later draws of the same widget go through. */
        fun release(widgetId: Long) {
            holds.remove(widgetId)?.countDown()
        }

        fun releaseAll() = holds.keys.toList().forEach(::release)

        override fun drawPdfAndInkPage(
            canvas: Canvas,
            noteId: Long,
            drawingData: DrawingData,
            pageLayout: PageLayout,
            pageSpec: PageSpec,
            canvasConfig: CanvasConfig,
            pageContents: List<PageContentData>,
            noteContentFileStore: NoteContentFileStore?,
            handlesByPath: MutableMap<String, PdfiumDocumentHandle>,
            mathWidgets: List<MathWidget>,
            mathRenderConfig: MathRenderConfig,
            outputScale: Float,
            preparedFunctions: com.lavacrafter.notes.math.MathPreparedFunctions?,
        ): PdfBackgroundRenderStatus {
            val id = mathWidgets.firstOrNull()?.id ?: 0L
            drawCounts.getOrPut(id) { AtomicInteger() }.incrementAndGet()
            canvas.drawColor(colorFor(id))
            drawing[id]?.countDown()
            holds[id]?.await(10, TimeUnit.SECONDS)
            return PdfBackgroundRenderStatus.NotRequested
        }
    }

    private companion object {
        fun colorFor(widgetId: Long): Int = (0xFF000000 or ((widgetId * 0x3D1F5BL) and 0xFFFFFFL)).toInt()
    }
}
