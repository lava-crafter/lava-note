package com.lavacrafter.notes.ink.pdf.internal

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.os.ParcelFileDescriptor
import android.util.Log
import com.lavacrafter.notes.ink.pdf.PdfBackendRenderResult
import com.lavacrafter.notes.ink.pdf.PdfRenderScalePolicy
import com.lavacrafter.notes.performance.RenderAllocationProbe
import io.legere.pdfiumandroid.PdfDocument
import io.legere.pdfiumandroid.PdfPage
import io.legere.pdfiumandroid.PdfTextPage
import io.legere.pdfiumandroid.PdfiumCore
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.max
import kotlin.math.min

internal sealed interface PdfiumDocumentOpenResult {
    data class Success(val handle: PdfiumDocumentHandle) : PdfiumDocumentOpenResult
    data object InvalidSource : PdfiumDocumentOpenResult
    data object OutOfMemory : PdfiumDocumentOpenResult
    data class RenderError(val cause: Throwable) : PdfiumDocumentOpenResult
}

/** Typed PdfiumAndroidKt 2.0.3 adapter. Raster flags are intentionally independent of quality. */
internal class PdfiumBackend(context: Context) {
    data class PdfPageDimensions(
        val width: Int,
        val height: Int,
    )

    companion object {
        private const val TAG: String = "PdfiumBackend"
        private const val PAGE_SIZE_DPI: Int = 72
        private const val MAX_RENDER_DIMENSION: Int = PdfRenderScalePolicy.MAX_RENDER_DIMENSION
    }

    private val core: PdfiumCore by lazy(LazyThreadSafetyMode.NONE) { PdfiumCore(context.applicationContext) }

    /** Compatibility wrapper for non-coordinator callers; the coordinator uses the typed result. */
    fun openDocument(file: File): PdfiumDocumentHandle? =
        (openDocumentResult(file) as? PdfiumDocumentOpenResult.Success)?.handle

