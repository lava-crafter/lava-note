// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.canvas.ui.CanvasSidebarContent
import com.lavacrafter.notes.canvas.ui.CanvasSidebarHostState
import com.lavacrafter.notes.canvas.ui.CanvasSidebarToggleDefaults
import com.lavacrafter.notes.canvas.ui.SidebarCloseReason
import com.lavacrafter.notes.ui.design.LocalLavaMotion
import com.lavacrafter.notes.ui.design.component.LavaFloatingPanelDefaults
import com.lavacrafter.notes.ui.toolbar.ToolbarDockEdge
import kotlinx.coroutines.launch

internal object WorkspaceSidebarDefaults {
    val cardWidth = 320.dp

    /** Between the card and the window edges, the docked toolbar and the sidebar button. */
    val margin = 8.dp

    /** A card let go closer than this share of its width to its open place closes. */
    const val SWIPE_CLOSE_FRACTION = 1f / 3f

    /** A fling toward the start edge at least this fast closes the card wherever it is let go. */
    val swipeCloseVelocity = 400.dp
}

/** Where the sidebar card goes in the workspace: offsets from the start, top and bottom edges. */
internal data class SidebarCardPlacement(
    val start: Dp,
    val top: Dp,
    val width: Dp,
    val height: Dp,
)

/**
 * Places the sidebar card on the start side, [WorkspaceSidebarDefaults.margin] from the edges and
 * from the docked toolbar. It starts below the toolbar when the sidebar button is on the docked
 * band, and below the button when the button floats over the page, so it never covers the button
 * that closes it.
 */
internal fun sidebarCardPlacement(
    availableWidth: Dp,
    availableHeight: Dp,
    regions: CanvasChromeRegions,
    dockEdge: ToolbarDockEdge,
): SidebarCardPlacement {
    val margin = WorkspaceSidebarDefaults.margin
    val toggleOnBand = dockEdge == ToolbarDockEdge.TOP || dockEdge == ToolbarDockEdge.BOTTOM
    val top = regions.topChromeHeight + margin +
        if (toggleOnBand) 0.dp else CanvasSidebarToggleDefaults.inset + CanvasSidebarToggleDefaults.size
    val bottom = regions.bottomChromeHeight + margin
    val usableWidth = availableWidth - regions.leftChromeWidth - regions.rightChromeWidth - margin * 2
    return SidebarCardPlacement(
        start = regions.leftChromeWidth + margin,
        top = top,
        width = min(WorkspaceSidebarDefaults.cardWidth, usableWidth).coerceAtLeast(0.dp),
        height = (availableHeight - top - bottom).coerceAtLeast(0.dp),
    )
}

/**
 * Draws the editor sidebar from [state] as a card floating over the page, and closes it with the
 * back key and a swipe toward the start edge. It springs in from the start edge and slides out
 * quickly, except after a close without animation (a touch on the page), when it goes in the same
 * frame.
 */
@Composable
internal fun BoxScope.WorkspaceSidebarFrame(
    state: CanvasSidebarHostState,
    placement: SidebarCardPlacement,
    content: CanvasSidebarContent,
) {
    // Registered after the workspace's own handler, so back closes the sidebar and goes no further.
    BackHandler(enabled = state.visible) { state.close(SidebarCloseReason.Back) }

    val motion = LocalLavaMotion.current
    // 0 is hidden beyond the start edge, 1 is open; the opening spring may overshoot 1 a little.
    val progress = remember { Animatable(0f) }
    var present by remember { mutableStateOf(false) }
    val shown = state.visible || state.keepComposed
    LaunchedEffect(shown) {
        if (shown) {
            present = true
            progress.animateTo(1f, motion.defaultSpatial())
        } else if (state.closedWithoutAnimation) {
            progress.snapTo(0f)
            present = false
        } else {
            progress.animateTo(0f, motion.fastCalmSpatial())
            present = false
        }
    }
    // Decided while composing, not in the effect: a close by a touch on the page must not leave
    // the sidebar over the stroke for one more frame.
    if (!shown && (!present || state.closedWithoutAnimation)) return

    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val towardStart = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1f else 1f
    val travelPx = with(density) { (placement.width + placement.start).toPx() }.coerceAtLeast(1f)
    val swipeCloseVelocityPx = with(density) { WorkspaceSidebarDefaults.swipeCloseVelocity.toPx() }
    // The card follows the finger toward the start edge; let go, it closes or springs back.
    val dragState = rememberDraggableState { delta ->
        val target = (progress.value - towardStart * delta / travelPx).coerceIn(0f, 1f)
        scope.launch { progress.snapTo(target) }
    }
    // Hidden under a dragged note, but still composed: the drag gesture lives in the sidebar.
    val hiddenForDrag = state.keepComposed && !state.visible
    Surface(
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(start = placement.start, top = placement.top)
            .size(placement.width, placement.height)
            .automationTag(AutomationTags.canvasSidebar)
            .graphicsLayer {
                translationX = towardStart * (1f - progress.value) * travelPx
                alpha = if (hiddenForDrag) 0f else 1f
            }
            .blockTouchesBelow()
            .draggable(
                state = dragState,
                orientation = Orientation.Horizontal,
                enabled = state.visible,
                onDragStopped = { velocity ->
                    val towardStartVelocity = towardStart * velocity
                    if (progress.value < 1f - WorkspaceSidebarDefaults.SWIPE_CLOSE_FRACTION ||
                        towardStartVelocity > swipeCloseVelocityPx
                    ) {
                        state.close(SidebarCloseReason.Swipe)
                    } else {
                        progress.animateTo(1f, motion.fastCalmSpatial())
                    }
                },
            ),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = LavaFloatingPanelDefaults.elevation,
    ) {
        Box(Modifier.fillMaxSize(), content = content)
    }
}

/**
 * Makes the area a pointer target of its own, so a touch on the sidebar's empty space does not
 * reach the canvas below it and draw. It consumes nothing: the sidebar's own controls still get
 * every touch.
 */
internal fun Modifier.blockTouchesBelow(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent()
    }
}
