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

internal data class NotePreviewContent(
    val strokes: List<Stroke>,
    val pageContents: List<PageContentData>,
    val mathWidgets: List<MathWidget> = emptyList(),
)

/** Builds a preview's native ink from data read earlier; runs without the note lock (#141 PR8). */
internal typealias NotePreviewBuild = () -> NotePreviewContent

/** Reads a preview's input under the note lock and returns how to build it. */
internal typealias NotePreviewInputReader = () -> NotePreviewBuild

/**
 * A preview drawn and encoded without writing anything (#141 PR8): the repository renders outside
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
     * Null draws each preview with a painter of its own (#141 PR8). Previews are drawn without the
     * note lock, so two of the same note can draw at once, and a painter is not safe to share: it
     * restyles its paper paint per page and caches ink renderers. Tests pass one painter.
     */
    private val pagePainter: NotePreviewPagePainter? = null,
    private val prepareFunctions: suspend (List<MathWidget>, android.graphics.RectF, Float) -> com.lavacrafter.notes.math.MathPreparedFunctions =
        // A missing plugin or a timeout keeps the previous thumbnail (never one without the curve); a function
        // the plugin answers it cannot draw is drawn as unsupported, so the thumbnail still updates (review H1).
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
            prepareFunctions(com.lavacrafter.notes.resolveRenderableMathWidgetsForPage(mathWidgets, firstPage.pageId, firstPage.index, pageLayout.pageRect(firstPage)), pageLayout.pageRect(firstPage), 1f)
        } catch (error: Throwable) {
            if (error is java.util.concurrent.CancellationException) throw error
            return NotePreviewRender.Failed(error)
        }
        generationContext.ensureActive()
        if (superseded()) return NotePreviewRender.Superseded

        val bitmap = try {
            Bitmap.createBitmap(PREVIEW_SIZE, PREVIEW_SIZE, Bitmap.Config.ARGB_8888)
        } catch (error: Throwable) {
            return NotePreviewRender.Failed(error)
        }
        try {
            return com.lavacrafter.notes.ink.withBitmapCanvas(bitmap) { canvas ->
                val frame = resolvePreviewPageFrame(firstPage.widthPx, firstPage.heightPx)
                val drawingData = DrawingData().apply { strokes.addAll(content.strokes) }
                val handlesByPath = linkedMapOf<String, com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle>()
                val pdfStatus = try {
                    canvas.save()
                    try {
                        canvas.translate(frame.offsetX, frame.offsetY)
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
        const val PREVIEW_SIZE = 512
    }
}

internal data class PreviewPageFrame(val scale: Float, val offsetX: Float, val offsetY: Float)

internal fun resolvePreviewPageFrame(pageWidth: Float, pageHeight: Float): PreviewPageFrame {
    require(pageWidth > 0f)
    require(pageHeight > 0f)
    val previewSize = 512f
    val scale = minOf(previewSize / pageWidth, previewSize / pageHeight)
    return PreviewPageFrame(
        scale = scale,
        offsetX = (previewSize - pageWidth * scale) * 0.5f,
        offsetY = (previewSize - pageHeight * scale) * 0.5f,
    )
}
