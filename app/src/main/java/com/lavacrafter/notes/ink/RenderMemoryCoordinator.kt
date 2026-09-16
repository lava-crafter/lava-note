package com.lavacrafter.notes.ink

import android.content.Context
import android.util.Log
import com.lavacrafter.notes.ink.image.ImageRenderCoordinator
import java.util.Collections
import java.util.WeakHashMap

object RenderMemoryCoordinator {
    private const val TAG = "RenderMemory"
    // Workspace supports three simultaneous panes. Component limits are per renderer instance,
    // so divide the process pool up front instead of allowing every canvas to claim the full pool.
    private const val MAX_CONCURRENT_CANVAS_SURFACES = 3
    private val historyRenderers = Collections.newSetFromMap(WeakHashMap<InkHistoryRenderer, Boolean>())
    private val pdfRenderers = Collections.newSetFromMap(WeakHashMap<PageBackgroundRenderer, Boolean>())
    private val imageRenderCoordinators = Collections.newSetFromMap(WeakHashMap<ImageRenderCoordinator, Boolean>())

    data class Budget(
        val totalBytes: Int,
        val pdfCacheBytes: Int,
        val historyCacheBytes: Int,
        val historyScratchBytes: Int,
        val imageCacheBytes: Int,
        val reserveBytes: Int,
    )

    internal fun resolveBudget(memoryClassMb: Int): Budget {
        val totalMb = (memoryClassMb.coerceAtLeast(128) / 2).coerceIn(96, 384)
        val total = totalMb * 1024 * 1024
        val pdf = (total * 0.30f / MAX_CONCURRENT_CANVAS_SURFACES).toInt()
        val history = (total * 0.40f / MAX_CONCURRENT_CANVAS_SURFACES).toInt()
        val scratch = (total * 0.15f / MAX_CONCURRENT_CANVAS_SURFACES).toInt()
        val image = (total * 0.10f / MAX_CONCURRENT_CANVAS_SURFACES).toInt()
        return Budget(total, pdf, history, scratch, image, total - pdf - history - scratch - image)
    }

    fun resolveBudget(context: Context): Budget {
        val activityManager = context.applicationContext
            .getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        return resolveBudget(activityManager?.memoryClass ?: 256)
    }

    fun registerHistoryRenderer(renderer: InkHistoryRenderer): InkHistoryRenderer {
        synchronized(historyRenderers) {
            historyRenderers.add(renderer)
        }
        return renderer
    }

    internal fun registerPdfRenderer(renderer: PageBackgroundRenderer) {
        synchronized(pdfRenderers) {
            pdfRenderers.add(renderer)
        }
    }

    internal fun unregisterPdfRenderer(renderer: PageBackgroundRenderer) {
        synchronized(pdfRenderers) {
            pdfRenderers.remove(renderer)
        }
    }

    /** Registers the per-canvas image cache with the application memory-pressure lifecycle. */
    internal fun registerImageRenderCoordinator(coordinator: ImageRenderCoordinator): ImageRenderCoordinator {
        synchronized(imageRenderCoordinators) {
            imageRenderCoordinators.add(coordinator)
        }
        return coordinator
    }

    internal fun unregisterImageRenderCoordinator(coordinator: ImageRenderCoordinator) {
        synchronized(imageRenderCoordinators) {
            imageRenderCoordinators.remove(coordinator)
        }
    }

    internal fun currentHistoryResidentBytes(): Long {
        val renderers = synchronized(historyRenderers) { historyRenderers.toList() }
        return renderers.fold(0L) { total, renderer ->
            val bytes = renderer.residentBitmapBytes().coerceAtLeast(0L)
            if (total > Long.MAX_VALUE - bytes) Long.MAX_VALUE else total + bytes
        }
    }

    fun trimMemory(level: Int) {
        val renderers = synchronized(historyRenderers) { historyRenderers.toList() }
        val pdfs = synchronized(pdfRenderers) { pdfRenderers.toList() }
        val images = synchronized(imageRenderCoordinators) { imageRenderCoordinators.toList() }
        renderers.forEach { renderer -> renderer.trimMemory(level) }
        pdfs.forEach { renderer -> renderer.trimMemory(level) }
        images.forEach { coordinator -> coordinator.trimMemory(level) }
        Log.i(
            TAG,
            "trimMemory level=$level historyRenderers=${renderers.size} pdfRenderers=${pdfs.size} " +
                "imageCoordinators=${images.size} historyBytes=${currentHistoryResidentBytes()}",
        )
    }
}
