// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.RectF
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.ink.InkHistoryRenderer
import com.lavacrafter.notes.ink.InkHistoryRenderState
import android.graphics.Canvas
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.ToolType
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.ink.PageBackgroundRenderer
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathPagePlacement
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetInteractionMode
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotePdfPagePainterTest {
    /** A layout without pages: only the page being drawn places its math. */
    private val noOtherPages = PageLayout.build(emptyList(), 1f, 1f, pageGapPx = 0f, minimumPageCount = 0)

    @Test
    fun previewRendererIsPerDrawAndClosedOnSuccessFailureAndCancellation() {
        val renderers = mutableListOf<FakeInkRenderer>()
        var nextFailure: RuntimeException? = null
        val painter = NotePdfPagePainter(
            org.robolectric.RuntimeEnvironment.getApplication(),
            retainInkCacheBetweenPages = false,
            inkRendererFactory = { FakeInkRenderer().also { it.failure = nextFailure; renderers.add(it) } },
        )
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val layout = PageLayout.build(listOf(PageContentData(pageId = 1L, pageIndex = 0, pageSize = PageSizeData(100f, 100f))), 100f, 100f, 0f)
        try {
            drawInk(painter, bitmap, layout, drawingDataWithStroke())
            drawInk(painter, bitmap, layout, drawingDataWithStroke())
            assertNotSame(renderers[0], renderers[1])
            for (failure in listOf(IllegalStateException("render failed"), java.util.concurrent.CancellationException("cancelled"))) {
                nextFailure = failure
                val thrown = runCatching { drawInk(painter, bitmap, layout, drawingDataWithStroke()) }.exceptionOrNull()
                assertTrue(thrown is java.lang.reflect.InvocationTargetException)
                assertSame(failure, thrown?.cause)
            }
            assertEquals(4, renderers.size)
            assertTrue(renderers.all { it.closed == 1 })
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun defaultRendererIsReusedAndNotClosedPerDraw() {
        val renderers = mutableListOf<FakeInkRenderer>()
        val painter = NotePdfPagePainter(
            org.robolectric.RuntimeEnvironment.getApplication(),
            inkRendererFactory = { FakeInkRenderer().also(renderers::add) },
        )
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val layout = PageLayout.build(listOf(PageContentData(pageId = 1L, pageIndex = 0, pageSize = PageSizeData(100f, 100f))), 100f, 100f, 0f)
        try {
            repeat(2) { drawInk(painter, bitmap, layout, drawingDataWithStroke()) }
            assertEquals(1, renderers.size)
            assertEquals(0, renderers.single().closed)
            assertEquals(2, renderers.single().drawCalls)
        } finally {
            bitmap.recycle()
        }
    }

    private fun drawInk(painter: NotePdfPagePainter, bitmap: Bitmap, layout: PageLayout, data: DrawingData) {
        val method = NotePdfPagePainter::class.java.getDeclaredMethod(
            "drawInkPage", Canvas::class.java, Long::class.javaPrimitiveType, DrawingData::class.java,
            PageLayout::class.java, PageSpec::class.java, CanvasConfig::class.java, List::class.java,
            List::class.java, com.lavacrafter.notes.data.NoteContentFileStore::class.java,
        ).apply { isAccessible = true }
        com.lavacrafter.notes.ink.withBitmapCanvas(bitmap) { canvas ->
            method.invoke(painter, canvas, 1L, data, layout, requireNotNull(layout.pageSpec(0)), CanvasConfig(), emptyList<Any>(), emptyList<ImageObjectData>(), null)
        }
    }

    private fun fakeStroke(): Stroke = Stroke(
        id = 1,
        brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 1f),
        inkStroke = allocateWithoutConstructor(androidx.ink.strokes.Stroke::class.java),
        bounds = RectF(1f, 1f, 2f, 2f),
        points = listOf(StrokePoint(1f, 1f, 1f, 0L)),
        pageIndex = 0,
    )

    private fun drawingDataWithStroke() = DrawingData().also { data -> data.strokes.add(fakeStroke()) }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val field = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        return (field.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }

    private class FakeInkRenderer : InkHistoryRenderer {
        var closed = 0
        var drawCalls = 0
        var failure: RuntimeException? = null
        override fun render(canvas: Canvas, state: InkHistoryRenderState, strokeDrawer: ((androidx.ink.strokes.Stroke) -> Unit)?) {
            drawCalls++
            failure?.let { throw it }
        }
        override fun close() { closed++ }
    }

    @Test
    fun drawPdfAndInkPage_doesNotDrawStandardPageTemplate() {
        val page = PageContentData(
            pageId = 1L,
            pageIndex = 0,
            pageSize = PageSizeData(width = 100f, height = 100f),
            background = PageBackgroundData(
                kind = PageBackgroundKind.GRID,
                params = mapOf("spacingPx" to "20"),
            ),
        )
        val layout = PageLayout.build(
            pageContents = listOf(page),
            defaultPageWidthPx = 100f,
            defaultPageHeightPx = 100f,
            pageGapPx = 0f,
        )
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        try {
            val status = NotePdfPagePainter(org.robolectric.RuntimeEnvironment.getApplication()).drawPdfAndInkPage(
                canvas = Canvas(bitmap),
                noteId = 1L,
                drawingData = DrawingData(),
                pageLayout = layout,
                pageSpec = requireNotNull(layout.pageSpec(0)),
                canvasConfig = CanvasConfig(),
                pageContents = listOf(page),
                noteContentFileStore = null,
                handlesByPath = linkedMapOf(),
            )

            assertEquals(PdfBackgroundRenderStatus.NotRequested, status)
        } finally {
            bitmap.recycle()
        }
    }

    /** The preview goes on without the image; an export fails instead of losing it silently. */
    @Test
    fun anImageThereIsNoMemoryForIsLeftOutOfAPreviewButNotOfAnExport() {
        val page = PageContentData(pageId = 1L, pageIndex = 0, pageSize = PageSizeData(width = 100f, height = 100f))
        val layout = PageLayout.build(listOf(page), defaultPageWidthPx = 100f, defaultPageHeightPx = 100f, pageGapPx = 0f)
        val decoded = mutableListOf<String>()
        val painter = NotePdfPagePainter(
            org.robolectric.RuntimeEnvironment.getApplication(),
            imageObjectRenderer = com.lavacrafter.notes.ink.FileImageObjectRenderer { request ->
                decoded += request.sourcePath
                if (request.sourcePath == "huge.png") throw OutOfMemoryError("test")
                com.lavacrafter.notes.ink.image.ImageDecodeResult.Failure
            },
        )
        val images = listOf("huge.png", "small.png").mapIndexed { index, path ->
            com.lavacrafter.notes.data.ImageObjectData(index + 1L, 0, 1L, path, 10f, 10f, 50f, 50f, 100, 100)
        }
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val saves = canvas.saveCount

        painter.drawPdfAndInkPage(
            canvas = canvas, noteId = 1L, drawingData = DrawingData(), pageLayout = layout,
            pageSpec = requireNotNull(layout.pageSpec(0)), canvasConfig = CanvasConfig(), pageContents = listOf(page),
            noteContentFileStore = null, handlesByPath = linkedMapOf(), imageObjects = images,
        )
        assertEquals(listOf("huge.png", "small.png"), decoded)
        assertEquals(saves, canvas.saveCount)

        org.junit.Assert.assertThrows(OutOfMemoryError::class.java) {
            painter.drawPage(
                canvas = canvas, noteId = 1L, drawingData = DrawingData(), mathWidgets = emptyList(), pageLayout = layout,
                pageSpec = requireNotNull(layout.pageSpec(0)), canvasConfig = CanvasConfig(), pageContents = listOf(page),
                imageObjects = images, noteContentFileStore = null, handlesByPath = linkedMapOf(),
            )
        }
    }

    @Test
    fun resolveRenderableMathWidgetsForPage_resolvesEmbedsAgainstWorkspaceAndFiltersByPage() {
        val workspacePoint = GeoObject.Point(x = 50.0, y = 50.0, radius = 18f, color = Color.RED)
        val workspaceWidget = MathWidget(
            id = 100L,
            geoObjects = listOf(workspacePoint),
            storageRole = MathWidgetStorageRole.WORKSPACE,
            pageIndex = 0,
        )
        val embedOnPageZero = MathWidget(
            id = 101L,
            geoObjects = listOf(GeoObject.Point(x = 50.0, y = 50.0, radius = 18f, color = Color.BLUE)),
            bounds = RectF(40f, 40f, 160f, 160f),
            contentViewport = RectF(0f, 0f, 100f, 100f),
            interactionMode = MathWidgetInteractionMode.EMBED,
            storageRole = MathWidgetStorageRole.EMBED,
            pageIndex = notePageIndexToStoredMathPageIndex(0),
            embedSourceWorkspacePageIndex = 0,
            embedSourceWidgetIds = listOf(workspaceWidget.id),
        )
        val embedOnPageOne = embedOnPageZero.copy(
            id = 102L,
            pageIndex = notePageIndexToStoredMathPageIndex(1),
        )

        val resolved = resolveRenderableMathWidgetsForPage(
            mathWidgets = listOf(workspaceWidget, embedOnPageZero, embedOnPageOne),
            pageId = 0L,
            pageIndex = 0,
            pageRect = RectF(0f, 0f, 200f, 200f),
            pageLayout = noOtherPages,
        )

        assertEquals(2, resolved.size)
        assertEquals(listOf(embedOnPageZero.id, embedOnPageOne.id), resolved.map { it.id })
        assertSame(workspacePoint, resolved.first().geoObjects.single())
    }

    @Test
    fun resolveRenderableMathWidgetsForPage_filtersEmbedsByBoundsIntersection() {
        val workspaceWidget = MathWidget(
            id = 200L,
            geoObjects = listOf(GeoObject.Point(x = 50.0, y = 50.0, radius = 18f, color = Color.RED)),
            storageRole = MathWidgetStorageRole.WORKSPACE,
            pageIndex = 0,
        )
        val visibleEmbed = MathWidget(
            id = 201L,
            bounds = RectF(150f, 150f, 260f, 260f),
            contentViewport = RectF(0f, 0f, 100f, 100f),
            interactionMode = MathWidgetInteractionMode.EMBED,
            storageRole = MathWidgetStorageRole.EMBED,
            pageIndex = notePageIndexToStoredMathPageIndex(0),
            embedSourceWorkspacePageIndex = 0,
        )
        val hiddenEmbed = visibleEmbed.copy(
            id = 202L,
            bounds = RectF(220f, 220f, 320f, 320f),
        )

        val resolved = resolveRenderableMathWidgetsForPage(
            mathWidgets = listOf(workspaceWidget, visibleEmbed, hiddenEmbed),
            pageId = 0L,
            pageIndex = 0,
            pageRect = RectF(0f, 0f, 200f, 200f),
            pageLayout = noOtherPages,
        )

        assertEquals(listOf(visibleEmbed.id), resolved.map { it.id })
    }

    @Test
    fun resolveRenderableMathWidgetsForPage_keepsAlreadyResolvedPageEmbed() {
        val point = GeoObject.Point(x = 25.0, y = 30.0)
        val resolvedEmbed = MathWidget(
            id = 203L,
            geoObjects = listOf(point),
            bounds = RectF(10f, 10f, 90f, 90f),
            interactionMode = MathWidgetInteractionMode.EMBED,
            storageRole = MathWidgetStorageRole.EMBED,
            pageIndex = notePageIndexToStoredMathPageIndex(0),
            embedSourceWorkspacePageIndex = 0,
            embedSourceWidgetIds = listOf(100L),
        )

        val result = resolveRenderableMathWidgetsForPage(
            listOf(resolvedEmbed), 0L, 0, RectF(0f, 0f, 100f, 100f), noOtherPages,
        )

        assertSame(point, result.single().geoObjects.single())
    }

    /** A page move leaves the stored index of legacy math stale; the page id decides. */
    @Test
    fun resolveRenderableMathWidgetsForPage_matchesNotePageMathByPageIdOverAStaleIndex() {
        fun widget(id: Long, pageId: Long?, index: Int) = MathWidget(
            id = id,
            bounds = RectF(10f, 10f, 90f, 90f),
            storageRole = MathWidgetStorageRole.NOTE_PAGE,
            notePageId = pageId,
            pageIndex = notePageIndexToStoredMathPageIndex(index),
        )
        val stale = widget(301L, pageId = 7L, index = 0)
        val own = widget(302L, pageId = 8L, index = 0)
        val withoutId = widget(303L, pageId = null, index = 0)
        val widgets = listOf(stale, own, withoutId)
        val pageRect = RectF(0f, 0f, 100f, 100f)

        assertEquals(listOf(302L, 303L), resolveRenderableMathWidgetsForPage(widgets, 8L, 0, pageRect, noOtherPages).map { it.id })
        assertEquals(listOf(301L), resolveRenderableMathWidgetsForPage(widgets, 7L, 1, pageRect, noOtherPages).map { it.id })
        // A page without an id is matched by index, as before.
        assertEquals(listOf(301L, 302L, 303L), resolveRenderableMathWidgetsForPage(widgets, 0L, 0, pageRect, noOtherPages).map { it.id })
    }

    /** Math saved relative to its page is drawn on that page wherever the export or preview layout puts it. */
    @Test
    fun resolveRenderableMathWidgetsForPage_placesMathSavedOnItsPage() {
        val pages = listOf(
            PageContentData(pageId = 1L, pageIndex = 0, pageSize = PageSizeData(794f, 1123f)),
            PageContentData(pageId = 2L, pageIndex = 1, pageSize = PageSizeData(1123f, 794f)),
        )
        val layout = PageLayout.build(pages, 794f, 1123f, pageGapPx = 0f)
        fun embed(id: Long, pageId: Long, pageIndex: Int, onPage: RectF) = MathWidget(
            id = id,
            bounds = RectF(onPage),
            contentViewport = RectF(0f, 0f, 100f, 100f),
            interactionMode = MathWidgetInteractionMode.EMBED,
            storageRole = MathWidgetStorageRole.EMBED,
            notePageId = pageId,
            pageIndex = notePageIndexToStoredMathPageIndex(pageIndex),
            pagePlacement = MathPagePlacement(0f, 0f, RectF(onPage)),
        )
        // On page 1 near its bottom edge, hanging 30 px onto page 2.
        val overhanging = embed(401L, 1L, 0, RectF(100f, 1050f, 300f, 1153f))
        val onSecondPage = embed(402L, 2L, 1, RectF(10f, 20f, 110f, 70f))

        val first = resolveRenderableMathWidgetsForPage(listOf(overhanging, onSecondPage), 1L, 0, layout.pageRect(0)!!, layout)
        // Page 1 is centered on the wider document.
        val firstLeft = (1123f - 794f) / 2f
        assertEquals(listOf(401L), first.map { it.id })
        assertEquals(RectF(firstLeft + 100f, 1050f, firstLeft + 300f, 1153f), first.single().bounds)

        val second = resolveRenderableMathWidgetsForPage(listOf(overhanging, onSecondPage), 2L, 1, layout.pageRect(1)!!, layout)
        assertEquals(listOf(401L, 402L), second.map { it.id })
        assertEquals(RectF(10f, 1123f + 20f, 110f, 1123f + 70f), second.single { it.id == 402L }.bounds)
    }

    /**
     * An embed saved relative to a page the layout lacks has no place to be drawn; drawing its page
     * coordinates as document coordinates would put it on the first page. Older math keeps its bounds.
     */
    @Test
    fun resolveRenderableMathWidgetsForPage_skipsMathSavedOnAPageTheLayoutLacks() {
        val pages = listOf(PageContentData(pageId = 1L, pageIndex = 0, pageSize = PageSizeData(794f, 1123f)))
        val layout = PageLayout.build(pages, 794f, 1123f, pageGapPx = 0f)
        val missingPage = MathWidget(
            id = 501L,
            bounds = RectF(10f, 10f, 110f, 60f),
            contentViewport = RectF(0f, 0f, 100f, 100f),
            interactionMode = MathWidgetInteractionMode.EMBED,
            storageRole = MathWidgetStorageRole.EMBED,
            notePageId = 9L,
            pageIndex = notePageIndexToStoredMathPageIndex(5),
            pagePlacement = MathPagePlacement(0f, 0f, RectF(10f, 10f, 110f, 60f)),
        )
        val older = missingPage.copy(id = 502L, pagePlacement = null)

        val resolved = resolveRenderableMathWidgetsForPage(listOf(missingPage, older), 1L, 0, layout.pageRect(0)!!, layout)

        assertEquals(listOf(502L), resolved.map { it.id })
    }
}
