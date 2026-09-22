package com.lavacrafter.notes.canvas.scene

import com.lavacrafter.notes.performance.CanvasPerformanceMetrics

/**
 * Orders document content independently from the Android View hierarchy. Resource-specific
 * renderers keep ownership of their caches; this class only owns composition order.
 */
internal class CanvasDocumentCompositor {
    fun compose(
        snapshot: CanvasSceneSnapshot,
        renderer: (CanvasSceneLayerDescriptor) -> Unit,
    ) {
        CanvasSceneLayerOrder.ordered(snapshot.layers).forEach(renderer)
    }

    fun contentNodes(snapshot: CanvasSceneSnapshot): List<CanvasSceneLayerDescriptor> {
        CanvasPerformanceMetrics.recordContentSort()
        return CanvasSceneLayerOrder.ordered(snapshot.layers)
            .filter { it.band == CanvasSceneLayerBand.Content }
    }

    fun hitTestNodes(snapshot: CanvasSceneSnapshot): List<CanvasSceneLayerDescriptor> {
        return CanvasSceneLayerOrder.hitTestOrder(snapshot.layers)
            .filter { it.band == CanvasSceneLayerBand.Content }
    }
}
