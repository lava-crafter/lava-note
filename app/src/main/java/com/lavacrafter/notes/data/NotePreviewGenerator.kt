// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.AtomicFile
import android.util.Log
import com.lavacrafter.notes.NotePdfPagePainter
import com.lavacrafter.notes.NotePreviewPagePainter
import com.lavacrafter.notes.PdfBackgroundRenderStatus
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.isRenderableOnMainNote
import com.lavacrafter.notes.math.matchesCanvasNotePage
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.roundToInt

internal data class NotePreviewContent(
    val strokes: List<Stroke>,
    val pageContents: List<PageContentData>,
    val mathWidgets: List<MathWidget> = emptyList(),
    val imageObjects: List<ImageObjectData> = emptyList(),
)

/** Builds a preview's native ink from data read earlier; runs without the note lock. */
internal typealias NotePreviewBuild = () -> NotePreviewContent

/** Reads a preview's input under the note lock and returns how to build it. */
internal typealias NotePreviewInputReader = () -> NotePreviewBuild

/**
 * A preview drawn and encoded without writing anything: the repository renders outside
 * the note lock and [NotePreviewGenerator.publish]es under it.
 */
internal sealed interface NotePreviewRender {
    class Pixels(val png: ByteArray) : NotePreviewRender
    data object Empty : NotePreviewRender
    class Failed(val cause: Throwable) : NotePreviewRender
    /** Stopped because a newer preview was published meanwhile; never published. */
    data object Superseded : NotePreviewRender
}

sealed interface NotePreviewGenerationResult {
    data class Generated(val path: String) : NotePreviewGenerationResult
    data object Empty : NotePreviewGenerationResult
    data class Failed(val cause: Throwable) : NotePreviewGenerationResult
}

