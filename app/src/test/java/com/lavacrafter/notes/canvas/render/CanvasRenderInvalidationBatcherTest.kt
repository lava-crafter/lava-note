// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.render

import org.junit.Assert.assertEquals
import org.junit.Test

class CanvasRenderInvalidationBatcherTest {
    @Test
    fun multipleRequestsProduceOneFrameInvalidate() {
        val frames = ArrayDeque<Runnable>()
        val delivered = mutableListOf<Set<CanvasRenderResourceKind>>()
        val batcher = CanvasRenderInvalidationBatcher(frames::addLast, delivered::add)

        batcher.request(setOf(CanvasRenderResourceKind.InkHistory))
        batcher.request(setOf(CanvasRenderResourceKind.Pdf))
        assertEquals(1, frames.size)
        frames.removeFirst().run()

        assertEquals(setOf(CanvasRenderResourceKind.InkHistory, CanvasRenderResourceKind.Pdf), delivered.single())
    }

    @Test
    fun detachDropsPendingFrame() {
        val frames = ArrayDeque<Runnable>()
        var delivered = 0
        val batcher = CanvasRenderInvalidationBatcher(frames::addLast) { delivered++ }

        batcher.request(setOf(CanvasRenderResourceKind.Pdf))
        batcher.detach()
        frames.removeFirst().run()

        assertEquals(0, delivered)
    }
}
