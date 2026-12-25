// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.page

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.lavacrafter.notes.data.NotePageDefaults
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal data class CanvasNextPageRequest(
    val currentOffsetX: Float,
    val viewportWidth: Float,
    val viewportHeight: Float,
    val currentScale: Float,
    val topAnchorY: Float,
    val toolbarHeightPx: Float,
    val canvasTopGapPx: Float,
    val animateScrollToNewPage: Boolean,
    val setOffsets: (Float, Float) -> Unit,
    val clearSelectionUi: () -> Unit,
)

@Stable
internal class CanvasRoutePageActions(
    private val scope: CoroutineScope,
    private val pageController: CanvasPageController,
    private val notifyIfDocumentMutationBlocked: () -> Boolean,
    private val clearPageMutationUi: () -> Unit,
    private val onPageDefaultsChanged: (NotePageDefaults) -> Unit,
) {
    var inFlight by mutableStateOf(false)
        private set

    fun addNextPage(request: CanvasNextPageRequest) {
        runPageOperation {
            pageController.addNextPageAndScrollToIt(
                currentOffsetX = request.currentOffsetX,
                viewportWidth = request.viewportWidth,
                viewportHeight = request.viewportHeight,
                currentScale = request.currentScale,
                topAnchorY = request.topAnchorY,
                toolbarHeightPx = request.toolbarHeightPx,
                canvasTopGapPx = request.canvasTopGapPx,
                animateScrollToNewPage = request.animateScrollToNewPage,
                setOffsets = request.setOffsets,
                clearSelectionUi = request.clearSelectionUi,
            )
        }
    }

    fun insertPageAfter(pageIndex: Int) {
        runPageOperation {
            pageController.addStandardPage(
                insertAtPageIndex = pageIndex + 1,
                clearSelectionUi = clearPageMutationUi,
            )
        }
    }

    fun duplicatePage(pageId: Long, pageIndex: Int) {
        runPageOperation {
            pageController.copyPage(
                pageId = pageId,
                insertAtPageIndex = pageIndex + 1,
                clearSelectionUi = clearPageMutationUi,
            )
        }
    }

    fun deletePage(pageId: Long) {
        runPageOperation { pageController.deletePage(pageId, clearPageMutationUi) }
    }

    /** Moves the page to [index] of the list it leaves behind it. False when another change is still under way. */
    fun movePage(pageId: Long, index: Int): Boolean = runPageOperation {
        pageController.movePage(pageId = pageId, targetPageIndex = index, clearSelectionUi = clearPageMutationUi)
    }

    fun updatePageDefaults(defaults: NotePageDefaults) {
        runPageOperation {
            pageController.updatePageDefaults(defaults, onSaved = { onPageDefaultsChanged(defaults) })
        }
    }

    /** Returns whether the operation began; [inFlight] is set from then until it ends. */
    private fun runPageOperation(operation: () -> Job): Boolean {
        if (inFlight || notifyIfDocumentMutationBlocked()) {
            return false
        }
        inFlight = true
        scope.launch {
            try {
                operation().join()
            } finally {
                inFlight = false
            }
        }
        return true
    }
}

@Composable
internal fun rememberCanvasRoutePageActions(
    scope: CoroutineScope,
    pageController: CanvasPageController,
    notifyIfDocumentMutationBlocked: () -> Boolean,
    clearPageMutationUi: () -> Unit,
    onPageDefaultsChanged: (NotePageDefaults) -> Unit,
): CanvasRoutePageActions {
    val mutationBlockedCallback = rememberUpdatedState(notifyIfDocumentMutationBlocked)
    val clearMutationUiCallback = rememberUpdatedState(clearPageMutationUi)
    val pageDefaultsCallback = rememberUpdatedState(onPageDefaultsChanged)
    return remember(scope, pageController) {
        CanvasRoutePageActions(
            scope = scope,
            pageController = pageController,
            notifyIfDocumentMutationBlocked = { mutationBlockedCallback.value() },
            clearPageMutationUi = { clearMutationUiCallback.value() },
            onPageDefaultsChanged = { pageDefaultsCallback.value(it) },
        )
    }
}
