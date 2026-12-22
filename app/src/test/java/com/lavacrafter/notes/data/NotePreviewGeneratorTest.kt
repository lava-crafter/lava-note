// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.lavacrafter.notes.NotePreviewPagePainter
import com.lavacrafter.notes.PdfBackgroundRenderStatus
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import com.lavacrafter.notes.model.PageSpec
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import androidx.ink.strokes.Stroke as InkStroke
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotePreviewGeneratorTest {
    private lateinit var notesRoot: File
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var painter: RecordingPainter
    private lateinit var generator: NotePreviewGenerator

    @Before
    fun setUp() {
        notesRoot = Files.createTempDirectory("note-preview-generator").toFile()
        fileStore = NoteContentFileStore(RuntimeEnvironment.getApplication(), notesRoot)
        painter = RecordingPainter()
        generator = NotePreviewGenerator(RuntimeEnvironment.getApplication(), fileStore, painter) {
            MathRenderConfig.fromDecimalPlaces(10)
        }
    }

    @After
    fun tearDown() {
        notesRoot.deleteRecursively()
    }

    @Test
    fun functionPreparationFailurePreservesTheExistingPreviewBeforePainting() = runBlocking {
        val noteId = 119L
        val previous = fileStore.previewFile(noteId).apply { parentFile!!.mkdirs(); writeText("retained-preview") }
        val generator = NotePreviewGenerator(RuntimeEnvironment.getApplication(), fileStore, painter,
            prepareFunctions = { _, _, _ -> throw IllegalStateException("Compute unavailable") })
        val widget = MathWidget(id = 119, bounds = RectF(10f, 10f, 80f, 80f), pageIndex = 1, notePageId = 1,
            storageRole = MathWidgetStorageRole.NOTE_PAGE,
            geoObjects = listOf(com.lavacrafter.notes.math.GeoObject.FunctionGraph("x")))
        val result = generator.generate(noteId, NotePreviewContent(emptyList(), listOf(standardPage()), listOf(widget)))
        assertTrue(result is NotePreviewGenerationResult.Failed)
        assertEquals("retained-preview", previous.readText())
        assertEquals(0, painter.callCount)
    }

    /** Rendering writes nothing; publishing writes the PNG, or deletes for Empty. */
    @Test
    fun renderWritesNothingAndPublishWritesOrDeletesThePreview() = runBlocking {
        val noteId = 130L
        val target = fileStore.previewFile(noteId)
        val rendered = generator.render(noteId, NotePreviewContent(emptyList(), listOf(standardPage()), listOf(mathOnPage(130L))))

        assertTrue(rendered is NotePreviewRender.Pixels)
        assertFalse("rendering writes nothing", target.exists())
        assertEquals(NotePreviewGenerationResult.Generated(target.absolutePath), generator.publish(noteId, rendered))
        assertTrue((rendered as NotePreviewRender.Pixels).png.contentEquals(target.readBytes()))

        assertEquals(NotePreviewGenerationResult.Empty, generator.publish(noteId, NotePreviewRender.Empty))
        assertFalse(target.exists())
        val failure = IllegalStateException("draw failed")
        assertEquals(NotePreviewGenerationResult.Failed(failure), generator.publish(noteId, NotePreviewRender.Failed(failure)))
    }

    /** A render told it was overtaken stops before preparing functions or drawing. */
    @Test
    fun anOvertakenRenderStopsBeforeDrawing() = runBlocking {
        var prepared = 0
        val generator = NotePreviewGenerator(RuntimeEnvironment.getApplication(), fileStore, painter,
            prepareFunctions = { _, _, _ -> prepared += 1; throw IllegalStateException("not reached") })

        val rendered = generator.render(131L, NotePreviewContent(emptyList(), listOf(standardPage()), listOf(mathOnPage(131L)))) { true }

        assertEquals(NotePreviewRender.Superseded, rendered)
        assertEquals(0, prepared)
        assertEquals(0, painter.callCount)
        assertFalse(fileStore.previewFile(131L).exists())
    }

    private fun mathOnPage(id: Long) = MathWidget(id = id, bounds = RectF(10f, 10f, 80f, 80f), pageIndex = 1, notePageId = 1L,
        storageRole = MathWidgetStorageRole.NOTE_PAGE)

    @Test
    fun emptyStandardFirstPageDoesNotCreatePreview() {
        val noteId = 101L

        val result = generate(noteId, NotePreviewContent(emptyList(), listOf(standardPage())))

        assertEquals(NotePreviewGenerationResult.Empty, result)
        assertFalse(fileStore.previewFile(noteId).exists())
        assertEquals(0, painter.callCount)
    }

    @Test
    fun cancelledPreviewDoesNotPublishOverExistingImage() = runBlocking {
        val noteId = 120L
        val target = fileStore.previewFile(noteId)
        target.parentFile!!.mkdirs()
        target.writeBytes(byteArrayOf(1, 2, 3, 4))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val cancellableGenerator = NotePreviewGenerator(RuntimeEnvironment.getApplication(), fileStore, painter) {
            entered.complete(Unit)
            release.await()
            MathRenderConfig.Default
        }
        val work = async { cancellableGenerator.generate(noteId,
            NotePreviewContent(listOf(testStroke(0, 1L)), listOf(standardPage()))) }
        entered.await()
        work.cancel()
        withTimeout(2_000) { work.join() }
        release.complete(Unit)
        assertTrue(work.isCancelled)
        assertEquals(listOf<Byte>(1, 2, 3, 4), target.readBytes().toList())
        assertEquals(0, painter.callCount)
    }

    @Test
    fun emptyContentDoesNotCreatePreview() {
        val result = generate(102L, NotePreviewContent(emptyList(), listOf(standardPage())))

        assertEquals(NotePreviewGenerationResult.Empty, result)
    }

    @Test
    fun mathOnlyFirstPageCreatesPreviewWithSharedRenderConfig() {
        val widget = MathWidget(
            id = 12L,
            bounds = RectF(10f, 10f, 80f, 80f),
            pageIndex = 1,
            notePageId = 1L,
            storageRole = MathWidgetStorageRole.NOTE_PAGE,
        )

        val result = generate(
            108L,
            NotePreviewContent(
                strokes = emptyList(),
                pageContents = listOf(standardPage()),
                mathWidgets = listOf(widget),
            ),
        )

        assertTrue(result is NotePreviewGenerationResult.Generated)
        assertEquals(listOf(widget), painter.lastMathWidgets)
        assertEquals(MathRenderConfig.fromDecimalPlaces(10), painter.lastRenderConfig)
    }

    @Test
    fun firstPageStrokeCreatesPreviewUsingPageFrame() {
        val result = generate(
            103L,
            NotePreviewContent(
                strokes = listOf(testStroke(pageIndex = 0, pageId = 1L)),
                pageContents = listOf(standardPage(width = 200f, height = 100f)),
            ),
        )

        assertTrue(result is NotePreviewGenerationResult.Generated)
        val bitmap = requireNotNull(android.graphics.BitmapFactory.decodeFile(fileStore.previewFile(103L).path))
        assertEquals(1024 to 512, bitmap.width to bitmap.height)
        assertEquals(0, painter.lastPageSpec?.index)
    }

    @Test
    fun anImageAloneOnTheFirstPageCreatesAPreviewThatDrawsIt() {
        fun image(page: PageContentData) = ImageObjectData(id = 1L, pageIndex = page.pageIndex, pageId = page.pageId,
            sourcePath = "images/a.png", xOnPage = 5f, yOnPage = 5f, width = 20f, height = 20f)
        val first = standardPage(pageId = 1L)
        val second = standardPage(pageId = 2L, pageIndex = 1)

        val shown = generate(150L, NotePreviewContent(emptyList(), listOf(first, second), imageObjects = listOf(image(first))))
        assertTrue(shown is NotePreviewGenerationResult.Generated)
        assertEquals(listOf(image(first)), painter.lastImages)

        val elsewhere = generate(151L, NotePreviewContent(emptyList(), listOf(first, second), imageObjects = listOf(image(second))))
        assertEquals(NotePreviewGenerationResult.Empty, elsewhere)
    }

    @Test
    fun previewsHaveThePagesProportions() {
        fun size(width: Float, height: Float) =
            resolvePreviewPageFrame(width, height).let { it.widthPx to it.heightPx }
        assertEquals(724 to 1024, size(794f, 1123f))
        assertEquals(1024 to 724, size(1123f, 794f))
        assertEquals(1024 to 1024, size(300f, 300f))
        // A strip keeps a readable width and shows its start.
        assertEquals(128 to 1024, size(100f, 100_000f))
        assertEquals(1024 to 128, size(100_000f, 100f))
        assertEquals(1.28f, resolvePreviewPageFrame(100f, 100_000f).scale, 0.001f)
    }

    /** The painter of this test draws nothing, so every pixel is what the generator laid down. */
    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun previewsHaveNoTransparentEdge() {
        generate(140L, NotePreviewContent(listOf(testStroke(0, 1L)), listOf(standardPage(width = 333f, height = 777f))))
        val bitmap = requireNotNull(android.graphics.BitmapFactory.decodeFile(fileStore.previewFile(140L).path))
        val right = bitmap.width - 1
        val bottom = bitmap.height - 1
        for ((x, y) in listOf(0 to 0, right to 0, 0 to bottom, right to bottom)) {
            assertEquals("pixel $x,$y", 255, Color.alpha(bitmap.getPixel(x, y)))
        }
    }

    @Test
    fun secondPageStrokeDoesNotAffectPreview() {
        val result = generate(
            104L,
            NotePreviewContent(
                strokes = listOf(testStroke(pageIndex = 1, pageId = 2L)),
                pageContents = listOf(standardPage(pageId = 1L), standardPage(pageId = 2L, pageIndex = 1)),
            ),
        )

        assertEquals(NotePreviewGenerationResult.Empty, result)
        assertEquals(0, painter.callCount)
    }

    @Test
    fun laterPageWidthIsRetainedWhenRenderingFirstPage() {
        val result = generate(
            105L,
            NotePreviewContent(
                strokes = listOf(testStroke(pageIndex = 0, pageId = 1L)),
                pageContents = listOf(
                    standardPage(pageId = 1L, width = 100f),
                    standardPage(pageId = 2L, pageIndex = 1, width = 200f),
                ),
            ),
        )

        assertTrue(result is NotePreviewGenerationResult.Generated)
        assertEquals(50f, requireNotNull(painter.lastPageRect).left)
    }

    @Test
    fun emptyRegenerationRemovesOldPreviewFile() {
        val noteId = 106L
        assertTrue(
            generate(
                noteId,
                NotePreviewContent(listOf(testStroke(pageIndex = 0, pageId = 1L)), listOf(standardPage())),
            ) is NotePreviewGenerationResult.Generated,
        )

        val result = generate(noteId, NotePreviewContent(emptyList(), listOf(standardPage())))

        assertEquals(NotePreviewGenerationResult.Empty, result)
        assertFalse(fileStore.previewFile(noteId).exists())
    }

    @Test
    fun failedRenderDoesNotReplaceExistingPreview() {
        val noteId = 107L
        val preview = fileStore.previewFile(noteId)
        preview.parentFile?.mkdirs()
        preview.writeBytes(byteArrayOf(1, 2, 3))
        painter.status = PdfBackgroundRenderStatus.Failed

        val result = generate(
            noteId,
            NotePreviewContent(emptyList(), listOf(pdfPage())),
        )

        assertTrue(result is NotePreviewGenerationResult.Failed)
        assertTrue(preview.readBytes().contentEquals(byteArrayOf(1, 2, 3)))
    }

    private fun standardPage(
        pageId: Long = 1L,
        pageIndex: Int = 0,
        width: Float = 100f,
        height: Float = 100f,
    ) = PageContentData(pageId = pageId, pageIndex = pageIndex, pageSize = PageSizeData(width, height))

    private fun generate(noteId: Long, content: NotePreviewContent): NotePreviewGenerationResult = runBlocking {
        generator.generate(noteId, content)
    }

    private fun pdfPage() = PageContentData(
        pageIndex = 0,
        type = PageContentType.PDF,
        sourcePath = "missing.pdf",
        sourcePageWidth = 100f,
        sourcePageHeight = 100f,
    ).copy(pageId = 1L)

    private fun testStroke(pageIndex: Int, pageId: Long): Stroke = Stroke(
        id = pageIndex + 1,
        brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
        inkStroke = allocateWithoutConstructor(InkStroke::class.java),
        bounds = RectF(10f, 10f, 20f, 20f),
        points = listOf(StrokePoint(10f, 10f, 1f, 0L)),
        pageIndex = pageIndex,
        coordinateSpace = StrokeCoordinateSpace.PageLocal,
        pageId = pageId,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null) as sun.misc.Unsafe
        return unsafe.allocateInstance(clazz) as T
    }

    private class RecordingPainter : NotePreviewPagePainter {
        var status: PdfBackgroundRenderStatus = PdfBackgroundRenderStatus.NotRequested
        var callCount = 0
        var lastPageSpec: PageSpec? = null
        var lastPageRect: RectF? = null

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
            imageObjects: List<ImageObjectData>,
        ): PdfBackgroundRenderStatus {
            callCount += 1
            lastPageSpec = pageSpec
            lastPageRect = pageLayout.pageRect(pageSpec)
            lastMathWidgets = mathWidgets
            lastRenderConfig = mathRenderConfig
            lastImages = imageObjects
            return status
        }

        var lastMathWidgets: List<MathWidget> = emptyList()
        var lastImages: List<ImageObjectData> = emptyList()
        var lastRenderConfig: MathRenderConfig? = null
    }
}
