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
import androidx.compose.foundation.border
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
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

internal data class ToolbarDragVisualState(
    val haloAlpha: Float,
    val haloElevationDp: Float,
    val tonalElevationDp: Float,
    val shadowElevationDp: Float,
)

internal fun resolveToolbarDragVisualState(
    isDragging: Boolean,
    isDocked: Boolean,
): ToolbarDragVisualState {
    if (!isDragging) {
        return ToolbarDragVisualState(
            haloAlpha = 0f,
            haloElevationDp = 0f,
            tonalElevationDp = if (isDocked) 0f else 2f,
            shadowElevationDp = if (isDocked) 0f else 3f,
        )
    }
    return ToolbarDragVisualState(
        haloAlpha = 0.32f,
        haloElevationDp = 8f,
        tonalElevationDp = if (isDocked) 2f else 6f,
        shadowElevationDp = if (isDocked) 4f else 10f,
    )
}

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
        val orientation = placementController.resolvedOrientation(
            if (isDragging) dragStartConfig else presentationConfig,
        )
        val isDocked = presentationConfig.dockEdge != ToolbarDockEdge.NONE
        val dragVisualState = resolveToolbarDragVisualState(isDragging, isDocked)
        val toolbarShape = if (isDocked) RectangleShape else MaterialTheme.shapes.medium
        val dockedCrossAxisModifier = if (!isDocked) {
            Modifier
        } else {
            when (orientation) {
                ToolbarOrientation.HORIZONTAL -> Modifier.height(ToolbarDockedRegionThickness)
                ToolbarOrientation.VERTICAL -> Modifier.width(ToolbarDockedRegionThickness)
            }
        }
        val primaryHalo = MaterialTheme.colorScheme.primary.copy(alpha = dragVisualState.haloAlpha)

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
            modifier = Modifier.fillMaxSize()
        ) {
            dockPreviewEdge?.let { DockTargetPreview(it) }
            Surface(
                modifier = modifier
                    .offset { IntOffset(offsetX, offsetY) }
                    .then(dockedCrossAxisModifier)
                    .shadow(
                        elevation = dragVisualState.haloElevationDp.dp,
                        shape = toolbarShape,
                        clip = false,
                        ambientColor = primaryHalo,
                        spotColor = primaryHalo,
                    )
                    .then(
                        if (isDragging) {
                            Modifier.border(2.dp, primaryHalo, toolbarShape)
                        } else {
                            Modifier
                        }
                    )
                    .onSizeChanged { size ->
                        toolbarWidthPx = size.width
                        toolbarHeightPx = size.height
                    }
                    .pointerInput(dockPolicy) {
                        var gestureViewport = currentViewport
                        var gestureToolbar = currentToolbar
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                currentOnDragStarted()
                                dragStartConfig = presentationConfig
                                gestureViewport = currentViewport
                                gestureToolbar = currentToolbar
                                dragTotal = Offset.Zero
                                releasedFromDock = false
                                isDragging = true
                            },
                            onDragEnd = {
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
                            },
                            onDragCancel = {
                                presentationConfig = dragStartConfig
                                dockPreviewEdge = null
                                isDragging = false
                                releasedFromDock = false
                            },
                            onDrag = { change, dragAmount ->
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
                    .toolbarDraggingSemantics(isDragging)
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
                shape = toolbarShape,
                color = if (isDocked) Color.Transparent else {
                    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f)
                },
                contentColor = MaterialTheme.colorScheme.onSurface,
                tonalElevation = dragVisualState.tonalElevationDp.dp,
                shadowElevation = dragVisualState.shadowElevationDp.dp,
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
