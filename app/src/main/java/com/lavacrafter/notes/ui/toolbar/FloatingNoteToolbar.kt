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
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.focusable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.data.ToolbarDockPolicy
import com.lavacrafter.notes.ui.design.component.LavaTooltip
import com.lavacrafter.notes.ui.design.component.lavaFocusIndicator
import kotlin.math.roundToInt

const val ToolbarDragHandleTestTag = "canvas-toolbar-drag-handle"
val ToolbarDockEdgeSemanticsKey = SemanticsPropertyKey<String>("ToolbarDockEdge")
val ToolbarOrientationSemanticsKey = SemanticsPropertyKey<String>("ToolbarOrientation")

private var SemanticsPropertyReceiver.toolbarDockEdge by ToolbarDockEdgeSemanticsKey
private var SemanticsPropertyReceiver.toolbarOrientation by ToolbarOrientationSemanticsKey

@Composable
fun FloatingNoteToolbar(
    config: ToolbarLayoutConfig,
    dockPolicy: ToolbarDockPolicy,
    onConfigChanged: (ToolbarLayoutConfig) -> Unit,
    dragHandleContentDescription: String,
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
            if (policyConfig != config.sanitized()) onConfigChanged(policyConfig)
        }
    }

    BoxWithConstraints {
        val viewport = ToolbarPixelSize(
            width = constraints.maxWidth.coerceAtLeast(1).toFloat(),
            height = constraints.maxHeight.coerceAtLeast(1).toFloat(),
        )
        val toolbar = ToolbarPixelSize(
            width = toolbarWidthPx.toFloat(),
            height = toolbarHeightPx.toFloat(),
        )
        val toolbarPosition = placementController.positionFor(presentationConfig, viewport, toolbar)
        val offsetX = toolbarPosition.x.roundToInt()
        val offsetY = toolbarPosition.y.roundToInt()
        val orientation = placementController.resolvedOrientation(
            if (isDragging) dragStartConfig else presentationConfig,
        )

        dockPreviewEdge?.let { DockTargetPreview(it) }

        Surface(
            modifier = modifier
                .offset { IntOffset(offsetX, offsetY) }
                .onSizeChanged { size ->
                    toolbarWidthPx = size.width
                    toolbarHeightPx = size.height
                }
                .semantics {
                    toolbarDockEdge = presentationConfig.dockEdge.name
                    toolbarOrientation = orientation.name
                },
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.94f),
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            tonalElevation = 3.dp,
            shadowElevation = 3.dp,
        ) {
            val handle = @Composable {
                ToolbarDragHandle(
                    orientation = orientation,
                    contentDescription = dragHandleContentDescription,
                    keyboardStepPx = with(density) { 24.dp.toPx() },
                    onKeyMove = { delta ->
                        val next = placementController.nudge(
                            config = presentationConfig,
                            deltaX = delta.x,
                            deltaY = delta.y,
                            viewport = viewport,
                            toolbar = toolbar,
                        )
                        presentationConfig = next
                        onConfigChanged(next)
                    },
                    modifier = Modifier.pointerInput(
                        dockPolicy,
                        viewport,
                        toolbar,
                    ) {
                        detectDragGestures(
                            onDragStart = {
                                dragStartConfig = presentationConfig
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
                                        viewport,
                                        toolbar,
                                        dockPolicy,
                                    )
                                } else {
                                    presentationConfig.sanitized()
                                }
                                presentationConfig = committed
                                dockPreviewEdge = null
                                isDragging = false
                                onConfigChanged(committed)
                            },
                            onDragCancel = {
                                presentationConfig = dragStartConfig
                                dockPreviewEdge = null
                                isDragging = false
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
                                        viewport = viewport,
                                        toolbar = toolbar,
                                    ).also { next ->
                                        if (next.dockEdge == ToolbarDockEdge.NONE) releasedFromDock = true
                                    }
                                } else {
                                    placementController.dragFloating(
                                        config = presentationConfig,
                                        deltaX = dragAmount.x,
                                        deltaY = dragAmount.y,
                                        viewport = viewport,
                                        toolbar = toolbar,
                                    )
                                }
                                presentationConfig = nextConfig
                                dockPreviewEdge = if (releasedFromDock) {
                                    null
                                } else {
                                    placementController.dockPreviewEdge(
                                        nextConfig,
                                        viewport,
                                        toolbar,
                                        dockPolicy,
                                    )
                                }
                            },
                        )
                    },
                )
            }

            if (orientation == ToolbarOrientation.HORIZONTAL) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    handle()
                    presentationConfig.visibleActions.forEach { action -> content(action) }
                }
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    handle()
                    presentationConfig.visibleActions.forEach { action -> content(action) }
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
private fun ToolbarDragHandle(
    orientation: ToolbarOrientation,
    contentDescription: String,
    keyboardStepPx: Float,
    onKeyMove: (Offset) -> Unit,
    modifier: Modifier = Modifier,
) {
    LavaTooltip(text = contentDescription) {
        Box(
            modifier = modifier
                .size(48.dp)
                .focusable()
                .lavaFocusIndicator()
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) {
                        false
                    } else {
                        val delta = when (event.key) {
                            Key.DirectionLeft -> Offset(-keyboardStepPx, 0f)
                            Key.DirectionRight -> Offset(keyboardStepPx, 0f)
                            Key.DirectionUp -> Offset(0f, -keyboardStepPx)
                            Key.DirectionDown -> Offset(0f, keyboardStepPx)
                            else -> null
                        }
                        delta?.let {
                            onKeyMove(it)
                            true
                        } ?: false
                    }
                }
                .testTag(ToolbarDragHandleTestTag)
                .semantics { this.contentDescription = contentDescription },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .then(
                        if (orientation == ToolbarOrientation.HORIZONTAL) {
                            Modifier.width(3.dp).height(24.dp)
                        } else {
                            Modifier.width(24.dp).height(3.dp)
                        },
                    )
                    .background(
                        MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.55f),
                        MaterialTheme.shapes.extraSmall,
                    ),
            )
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
