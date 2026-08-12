package com.lavacrafter.notes.ink.pdf

import android.content.Context
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import com.lavacrafter.notes.ink.pdf.internal.PdfiumDocumentHandle
import java.util.LinkedHashMap

internal interface PdfSimpleRasterizer : AutoCloseable {
    fun rasterize(
        request: PdfSimpleRasterRequest,
        isCanceled: () -> Boolean,
    ): PdfBackendRenderResult

    fun closeSource(sourceRevision: PdfSourceRevision) = Unit

    override fun close() = Unit
}

/** Typed Pdfium implementation used only by the one-worker Simple Tile coordinator. */
internal class PdfSimplePdfiumRasterizer(context: Context) : PdfSimpleRasterizer {
    private companion object {
        const val DOCUMENT_HOLD_LIMIT: Int = 4
    }

    private val backend = PdfiumBackend(context.applicationContext)
    private val handleLock = Any()
    private val handles = LinkedHashMap<PdfSourceRevision, PdfiumDocumentHandle>(8, 0.75f, true)
    private var closed = false

    override fun rasterize(
        request: PdfSimpleRasterRequest,
        isCanceled: () -> Boolean,
    ): PdfBackendRenderResult {
        if (isCanceled()) return PdfBackendRenderResult.StaleOrCanceled
        if (!request.sourceFile.isFile || PdfSourceRevision.from(request.sourceFile) != request.key.sourceRevision) {
            return PdfBackendRenderResult.InvalidSourceOrPage
        }
        val handle = obtainHandle(request) ?: return PdfBackendRenderResult.InvalidSourceOrPage
        return backend.renderPage(
            handle = handle,
            pageIndex = request.key.identity.pageIndex,
            widthPx = request.widthPx,
            heightPx = request.heightPx,
            renderScale = request.renderScale,
            offsetX = request.offsetX,
            offsetY = request.offsetY,
            isCanceled = isCanceled,
        )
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

    private fun obtainHandle(request: PdfSimpleRasterRequest): PdfiumDocumentHandle? {
        val evicted = ArrayList<PdfiumDocumentHandle>()
        val handle = synchronized(handleLock) {
            if (closed) return null
            val existing = handles[request.key.sourceRevision]
            if (existing != null) {
                existing
            } else {
                val opened = backend.openDocument(request.sourceFile) ?: return@synchronized null
                handles[request.key.sourceRevision] = opened
                while (handles.size > DOCUMENT_HOLD_LIMIT) {
                    val eldestKey = handles.entries.first().key
                    handles.remove(eldestKey)?.let(evicted::add)
                }
                opened
            }
        }
        evicted.forEach(PdfiumDocumentHandle::close)
        return handle
    }
}
