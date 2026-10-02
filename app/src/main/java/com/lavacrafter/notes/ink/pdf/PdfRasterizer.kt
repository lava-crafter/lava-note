package com.lavacrafter.notes.ink.pdf

import android.content.Context
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentOpenResult
import com.lavacrafter.notes.performance.RenderAllocationProbe
import java.util.LinkedHashMap

internal interface PdfRasterizer : AutoCloseable {
    fun rasterize(
        request: PdfRasterRequest,
        isCanceled: () -> Boolean,
    ): PdfBackendRenderResult

    fun closeSource(sourceRevision: PdfSourceRevision) = Unit

    override fun close() = Unit
}

/** Typed Pdfium implementation used only by the one-worker PDF Tile coordinator. */
internal class PdfPdfiumRasterizer(context: Context) : PdfRasterizer {
    private companion object {
        const val DOCUMENT_HOLD_LIMIT: Int = 4
    }

    private val backend = PdfiumBackend(context.applicationContext)
    private val handleLock = Any()
    private val handles = LinkedHashMap<PdfSourceRevision, PdfiumDocumentHandle>(8, 0.75f, true)
    private var closed = false

    override fun rasterize(
        request: PdfRasterRequest,
        isCanceled: () -> Boolean,
    ): PdfBackendRenderResult {
        if (isCanceled()) return PdfBackendRenderResult.StaleOrCanceled
        if (!request.sourceFile.isFile || PdfSourceRevision.from(request.sourceFile) != request.key.sourceRevision) {
            return PdfBackendRenderResult.InvalidSource
        }
        return when (val opened = obtainHandle(request)) {
            is PdfiumDocumentOpenResult.Success -> backend.renderPage(
                handle = opened.handle,
                pageIndex = request.key.identity.pageIndex,
                widthPx = request.widthPx,
                heightPx = request.heightPx,
                renderScale = request.renderScale,
                offsetX = request.offsetX,
                offsetY = request.offsetY,
                isCanceled = isCanceled,
                allocationObserver = RenderAllocationProbe,
            )

            PdfiumDocumentOpenResult.InvalidSource -> PdfBackendRenderResult.InvalidSource
            PdfiumDocumentOpenResult.OutOfMemory -> PdfBackendRenderResult.OutOfMemory
            is PdfiumDocumentOpenResult.RenderError -> PdfBackendRenderResult.RenderError(opened.cause)
        }
    }

    override fun closeSource(sourceRevision: PdfSourceRevision) {
        val handle = synchronized(handleLock) { handles.remove(sourceRevision) }
        handle?.close()
    }

    override fun close() {
        val toClose = synchronized(handleLock) {
            if (closed) return
            closed = true
            handles.values.toList().also { handles.clear() }
        }
        toClose.forEach(PdfiumDocumentHandle::close)
    }

    private fun obtainHandle(request: PdfRasterRequest): PdfiumDocumentOpenResult {
        val evicted = ArrayList<PdfiumDocumentHandle>()
        val result = synchronized(handleLock) {
            if (closed) {
                PdfiumDocumentOpenResult.InvalidSource
            } else {
                val existing = handles[request.key.sourceRevision]
                if (existing != null) {
                    PdfiumDocumentOpenResult.Success(existing)
                } else {
                    when (val opened = backend.openDocumentResult(request.sourceFile)) {
                        is PdfiumDocumentOpenResult.Success -> {
                            handles[request.key.sourceRevision] = opened.handle
                            while (handles.size > DOCUMENT_HOLD_LIMIT) {
                                val eldestKey = handles.entries.first().key
                                handles.remove(eldestKey)?.let(evicted::add)
                            }
                            opened
                        }

                        PdfiumDocumentOpenResult.InvalidSource,
                        PdfiumDocumentOpenResult.OutOfMemory,
                        is PdfiumDocumentOpenResult.RenderError,
                        -> opened
                    }
                }
            }
        }
        evicted.forEach(PdfiumDocumentHandle::close)
        return result
    }
}
