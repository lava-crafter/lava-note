// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.render

/** Coalesces resource-layer refreshes into at most one host frame callback. */
internal class CanvasRenderInvalidationBatcher(
    private val postFrame: (Runnable) -> Unit,
    private val deliver: (Set<CanvasRenderResourceKind>) -> Unit,
) {
    private val pending = linkedSetOf<CanvasRenderResourceKind>()
    private var posted = false
    private var detached = false

    fun request(resources: Set<CanvasRenderResourceKind>) {
        if (detached || resources.isEmpty()) return
        pending += resources
        if (!posted) {
            posted = true
            postFrame(Runnable(::deliverPending))
        }
    }

    fun clearPending() {
        pending.clear()
    }

    fun detach() {
        detached = true
        pending.clear()
    }

    private fun deliverPending() {
        posted = false
        if (detached || pending.isEmpty()) return
        val resources = pending.toSet()
        pending.clear()
        deliver(resources)
    }
}
