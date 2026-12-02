// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.content.ComponentCallbacks2
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.lavacrafter.notes.ink.image.ImageRenderCoordinator
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

object RenderMemoryCoordinator {
    private const val TAG = "RenderMemory"
    private val historyRenderers = Collections.newSetFromMap(WeakHashMap<InkHistoryRenderer, Boolean>())
    private val pdfRenderers = Collections.newSetFromMap(WeakHashMap<PageBackgroundRenderer, Boolean>())
    private val imageRenderCoordinators = Collections.newSetFromMap(WeakHashMap<ImageRenderCoordinator, Boolean>())
    private val processAllocator = AtomicReference<RenderMemoryAllocator?>()
    private val demandClearingTrims = AtomicLong()

    /** Moves when a trim drops the published demands, so the next plan cannot be coalesced with an earlier one. */
    internal fun demandClearingTrimCount(): Long = demandClearingTrims.get()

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
        val pdf = (total * 0.30f).toInt()
        val history = (total * 0.40f).toInt()
        val scratch = (total * 0.15f).toInt()
        val image = (total * 0.10f).toInt()
        return Budget(total, pdf, history, scratch, image, total - pdf - history - scratch - image)
    }

    fun resolveBudget(context: Context): Budget {
        val activityManager = context.applicationContext
            .getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        return resolveBudget(activityManager?.memoryClass ?: 256)
    }

    /** One broker is shared by every rendering surface in this process. */
    internal fun allocator(context: Context): RenderMemoryAllocator {
        processAllocator.get()?.let { return it }
        val budget = resolveBudget(context)
        val created = RenderMemoryAllocator(
            capBytes = budget.totalBytes.toLong(),
            transitionHeadroomBytes = budget.reserveBytes.toLong(),
        )
        return if (processAllocator.compareAndSet(null, created)) created else checkNotNull(processAllocator.get())
    }

    internal fun allocatorSnapshot(context: Context): RenderMemoryAllocator.Snapshot = allocator(context).snapshot()

    internal fun allocatorOwnerUsage(context: Context): List<RenderMemoryAllocator.OwnerUsage> = allocator(context).ownerUsage()

    internal fun allocatorStallDiagnostic(context: Context): Map<String, Any?> = allocator(context).stallDiagnostic()

    internal fun registerConsumer(
        context: Context,
        ownerId: String,
        callbacks: RenderMemoryAllocator.ConsumerCallbacks = RenderMemoryAllocator.ConsumerCallbacks(),
    ): RenderMemoryAllocator.ConsumerHandle = allocator(context).registerConsumer(ownerId, callbacks)

    fun registerHistoryRenderer(renderer: InkHistoryRenderer): InkHistoryRenderer {
        synchronized(historyRenderers) {
            historyRenderers.add(renderer)
        }
        return renderer
    }

    internal fun unregisterHistoryRenderer(renderer: InkHistoryRenderer) {
        synchronized(historyRenderers) {
            historyRenderers.remove(renderer)
        }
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
        val started = SystemClock.elapsedRealtimeNanos()
        renderers.forEach { renderer -> renderer.trimMemory(level) }
        val historyDone = SystemClock.elapsedRealtimeNanos()
        pdfs.forEach { renderer -> renderer.trimMemory(level) }
        val pdfDone = SystemClock.elapsedRealtimeNanos()
        images.forEach { coordinator -> coordinator.trimMemory(level) }
        val imageDone = SystemClock.elapsedRealtimeNanos()
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) demandClearingTrims.incrementAndGet()
        Log.i(
            TAG,
            "trimMemory level=$level historyRenderers=${renderers.size} pdfRenderers=${pdfs.size} " +
                "imageCoordinators=${images.size} historyBytes=${currentHistoryResidentBytes()} " +
                "allocatorBytes=${processAllocator.get()?.snapshot()?.grantedBytes ?: 0L} " +
                "historyMs=${(historyDone - started) / 1_000_000} pdfMs=${(pdfDone - historyDone) / 1_000_000} " +
                "imageMs=${(imageDone - pdfDone) / 1_000_000}",
        )
    }
}
