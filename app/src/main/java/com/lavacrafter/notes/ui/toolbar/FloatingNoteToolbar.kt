package com.lavacrafter.notes.ui.toolbar

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.ToolbarDockPolicy
import kotlin.math.roundToInt

val ToolbarDockEdgeSemanticsKey = SemanticsPropertyKey<String>("ToolbarDockEdge")
val ToolbarOrientationSemanticsKey = SemanticsPropertyKey<String>("ToolbarOrientation")

private var SemanticsPropertyReceiver.toolbarDockEdge by ToolbarDockEdgeSemanticsKey
private var SemanticsPropertyReceiver.toolbarOrientation by ToolbarOrientationSemanticsKey

@Composable
fun FloatingNoteToolbar(
    config: ToolbarLayoutConfig,
    dockPolicy: ToolbarDockPolicy,
    onConfigChanged: (ToolbarLayoutConfig) -> Unit,
    moveToolbarContentDescription: String,
    onDragStarted: () -> Unit = {},
    onBoundsChanged: (Rect) -> Unit = {},
    modifier: Modifier = Modifier,
    content: @Composable (ToolbarAction) -> Unit,
) {
    val density = LocalDensity.current
    val placementController = remember(density) {
        with(density) {
            ToolbarPlacementController(
                snapThresholdPx = 40.dp.toPx(),
                releaseThresholdPx = 56.dp.toPx(),
            )
        }
    }
    val currentOnConfigChanged by rememberUpdatedState(onConfigChanged)
    val currentOnDragStarted by rememberUpdatedState(onDragStarted)
    var presentationConfig by remember { mutableStateOf(config.sanitized()) }
    var isDragging by remember { mutableStateOf(false) }
    var dragStartConfig by remember { mutableStateOf(presentationConfig) }
    var dragTotal by remember { mutableStateOf(Offset.Zero) }
    var releasedFromDock by remember { mutableStateOf(false) }
    var dockPreviewEdge by remember { mutableStateOf<ToolbarDockEdge?>(null) }
    var toolbarWidthPx by remember { mutableStateOf(0) }
    var toolbarHeightPx by remember { mutableStateOf(0) }
    var gestureHostPositionInRoot by remember { mutableStateOf(Offset.Zero) }
    var toolbarPositionInRoot by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(config, dockPolicy) {
        if (!isDragging) {
            val policyConfig = placementController.applyPolicy(config, dockPolicy)
            presentationConfig = policyConfig
            if (policyConfig != config.sanitized()) currentOnConfigChanged(policyConfig)
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewport = ToolbarPixelSize(
            width = constraints.maxWidth.coerceAtLeast(1).toFloat(),
            height = constraints.maxHeight.coerceAtLeast(1).toFloat(),
        )
        val toolbar = ToolbarPixelSize(
            width = toolbarWidthPx.toFloat(),
            height = toolbarHeightPx.toFloat(),
        )
        val currentViewport by rememberUpdatedState(viewport)
        val currentToolbar by rememberUpdatedState(toolbar)
        val toolbarPosition = placementController.positionFor(presentationConfig, viewport, toolbar)
        val offsetX = toolbarPosition.x.roundToInt()
        val offsetY = toolbarPosition.y.roundToInt()
        val currentToolbarBounds by rememberUpdatedState(
            Rect(
                left = toolbarPositionInRoot.x - gestureHostPositionInRoot.x,
                top = toolbarPositionInRoot.y - gestureHostPositionInRoot.y,
                right = toolbarPositionInRoot.x - gestureHostPositionInRoot.x + toolbarWidthPx,
                bottom = toolbarPositionInRoot.y - gestureHostPositionInRoot.y + toolbarHeightPx,
            ),
        )
        val orientation = placementController.resolvedOrientation(
            if (isDragging) dragStartConfig else presentationConfig,
        )
        val isDocked = presentationConfig.dockEdge != ToolbarDockEdge.NONE
        val dragHitSlopPx = with(density) { 24.dp.toPx() }

        fun nudgeToolbar(delta: Offset): Boolean {
            val next = placementController.nudge(
                config = presentationConfig,
                deltaX = delta.x,
                deltaY = delta.y,
                viewport = viewport,
                toolbar = toolbar,
            )
            if (next == presentationConfig) return false
            presentationConfig = next
            currentOnConfigChanged(next)
            return true
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { coordinates ->
                    gestureHostPositionInRoot = coordinates.positionInRoot()
                }
                .pointerInput(dockPolicy) {
                    var gestureEligible = false
                    var gestureViewport = currentViewport
                    var gestureToolbar = currentToolbar
                    detectDragGesturesAfterLongPress(
                        onDragStart = { startPosition ->
                            gestureEligible = Rect(
                                left = currentToolbarBounds.left - dragHitSlopPx,
                                top = currentToolbarBounds.top - dragHitSlopPx,
                                right = currentToolbarBounds.right + dragHitSlopPx,
                                bottom = currentToolbarBounds.bottom + dragHitSlopPx,
                            ).contains(startPosition)
                            if (!gestureEligible) return@detectDragGesturesAfterLongPress
                            currentOnDragStarted()
                            dragStartConfig = presentationConfig
                            gestureViewport = currentViewport
                            gestureToolbar = currentToolbar
                            dragTotal = Offset.Zero
                            releasedFromDock = false
                            isDragging = true
                        },
                        onDragEnd = {
                            if (!gestureEligible) return@detectDragGesturesAfterLongPress
                            val committed = if (
                                presentationConfig.dockEdge == ToolbarDockEdge.NONE && !releasedFromDock
                            ) {
                                placementController.finishFloatingDrag(
                                    presentationConfig,
                                    gestureViewport,
                                    gestureToolbar,
                                    dockPolicy,
                                )
                            } else {
                                presentationConfig.sanitized()
                            }
                            presentationConfig = committed
                            dockPreviewEdge = null
                            isDragging = false
                            releasedFromDock = false
                            if (committed != dragStartConfig.sanitized()) {
                                currentOnConfigChanged(committed)
                            }
                            gestureEligible = false
                        },
                        onDragCancel = {
                            if (!gestureEligible) return@detectDragGesturesAfterLongPress
                            presentationConfig = dragStartConfig
                            dockPreviewEdge = null
                            isDragging = false
                            releasedFromDock = false
                            gestureEligible = false
                        },
                        onDrag = { change, dragAmount ->
                            if (!gestureEligible) return@detectDragGesturesAfterLongPress
                            change.consume()
                            dragTotal += dragAmount
                            val wasDocked = dragStartConfig.dockEdge != ToolbarDockEdge.NONE
                            val nextConfig = if (wasDocked && !releasedFromDock) {
                                placementController.dragDocked(
                                    config = dragStartConfig,
                                    totalDeltaX = dragTotal.x,
                                    totalDeltaY = dragTotal.y,
                                    viewport = gestureViewport,
                                    toolbar = gestureToolbar,
                                ).also { next ->
                                    if (next.dockEdge == ToolbarDockEdge.NONE) {
                                        releasedFromDock = true
                                    }
                                }
                            } else {
                                placementController.dragFloating(
                                    config = presentationConfig,
                                    deltaX = dragAmount.x,
                                    deltaY = dragAmount.y,
                                    viewport = gestureViewport,
                                    toolbar = gestureToolbar,
                                )
                            }
                            presentationConfig = nextConfig
                            dockPreviewEdge = if (releasedFromDock) {
                                null
                            } else {
                                placementController.dockPreviewEdge(
                                    nextConfig,
                                    gestureViewport,
                                    gestureToolbar,
                                    dockPolicy,
                                )
                            }
                        },
                    )
                }
        ) {
            dockPreviewEdge?.let { DockTargetPreview(it) }
            Surface(
                modifier = modifier
                    .offset { IntOffset(offsetX, offsetY) }
                    .onSizeChanged { size ->
                        toolbarWidthPx = size.width
                        toolbarHeightPx = size.height
                    }
                    .onGloballyPositioned { coordinates ->
                        toolbarPositionInRoot = coordinates.positionInRoot()
                    }
                    .semantics {
                        toolbarDockEdge = presentationConfig.dockEdge.name
                        toolbarOrientation = orientation.name
                        contentDescription = moveToolbarContentDescription
                        customActions = if (isDocked) emptyList() else listOf(
                            CustomAccessibilityAction("$moveToolbarContentDescription left") {
                                nudgeToolbar(Offset(-with(density) { 24.dp.toPx() }, 0f))
                            },
                            CustomAccessibilityAction("$moveToolbarContentDescription right") {
                                nudgeToolbar(Offset(with(density) { 24.dp.toPx() }, 0f))
                            },
                            CustomAccessibilityAction("$moveToolbarContentDescription up") {
                                nudgeToolbar(Offset(0f, -with(density) { 24.dp.toPx() }))
                            },
                            CustomAccessibilityAction("$moveToolbarContentDescription down") {
                                nudgeToolbar(Offset(0f, with(density) { 24.dp.toPx() }))
                            },
                        )
                    },
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
                contentColor = MaterialTheme.colorScheme.onSurface,
                tonalElevation = 2.dp,
                shadowElevation = 3.dp,
            ) {
                if (orientation == ToolbarOrientation.HORIZONTAL) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(0.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        presentationConfig.visibleActions.forEach { action -> content(action) }
                    }
                } else {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        presentationConfig.visibleActions.forEach { action -> content(action) }
                    }
                }
            }
        }

        if (toolbarWidthPx > 0 && toolbarHeightPx > 0) {
            val bounds = Rect(
                left = offsetX.toFloat(),
                top = offsetY.toFloat(),
                right = (offsetX + toolbarWidthPx).toFloat(),
                bottom = (offsetY + toolbarHeightPx).toFloat(),
            )
            SideEffect { onBoundsChanged(bounds) }
        }
    }
}

@Composable
private fun BoxScope.DockTargetPreview(edge: ToolbarDockEdge) {
    val color = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
    val edgeModifier = when (edge) {
        ToolbarDockEdge.TOP -> Modifier.align(Alignment.TopCenter).fillMaxWidth().height(4.dp)
        ToolbarDockEdge.BOTTOM -> Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp)
        ToolbarDockEdge.LEFT -> Modifier.align(Alignment.CenterStart).fillMaxHeight().width(4.dp)
        ToolbarDockEdge.RIGHT -> Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(4.dp)
        ToolbarDockEdge.NONE -> Modifier.size(0.dp)
    }
    Box(edgeModifier.background(color))
}
