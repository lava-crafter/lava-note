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

internal fun pageMoveDestinationIndex(sourcePageIndex: Int, targetPageIndex: Int): Int {
    return if (sourcePageIndex < targetPageIndex) targetPageIndex else targetPageIndex + 1
}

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

    fun movePageAfter(
        sourcePageId: Long,
        sourcePageIndex: Int,
        targetPageId: Long,
        targetPageIndex: Int,
    ) {
        if (sourcePageId == targetPageId) {
            return
        }
        runPageOperation {
            pageController.movePage(
                pageId = sourcePageId,
                targetPageIndex = pageMoveDestinationIndex(sourcePageIndex, targetPageIndex),
                clearSelectionUi = clearPageMutationUi,
            )
        }
    }

    fun updatePageDefaults(defaults: NotePageDefaults) {
        runPageOperation {
            pageController.updatePageDefaults(defaults, onSaved = { onPageDefaultsChanged(defaults) })
        }
    }

    private fun runPageOperation(operation: () -> Job) {
        if (inFlight || notifyIfDocumentMutationBlocked()) {
            return
        }
        scope.launch {
            inFlight = true
            try {
                operation().join()
            } finally {
                inFlight = false
            }
        }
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
