// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.render

internal interface CanvasRenderParticipant {
    val resourceKind: CanvasRenderResourceKind

    fun onRenderEvent(context: CanvasRenderContext, event: CanvasRenderEvent): CanvasRenderUiUpdate

    fun onDetached()

    fun onRenderingActiveChanged(active: Boolean) = Unit

    fun trimMemory(level: Int)
}