    fun openDocumentResult(file: File): PdfiumDocumentOpenResult {
        if (!file.isFile) {
            Log.w(TAG, "Skipping missing PDF file: ${file.absolutePath}")
            return PdfiumDocumentOpenResult.InvalidSource
        }
        val descriptor = try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "Unable to allocate descriptor for ${file.absolutePath}", oom)
            return PdfiumDocumentOpenResult.OutOfMemory
        } catch (throwable: Throwable) {
            Log.w(TAG, "Unable to open descriptor for ${file.absolutePath}", throwable)
            return if (file.isFile) {
                PdfiumDocumentOpenResult.RenderError(throwable)
            } else {
                PdfiumDocumentOpenResult.InvalidSource
            }
        }
        val document = try {
            core.newDocument(descriptor)
        } catch (oom: OutOfMemoryError) {
            descriptor.closeQuietly()
            Log.w(TAG, "Unable to allocate PDF document: ${file.absolutePath}", oom)
            return PdfiumDocumentOpenResult.OutOfMemory
        } catch (throwable: Throwable) {
            descriptor.closeQuietly()
            Log.w(TAG, "Unable to open PDF document: ${file.absolutePath}", throwable)
            return if (file.isFile) {
                PdfiumDocumentOpenResult.RenderError(throwable)
            } else {
                PdfiumDocumentOpenResult.InvalidSource
            }
        }
        val pageCount = try {
            document.getPageCount()
        } catch (oom: OutOfMemoryError) {
            document.closeQuietly()
            descriptor.closeQuietly()
            Log.w(TAG, "Unable to allocate page metadata for ${file.absolutePath}", oom)
            return PdfiumDocumentOpenResult.OutOfMemory
        } catch (throwable: Throwable) {
            document.closeQuietly()
            descriptor.closeQuietly()
            Log.w(TAG, "Unable to read page count for ${file.absolutePath}", throwable)
            return if (file.isFile) {
                PdfiumDocumentOpenResult.RenderError(throwable)
            } else {
                PdfiumDocumentOpenResult.InvalidSource
            }
        }
        if (pageCount <= 0) Log.w(TAG, "Pdfium returned non-positive page count for ${file.absolutePath}")
        return PdfiumDocumentOpenResult.Success(PdfiumDocumentHandle(this, descriptor, document, pageCount, file))
    }

    fun renderPage(
        handle: PdfiumDocumentHandle,
        pageIndex: Int,
        widthPx: Int,
        heightPx: Int,
        renderScale: Float = 1f,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
        isCanceled: () -> Boolean = { false },
        allocationObserver: RenderAllocationProbe? = null,
    ): PdfBackendRenderResult {
        if (isCanceled()) return PdfBackendRenderResult.StaleOrCanceled
        if (pageIndex !in 0 until handle.pageCount) return PdfBackendRenderResult.InvalidPage
        val bitmap = try {
            com.lavacrafter.notes.ink.RenderBitmapAllocation.create(clampDimension(widthPx), clampDimension(heightPx))
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "Bitmap allocation failed for page=$pageIndex", oom)
            return PdfBackendRenderResult.OutOfMemory
        }
        allocationObserver?.allocated("pdf", bitmap)
        try {
            bitmap.eraseColor(Color.TRANSPARENT)
            val rendered = handle.withLockedDocument {
                if (isCanceled()) return@withLockedDocument false
                val page = requireNotNull(handle.document.openPage(pageIndex)) {
                    "Unable to open PDF page $pageIndex"
                }
                page.use {
                    renderBitmapRegion(
                        page = page,
                        bitmap = bitmap,
                        renderScale = renderScale,
                        offsetX = offsetX,
                        offsetY = offsetY,
                    )
                }
                true
            }
            if (!rendered || isCanceled()) {
                bitmap.recycleIfNeeded(allocationObserver)
                return PdfBackendRenderResult.StaleOrCanceled
            }
            return PdfBackendRenderResult.Success(bitmap)
        } catch (oom: OutOfMemoryError) {
            bitmap.recycleIfNeeded(allocationObserver)
            Log.w(TAG, "Rendering OOM for page=$pageIndex", oom)
            return PdfBackendRenderResult.OutOfMemory
        } catch (throwable: Throwable) {
            bitmap.recycleIfNeeded(allocationObserver)
            Log.w(TAG, "Rendering failed for page=$pageIndex", throwable)
            return PdfBackendRenderResult.RenderError(throwable)
        }
    }

    fun getPageDimensions(handle: PdfiumDocumentHandle, pageIndex: Int): PdfPageDimensions? {
        return getPageDimensions(handle, listOf(pageIndex))?.singleOrNull()
    }

    fun getPageTextCharCount(handle: PdfiumDocumentHandle, pageIndex: Int): Int? {
        if (pageIndex !in 0 until handle.pageCount) return null
        return try {
            handle.withLockedDocument {
                val page: PdfPage = requireNotNull(handle.document.openPage(pageIndex)) {
                    "Unable to open PDF page $pageIndex"
                }
                page.use {
                    val textPage: PdfTextPage = requireNotNull(page.openTextPage()) {
                        "Unable to open PDF text page $pageIndex"
                    }
                    textPage.use { it.textPageCountChars() }
                }
            }
        } catch (throwable: Throwable) {
            Log.w(TAG, "Unable to read Pdfium text count for page=$pageIndex", throwable)
            null
        }
    }

    /** Reads all requested dimensions without opening pages solely to inspect geometry. */
    fun getPageDimensions(handle: PdfiumDocumentHandle, pageIndices: List<Int>): List<PdfPageDimensions>? {
        if (pageIndices.any { it !in 0 until handle.pageCount }) return null
        return try {
            handle.withLockedDocument {
                val sizes = handle.document.getPageSizes(PAGE_SIZE_DPI)
                pageIndices.map { pageIndex ->
                    val size = sizes.getOrNull(pageIndex) ?: return@withLockedDocument null
                    PdfPageDimensions(size.width, size.height).takeIf { it.width > 0 && it.height > 0 }
                        ?: return@withLockedDocument null
                }
            }
        } catch (throwable: Throwable) {
            Log.w(TAG, "Unable to read Pdfium page sizes", throwable)
            null
        }
    }

    fun closeDocument(handle: PdfiumDocumentHandle) {
        try {
            handle.document.close()
        } catch (throwable: Throwable) {
            Log.w(TAG, "Failed to close PDF document for ${handle.sourceFile.absolutePath}", throwable)
        } finally {
            handle.parcelFileDescriptor.closeQuietly()
        }
    }

    private fun renderBitmapRegion(
        page: PdfPage,
        bitmap: Bitmap,
        renderScale: Float,
        offsetX: Float,
        offsetY: Float,
    ) {
        val transform = PdfiumRenderContract.transform(renderScale, offsetX, offsetY)
        val matrix = Matrix().apply {
            setScale(transform.scale, transform.scale)
            postTranslate(transform.offsetX, transform.offsetY)
        }
        com.lavacrafter.notes.performance.NativeRasterProbe.event("native-start")
        try { page.renderPageBitmap(
            bitmap = bitmap,
            matrix = matrix,
            clipRect = RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat()),
            renderAnnot = PdfiumRenderContract.RENDER_ANNOTATIONS,
            textMask = PdfiumRenderContract.TEXT_MASK,
            canvasColor = 0,
            pageBackgroundColor = Color.WHITE,
        ) } finally { com.lavacrafter.notes.performance.NativeRasterProbe.event("native-end") }
    }

    private fun Bitmap.recycleIfNeeded(allocationObserver: RenderAllocationProbe?) {
        try {
            if (!isRecycled) recycle()
        } finally {
            if (isRecycled) allocationObserver?.released(this)
        }
    }

    private fun ParcelFileDescriptor.closeQuietly() {
        try {
            close()
        } catch (_: Throwable) {
            // A failing descriptor close must not hide the primary Pdfium error.
        }
    }

    private fun PdfDocument.closeQuietly() {
        try {
            close()
        } catch (_: Throwable) {
            // A failing document close must not hide the primary Pdfium error.
        }
    }

    private fun clampDimension(value: Int): Int = max(1, min(value, MAX_RENDER_DIMENSION))
}

internal object PdfiumRenderContract {
    const val RENDER_ANNOTATIONS: Boolean = true
    const val TEXT_MASK: Boolean = false

    fun transform(renderScale: Float, offsetX: Float, offsetY: Float) = PdfiumRasterTransform(
        scale = renderScale.coerceAtLeast(0.001f),
        offsetX = offsetX,
        offsetY = offsetY,
    )
}

internal data class PdfiumRasterTransform(val scale: Float, val offsetX: Float, val offsetY: Float)

internal class PdfiumDocumentHandle(
    private val backend: PdfiumBackend,
    val parcelFileDescriptor: ParcelFileDescriptor,
    val document: PdfDocument,
    val pageCount: Int,
    val sourceFile: File,
) {
    private val documentLock = ReentrantLock()
    private var closed = false

    fun <T> withLockedDocument(block: () -> T): T {
        documentLock.lock()
        return try {
            check(!closed) { "PDF document is already closed" }
            block()
        } finally {
            documentLock.unlock()
        }
    }

    fun close() {
        documentLock.lock()
        try {
            if (closed) return
            closed = true
            backend.closeDocument(this)
        } finally {
            documentLock.unlock()
        }
    }
}
