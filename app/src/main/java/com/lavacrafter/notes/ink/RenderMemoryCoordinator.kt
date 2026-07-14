package com.lavacrafter.notes.ink

import com.lavacrafter.notes.ink.pdf.PdfRenderCoordinator
import java.util.Collections
import java.util.WeakHashMap

object RenderMemoryCoordinator {
    private val historyRenderers = Collections.newSetFromMap(WeakHashMap<InkHistoryRenderer, Boolean>())

    fun registerHistoryRenderer(renderer: InkHistoryRenderer): InkHistoryRenderer {
        synchronized(historyRenderers) {
            historyRenderers.add(renderer)
        }
        return renderer
    }

    fun trimMemory(level: Int) {
        val renderers = synchronized(historyRenderers) { historyRenderers.toList() }
        renderers.forEach { renderer -> renderer.trimMemory(level) }
        PdfRenderCoordinator.shared()?.trimMemory(level)
    }
}
