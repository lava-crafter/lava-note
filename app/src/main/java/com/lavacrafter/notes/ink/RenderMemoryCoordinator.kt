package com.lavacrafter.notes.ink

import android.content.Context
import android.util.Log
import com.lavacrafter.notes.ink.pdf.PdfRenderCoordinator
import java.util.Collections
import java.util.WeakHashMap

object RenderMemoryCoordinator {
    private const val TAG = "RenderMemory"
    private val historyRenderers = Collections.newSetFromMap(WeakHashMap<InkHistoryRenderer, Boolean>())

    data class Budget(
        val totalBytes: Int,
        val pdfCacheBytes: Int,
        val historyCacheBytes: Int,
        val historyScratchBytes: Int,
        val reserveBytes: Int,
    )

    internal fun resolveBudget(memoryClassMb: Int): Budget {
        val totalMb = (memoryClassMb.coerceAtLeast(128) / 2).coerceIn(96, 384)
        val total = totalMb * 1024 * 1024
        val pdf = (total * 0.30f).toInt()
        val history = (total * 0.45f).toInt()
        val scratch = (total * 0.20f).toInt()
        return Budget(total, pdf, history, scratch, total - pdf - history - scratch)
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

    internal fun currentHistoryResidentBytes(): Long {
        val renderers = synchronized(historyRenderers) { historyRenderers.toList() }
        return renderers.fold(0L) { total, renderer ->
            val bytes = renderer.residentBitmapBytes().coerceAtLeast(0L)
            if (total > Long.MAX_VALUE - bytes) Long.MAX_VALUE else total + bytes
        }
    }

    fun trimMemory(level: Int) {
        val renderers = synchronized(historyRenderers) { historyRenderers.toList() }
        renderers.forEach { renderer -> renderer.trimMemory(level) }
        PdfRenderCoordinator.shared()?.trimMemory(level)
        Log.i(TAG, "trimMemory level=$level historyRenderers=${renderers.size} historyBytes=${currentHistoryResidentBytes()} pdf=${PdfRenderCoordinator.shared()?.memorySummary() ?: "disabled"}")
    }
}
