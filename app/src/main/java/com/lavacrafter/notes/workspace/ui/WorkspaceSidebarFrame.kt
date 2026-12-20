// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.automation.automationTag
import com.lavacrafter.notes.canvas.ui.CanvasSidebarContent
import com.lavacrafter.notes.canvas.ui.CanvasSidebarHostState
import com.lavacrafter.notes.canvas.ui.SidebarCloseReason
import com.lavacrafter.notes.ui.design.LocalLavaMotion

/**
 * Draws the editor sidebar from [state] in the area [modifier] gives it, and closes it with the
 * back key. It slides in from the start edge and out again, except after a close without
 * animation (a touch on the page), when it goes in the same frame.
 */
@Composable
internal fun BoxScope.WorkspaceSidebarFrame(
    state: CanvasSidebarHostState,
    modifier: Modifier,
    content: CanvasSidebarContent,
) {
    // Registered after the workspace's own handler, so back closes the sidebar and goes no further.
    BackHandler(enabled = state.visible) { state.close(SidebarCloseReason.Back) }

    val motion = LocalLavaMotion.current
    val progress = remember { Animatable(0f) }
    var present by remember { mutableStateOf(false) }
    val shown = state.visible || state.keepComposed
    LaunchedEffect(shown) {
        if (shown) {
            present = true
            progress.animateTo(1f, motion.defaultCalmSpatial())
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

    val towardStart = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1f else 1f
    // Hidden under a dragged note, but still composed: the drag gesture lives in the sidebar.
    val hiddenForDrag = state.keepComposed && !state.visible
    Surface(
        modifier = modifier
            .automationTag(AutomationTags.canvasSidebar)
            .graphicsLayer {
                translationX = towardStart * (1f - progress.value) * size.width
                alpha = if (hiddenForDrag) 0f else 1f
            }
            .blockTouchesBelow(),
        color = MaterialTheme.colorScheme.surface,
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