/** Renders the active branch's first physical page without owning preview publication decisions. */
internal class NotePreviewGenerator(
    context: Context,
    private val fileStore: NoteContentFileStore,
    /**
     * Null draws each preview with a painter of its own. Previews are drawn without the
     * note lock, so two of the same note can draw at once, and a painter is not safe to share: it
     * restyles its paper paint per page and caches ink renderers. Tests pass one painter.
     */
    private val pagePainter: NotePreviewPagePainter? = null,
    private val prepareFunctions: suspend (List<MathWidget>, android.graphics.RectF, Float) -> com.lavacrafter.notes.math.MathPreparedFunctions =
        // A missing plugin or a timeout keeps the previous thumbnail (never one without the curve); a function
        // the plugin answers it cannot draw is drawn as unsupported, so the thumbnail still updates.
        com.lavacrafter.notes.math.compute.MathFunctionPreparer(context)::prepareViewport,
    private val renderConfigProvider: suspend () -> MathRenderConfig = {
        MathRenderConfig.fromDecimalPlaces(AppPreferences(context.applicationContext).mathDecimalPlaces.first())
    },
) {
    private val applicationContext = context.applicationContext

    suspend fun generate(noteId: Long, content: NotePreviewContent): NotePreviewGenerationResult {
        val rendered = render(noteId, content)
        currentCoroutineContext().ensureActive()
        return publish(noteId, rendered)
    }

    /**
     * Draws [content]'s first page and encodes it as PNG. Writes nothing. [superseded] is asked
     * before each costly step (preparing functions, drawing, encoding); once it answers true the
     * render stops with [NotePreviewRender.Superseded].
     */
    suspend fun render(
        noteId: Long,
        content: NotePreviewContent,
        superseded: () -> Boolean = { false },
    ): NotePreviewRender {
        val generationContext = currentCoroutineContext()
        generationContext.ensureActive()
        val mathWidgets = com.lavacrafter.notes.math.snapshotMathRenderWidgets(content.mathWidgets)
        val pageLayout = PageLayout.build(
            pageContents = content.pageContents,
            defaultPageWidthPx = DEFAULT_PAGE_WIDTH_PX,
            defaultPageHeightPx = DEFAULT_PAGE_HEIGHT_PX,
            pageGapPx = 0f,
        )
        val firstPage = pageLayout.pageSpec(0) ?: return NotePreviewRender.Empty
        if (!hasEligibleFirstPageContent(content.copy(mathWidgets = mathWidgets), firstPage)) {
            return NotePreviewRender.Empty
        }
        if (superseded()) return NotePreviewRender.Superseded

        val preparedFunctions = try {
            prepareFunctions(com.lavacrafter.notes.resolveRenderableMathWidgetsForPage(mathWidgets, firstPage.pageId, firstPage.index, pageLayout.pageRect(firstPage), pageLayout), pageLayout.pageRect(firstPage), 1f)
        } catch (error: Throwable) {
            if (error is java.util.concurrent.CancellationException) throw error
            return NotePreviewRender.Failed(error)
        }
        generationContext.ensureActive()
        if (superseded()) return NotePreviewRender.Superseded

        val frame = resolvePreviewPageFrame(firstPage.widthPx, firstPage.heightPx)
        val bitmap = try {
            Bitmap.createBitmap(frame.widthPx, frame.heightPx, Bitmap.Config.ARGB_8888)
        } catch (error: Throwable) {
            return NotePreviewRender.Failed(error)
        }
        try {
            return com.lavacrafter.notes.ink.withBitmapCanvas(bitmap) { canvas ->
                // The page may end inside the last pixel row or column: no edge stays see-through.
                canvas.drawColor(android.graphics.Color.WHITE)
                val drawingData = DrawingData().apply { strokes.addAll(content.strokes) }
                val handlesByPath = linkedMapOf<String, com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle>()
                val pdfStatus = try {
                    canvas.save()
                    try {
                        canvas.scale(frame.scale, frame.scale)
                        canvas.clipRect(0f, 0f, firstPage.widthPx, firstPage.heightPx)
                        (pagePainter ?: NotePdfPagePainter(applicationContext, retainInkCacheBetweenPages = false)).drawPdfAndInkPage(
                            canvas = canvas,
                            noteId = noteId,
                            drawingData = drawingData,
                            pageLayout = pageLayout,
                            pageSpec = firstPage,
                            canvasConfig = CanvasConfig(),
                            pageContents = content.pageContents,
                            noteContentFileStore = fileStore,
                            handlesByPath = handlesByPath,
                            mathWidgets = mathWidgets,
                            mathRenderConfig = renderConfigProvider(),
                            outputScale = frame.scale,
                            preparedFunctions = preparedFunctions,
                            imageObjects = content.imageObjects,
                        )
                    } finally {
                        canvas.restore()
                    }
                } catch (error: Throwable) {
                    if (error is java.util.concurrent.CancellationException) throw error
                    return NotePreviewRender.Failed(error)
                } finally {
                    handlesByPath.values.forEach { handle -> runCatching { handle.close() } }
                }
                if (pdfStatus == PdfBackgroundRenderStatus.Failed) {
                    return NotePreviewRender.Failed(
                        IllegalStateException("Unable to render first-page PDF for noteId=$noteId"),
                    )
                }
                generationContext.ensureActive()
                if (superseded()) return NotePreviewRender.Superseded
                try {
                    val png = java.io.ByteArrayOutputStream()
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, png)) {
                        throw IOException("Unable to encode preview PNG")
                    }
                    Log.d(
                        TAG,
                        "render success noteId=$noteId strokes=${content.strokes.size} pageCount=${content.pageContents.size} bytes=${png.size()}",
                    )
                    NotePreviewRender.Pixels(png.toByteArray())
                } catch (error: Throwable) {
                    if (error is java.util.concurrent.CancellationException) throw error
                    NotePreviewRender.Failed(error)
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    /** Writes [render] to the note's preview file, or deletes the file for [NotePreviewRender.Empty]. */
    fun publish(noteId: Long, render: NotePreviewRender): NotePreviewGenerationResult = when (render) {
        is NotePreviewRender.Failed -> NotePreviewGenerationResult.Failed(render.cause)
        NotePreviewRender.Superseded -> throw IllegalArgumentException("A superseded render is never published")
        NotePreviewRender.Empty -> emptyPreview(noteId)
        is NotePreviewRender.Pixels -> {
            val previewFile = fileStore.previewFile(noteId)
            try {
                writeAtomically(previewFile, render.png)
                NotePreviewGenerationResult.Generated(previewFile.absolutePath)
            } catch (error: Throwable) {
                NotePreviewGenerationResult.Failed(error)
            }
        }
    }

    private fun hasEligibleFirstPageContent(
        content: NotePreviewContent,
        firstPage: com.lavacrafter.notes.model.PageSpec,
    ): Boolean {
        if (firstPage.content.type == PageContentType.PDF) {
            return true
        }
        return content.strokes.any { stroke ->
            if (stroke.pageId > 0L) stroke.pageId == firstPage.pageId else stroke.pageIndex == firstPage.index
        } || content.mathWidgets.any { widget ->
            widget.isRenderableOnMainNote() && widget.matchesCanvasNotePage(firstPage.pageId, firstPage.index)
        } || content.imageObjects.any { image ->
            if (image.pageId > 0L) image.pageId == firstPage.pageId else image.pageIndex == firstPage.index
        }
    }

    private fun emptyPreview(noteId: Long): NotePreviewGenerationResult = try {
        val previewFile = fileStore.previewFile(noteId)
        if (previewFile.exists() && !previewFile.delete()) {
            throw IOException("Unable to delete empty preview ${previewFile.absolutePath}")
        }
        NotePreviewGenerationResult.Empty
    } catch (error: Throwable) {
        NotePreviewGenerationResult.Failed(error)
    }

    private fun writeAtomically(target: java.io.File, png: ByteArray) {
        val parent = target.parentFile ?: throw IOException("Preview file missing parent: ${target.absolutePath}")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Unable to create preview directory: ${parent.absolutePath}")
        }
        val atomicFile = AtomicFile(target)
        var output: java.io.FileOutputStream? = null
        try {
            output = atomicFile.startWrite()
            output.write(png)
            atomicFile.finishWrite(output)
            output = null
        } catch (error: Throwable) {
            output?.let(atomicFile::failWrite)
            throw error
        }
    }

    private companion object {
        const val TAG = "NotePreviewGenerator"
    }
}

/** The size of a preview and the scale its page is drawn at. */
internal data class PreviewPageFrame(val widthPx: Int, val heightPx: Int, val scale: Float)

/** The preview has the page's proportions, without margins; only an extreme strip is cut at its end. */
internal fun resolvePreviewPageFrame(pageWidth: Float, pageHeight: Float): PreviewPageFrame {
    require(pageWidth > 0f)
    require(pageHeight > 0f)
    // Of a page longer than this many times its width, or the other way round, the start is shown.
    val shownWidth = minOf(pageWidth, pageHeight * PREVIEW_MAX_ASPECT)
    val shownHeight = minOf(pageHeight, pageWidth * PREVIEW_MAX_ASPECT)
    val scale = PREVIEW_LONG_EDGE_PX / maxOf(shownWidth, shownHeight)
    return PreviewPageFrame(
        widthPx = (shownWidth * scale).roundToInt().coerceIn(1, PREVIEW_LONG_EDGE_PX),
        heightPx = (shownHeight * scale).roundToInt().coerceIn(1, PREVIEW_LONG_EDGE_PX),
        scale = scale,
    )
}

/** Sharp in a grid cell on a phone with 3.75 pixels per dp, and when one preview is shown larger. */
internal const val PREVIEW_LONG_EDGE_PX = 1024
private const val PREVIEW_MAX_ASPECT = 8f
