// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.scene

/**
 * Orders document content independently from the Android View hierarchy. Resource-specific
 * renderers keep ownership of their caches; this class only owns composition order.
 */
internal class CanvasDocumentCompositor {
    fun compose(
        snapshot: CanvasSceneSnapshot,
        renderer: (CanvasSceneLayerDescriptor) -> Unit,
    ) {
        snapshot.layers.forEach(renderer)
    }

    fun contentNodes(snapshot: CanvasSceneSnapshot): List<CanvasSceneLayerDescriptor> {
        return snapshot.contentNodes
    }

    fun hitTestNodes(snapshot: CanvasSceneSnapshot): List<CanvasSceneLayerDescriptor> {
        return snapshot.hitTestNodes
    }
}
