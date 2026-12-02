// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import com.lavacrafter.notes.canvas.CanvasTransientState
import com.lavacrafter.notes.canvas.CanvasViewportState

internal class CanvasRouteViewportState(
    private val viewportState: CanvasViewportState,
    private val transientState: CanvasTransientState,
) {
    var loadVersion by viewportState::loadVersion
    var appliedLoadVersion by viewportState::appliedLoadVersion
    var scale by viewportState::scale
    var offsetX by viewportState::offsetX
    var offsetY by viewportState::offsetY
    var preciseScreenOriginDocumentX by viewportState::preciseScreenOriginDocumentX
    var preciseScreenOriginDocumentY by viewportState::preciseScreenOriginDocumentY
    var isTransforming by viewportState::isTransforming
    var savedCanvasWidth by viewportState::savedCanvasWidth
    var savedCanvasHeight by viewportState::savedCanvasHeight
    var savedCanvasPageHeight by viewportState::savedCanvasPageHeight
    var toolbarBoundsPx by viewportState::toolbarBoundsPx
    var statusBarHeightPx by viewportState::statusBarHeightPx
    var viewportFlingJob by viewportState::viewportFlingJob
    var initialViewportSet by viewportState::initialViewportSet
    var lastViewportSize by viewportState::lastViewportSize
    var pendingPdfExportOptions by transientState::pendingPdfExportOptions

    companion object {
        fun from(
            viewportState: CanvasViewportState,
            transientState: CanvasTransientState,
        ): CanvasRouteViewportState {
            return CanvasRouteViewportState(
                viewportState = viewportState,
                transientState = transientState,
            )
        }
    }
}
