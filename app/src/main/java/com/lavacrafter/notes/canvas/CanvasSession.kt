// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import androidx.compose.runtime.Stable
import com.lavacrafter.notes.canvas.image.CanvasImageImportController
import com.lavacrafter.notes.canvas.CanvasLoadController
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.math.CanvasMathController
import com.lavacrafter.notes.canvas.selection.ImageSelectionController
import com.lavacrafter.notes.canvas.selection.SelectionSessionController
import com.lavacrafter.notes.canvas.viewport.CanvasViewportController
import com.lavacrafter.notes.canvas.branch.NoteBranchController
import com.lavacrafter.notes.canvas.pdf.CanvasPdfImportController
import com.lavacrafter.notes.canvas.pdf.CanvasPdfExportController
import com.lavacrafter.notes.canvas.tools.CanvasBrushController
import com.lavacrafter.notes.canvas.tools.CanvasBrushState
import com.lavacrafter.notes.canvas.math.CanvasMathState
import com.lavacrafter.notes.canvas.page.CanvasPageController
import com.lavacrafter.notes.canvas.input.CanvasInputRouter
import com.lavacrafter.notes.canvas.CanvasPersistenceController
import com.lavacrafter.notes.canvas.CanvasDialogState
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.canvas.scene.CanvasSceneCoordinator
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.StrokeSelectionState

@Stable
internal data class CanvasSession(
    val documentState: CanvasDocumentState,
    val sceneCoordinator: CanvasSceneCoordinator,
    val brushState: CanvasBrushState,
    val mathState: CanvasMathState,
    val selectionController: SelectionController,
    val strokeSelectionState: StrokeSelectionState,
    val historyController: CanvasHistoryController,
    val imageSelectionController: ImageSelectionController,
    val selectionSessionController: SelectionSessionController,
    val brushController: CanvasBrushController,
    val historyRedrawScheduler: HistoryRedrawScheduler,
    val pdfImportController: CanvasPdfImportController,
    val dialogState: CanvasDialogState,
    val persistenceController: CanvasPersistenceController,
    val loadController: CanvasLoadController,
    val viewportController: CanvasViewportController,
    val pageController: CanvasPageController,
    val noteBranchController: NoteBranchController,
    val imageImportController: CanvasImageImportController,
    val mathController: CanvasMathController,
    val pdfExportController: CanvasPdfExportController,
    val canvasInputRouter: CanvasInputRouter,
) {
    init { com.lavacrafter.notes.performance.StartupStateObservation.observer?.event("session-open") }
}
