// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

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

/** Documents shared by every pane's rasterizer in this process; see [SharedDocumentRegistry]. */
internal object PdfSharedDocuments {
    val registry = SharedDocumentRegistry<PdfSourceRevision, PdfiumDocumentHandle>(PdfiumDocumentHandle::close)
}

/** Typed Pdfium implementation used only by the one-worker PDF Tile coordinator. */
internal class PdfPdfiumRasterizer(
    context: Context,
    private val documents: SharedDocumentRegistry<PdfSourceRevision, PdfiumDocumentHandle> = PdfSharedDocuments.registry,
) : PdfRasterizer {
    private companion object {
        /** Per-pane lease limit; panes on the same revision share one document. */
        const val DOCUMENT_HOLD_LIMIT: Int = 4
    }

    private val backend = PdfiumBackend(context.applicationContext)
    private val handleLock = Any()
    private val leases = LinkedHashMap<PdfSourceRevision, SharedDocumentRegistry<PdfSourceRevision, PdfiumDocumentHandle>.Lease>(8, 0.75f, true)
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
        val lease = synchronized(handleLock) { leases.remove(sourceRevision) }
        lease?.release()
    }

    override fun close() {
        val toRelease = synchronized(handleLock) {
            if (closed) return
            closed = true
            leases.values.toList().also { leases.clear() }
        }
        toRelease.forEach { it.release() }
    }

    private fun obtainHandle(request: PdfRasterRequest): PdfiumDocumentOpenResult {
        val evicted = ArrayList<SharedDocumentRegistry<PdfSourceRevision, PdfiumDocumentHandle>.Lease>()
        val result = synchronized(handleLock) {
            if (closed) {
                PdfiumDocumentOpenResult.InvalidSource
            } else {
                val revision = request.key.sourceRevision
                val existing = leases[revision]
                if (existing != null) {
                    PdfiumDocumentOpenResult.Success(existing.handle)
                } else {
                    var failure: PdfiumDocumentOpenResult? = null
                    val lease = documents.acquire(revision) {
                        when (val opened = backend.openDocumentResult(request.sourceFile)) {
                            is PdfiumDocumentOpenResult.Success -> opened.handle
                            PdfiumDocumentOpenResult.InvalidSource,
                            PdfiumDocumentOpenResult.OutOfMemory,
                            is PdfiumDocumentOpenResult.RenderError,
                            -> {
                                failure = opened
                                null
                            }
                        }
                    }
                    if (lease == null) {
                        checkNotNull(failure)
                    } else {
                        leases[revision] = lease
                        while (leases.size > DOCUMENT_HOLD_LIMIT) {
                            val eldestKey = leases.entries.first().key
                            leases.remove(eldestKey)?.let(evicted::add)
                        }
                        PdfiumDocumentOpenResult.Success(lease.handle)
                    }
                }
            }
        }
        evicted.forEach { it.release() }
        return result
    }
}
