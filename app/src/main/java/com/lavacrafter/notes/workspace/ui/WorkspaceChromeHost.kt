// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.canvas.ui.CanvasHostedChromeContent
import com.lavacrafter.notes.canvas.ui.CanvasSidebarContent
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED
import com.lavacrafter.notes.canvas.LONG_NOTE_INK_EXPERIMENT_TAG
import com.lavacrafter.notes.ui.toolbar.ToolbarColors
import com.lavacrafter.notes.ui.toolbar.ToolbarDockEdge
import com.lavacrafter.notes.ui.toolbar.ToolbarLayoutConfig
import com.lavacrafter.notes.ui.toolbar.resolveToolbarMetrics

internal typealias WorkspaceChromeContent = CanvasHostedChromeContent

internal data class CanvasChromeRegions(
    val topChromeHeight: Dp,
    val leftChromeWidth: Dp,
    val rightChromeWidth: Dp,
    val bottomChromeHeight: Dp,
)

private val WorkspaceTabRegionHeight = 56.dp
private val WorkspaceSidebarPreferredWidth = 280.dp
private val WorkspaceSidebarDismissGutter = 48.dp

internal fun resolveWorkspaceSidebarWidth(
    availableWidth: Dp,
    leftReservedWidth: Dp,
    rightReservedWidth: Dp,
): Dp {
    val usableSidebarExtent = availableWidth - leftReservedWidth - rightReservedWidth
    return minOf(
        WorkspaceSidebarPreferredWidth,
        (usableSidebarExtent - WorkspaceSidebarDismissGutter).coerceAtLeast(0.dp),
    )
}

internal fun resolveCanvasChromeRegions(
    tabBarExpanded: Boolean,
    dockEdge: ToolbarDockEdge,
    dockedRegionThickness: Dp = resolveToolbarMetrics(ToolbarLayoutConfig()).dockedRegionThickness,
): CanvasChromeRegions = CanvasChromeRegions(
    topChromeHeight = (if (tabBarExpanded) WorkspaceTabRegionHeight else 0.dp) +
        (if (dockEdge == ToolbarDockEdge.TOP) dockedRegionThickness else 0.dp),
    leftChromeWidth = if (dockEdge == ToolbarDockEdge.LEFT) dockedRegionThickness else 0.dp,
    rightChromeWidth = if (dockEdge == ToolbarDockEdge.RIGHT) dockedRegionThickness else 0.dp,
    bottomChromeHeight = if (dockEdge == ToolbarDockEdge.BOTTOM) dockedRegionThickness else 0.dp,
)

/**
 * Owns the workspace/tab, edge-toolbar, sidebar and canvas regions.
 * Docked chrome is measured outside [content], while the sidebar is a modal overlay over it.
 */
@Composable
internal fun WorkspaceChromeHost(
    sidebarContent: CanvasSidebarContent?,
    chromeContent: WorkspaceChromeContent?,
    sidebarVisible: Boolean = sidebarContent != null,
    tabBarExpanded: Boolean = false,
    workspaceTabsContent: @Composable BoxScope.() -> Unit = {},
    workspaceTabsOverlayVisible: Boolean = false,
    workspaceTabsOverlayContent: @Composable BoxScope.() -> Unit = {},
    onToolbarRegionBoundsChanged: (Rect?) -> Unit = {},
    onSidebarDismissRequest: () -> Unit = {},
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val dockEdge = chromeContent?.dockEdge ?: ToolbarDockEdge.NONE
    val dockedRegionThickness = chromeContent?.dockedRegionThickness
        ?: resolveToolbarMetrics(ToolbarLayoutConfig()).dockedRegionThickness
    val regions = resolveCanvasChromeRegions(
        tabBarExpanded = tabBarExpanded,
        dockEdge = dockEdge,
        dockedRegionThickness = dockedRegionThickness,
    )
    val workspaceTabsHeight = if (tabBarExpanded) WorkspaceTabRegionHeight else 0.dp
    val leftToolbarWidth = if (dockEdge == ToolbarDockEdge.LEFT) dockedRegionThickness else 0.dp

    BoxWithConstraints(modifier.fillMaxSize()) {
        val sidebarWidth = resolveWorkspaceSidebarWidth(
            availableWidth = maxWidth,
            leftReservedWidth = leftToolbarWidth,
            rightReservedWidth = regions.rightChromeWidth,
        )
        LaunchedEffect(
            chromeContent != null,
            sidebarContent != null,
            sidebarVisible,
            tabBarExpanded,
            workspaceTabsOverlayVisible,
            dockEdge,
            regions,
            sidebarWidth,
        ) {
            if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                Log.d(
                    LONG_NOTE_INK_EXPERIMENT_TAG,
                    "workspaceInput: stage=workspaceChrome chrome=${chromeContent != null} sidebar=${sidebarContent != null} " +
                        "sidebarVisible=$sidebarVisible sidebarWidth=$sidebarWidth tabBarExpanded=$tabBarExpanded " +
                        "tabsOverlay=$workspaceTabsOverlayVisible dock=$dockEdge regions=$regions",
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = regions.leftChromeWidth,
                    top = regions.topChromeHeight,
                    end = regions.rightChromeWidth,
                    bottom = regions.bottomChromeHeight,
                ),
            content = content,
        )

        // The content leaves the docked region free. Paint it as the docked toolbar's band: one strip
        // in the toolbar's own color, which casts a soft shadow onto the page, like a top app bar.
        // The toolbar and the docked buttons sit on it without edges of their own. Otherwise the
        // window background, which follows the system theme, would show there.
        val dockedRegionModifier = when (dockEdge) {
            ToolbarDockEdge.TOP -> Modifier.align(Alignment.TopStart).padding(top = workspaceTabsHeight)
                .fillMaxWidth().height(dockedRegionThickness)
            ToolbarDockEdge.BOTTOM -> Modifier.align(Alignment.BottomStart).fillMaxWidth().height(dockedRegionThickness)
            ToolbarDockEdge.LEFT -> Modifier.align(Alignment.TopStart).padding(top = workspaceTabsHeight)
                .width(dockedRegionThickness).fillMaxHeight()
            ToolbarDockEdge.RIGHT -> Modifier.align(Alignment.TopEnd).padding(top = workspaceTabsHeight)
                .width(dockedRegionThickness).fillMaxHeight()
            ToolbarDockEdge.NONE -> null
        }
        val bandColor = ToolbarColors.band
        dockedRegionModifier?.let { regionModifier ->
            Box(
                regionModifier
                    .drawBehind { drawDockedBandShadow(dockEdge) }
                    .background(bandColor),
            )
        }

        if (tabBarExpanded) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .height(WorkspaceTabRegionHeight)
                    // Canvas chrome is composed later so its full-size input hosts can draw
                    // above the content region. Keep the tab strip above those hosts as well;
                    // otherwise they swallow tab clicks and long presses despite being padded
                    // below the strip visually.
                    .zIndex(1f),
                content = workspaceTabsContent,
            )
        }

        if (chromeContent != null) {
            val toolbarRegionModifier = Modifier
                .fillMaxSize()
                .padding(top = workspaceTabsHeight)
            Box(modifier = toolbarRegionModifier) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .onGloballyPositioned { onToolbarRegionBoundsChanged(it.boundsInRoot()) },
                    content = chromeContent.toolbarContent,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = workspaceTabsHeight),
                content = chromeContent.menuContent,
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        start = regions.leftChromeWidth,
                        top = regions.topChromeHeight,
                        end = regions.rightChromeWidth,
                        bottom = regions.bottomChromeHeight,
                    ),
                content = chromeContent.overlayContent,
            )
        } else {
            SideEffect { onToolbarRegionBoundsChanged(null) }
        }

        if (workspaceTabsOverlayVisible) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.End))
                    .padding(
                        top = 6.dp + if (dockEdge == ToolbarDockEdge.TOP) dockedRegionThickness else 0.dp,
                        end = 6.dp + if (dockEdge == ToolbarDockEdge.RIGHT) dockedRegionThickness else 0.dp,
                    ),
                content = workspaceTabsOverlayContent,
            )
        }

        if (sidebarContent != null) {
            if (sidebarVisible) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
                        .clickable(onClick = onSidebarDismissRequest),
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(
                        start = leftToolbarWidth,
                        top = regions.topChromeHeight,
                        bottom = regions.bottomChromeHeight,
                    )
                    .width(sidebarWidth)
                    .fillMaxHeight(),
                content = sidebarContent,
            )
        }
    }
}

/** How far the docked band's shadow reaches onto the page. */
private val DockedBandShadowDepth = 6.dp

/** The docked band's shadow, drawn outside the band on the side that faces the page. */
private fun DrawScope.drawDockedBandShadow(dockEdge: ToolbarDockEdge) {
    val depth = DockedBandShadowDepth.toPx()
    val stops = arrayOf(
        0f to Color.Black.copy(alpha = 0.12f),
        0.4f to Color.Black.copy(alpha = 0.04f),
        1f to Color.Transparent,
    )
    when (dockEdge) {
        ToolbarDockEdge.TOP -> drawRect(
            Brush.verticalGradient(*stops, startY = size.height, endY = size.height + depth),
            topLeft = Offset(0f, size.height),
            size = Size(size.width, depth),
        )
        ToolbarDockEdge.BOTTOM -> drawRect(
            Brush.verticalGradient(*stops, startY = 0f, endY = -depth),
            topLeft = Offset(0f, -depth),
            size = Size(size.width, depth),
        )
        ToolbarDockEdge.LEFT -> drawRect(
            Brush.horizontalGradient(*stops, startX = size.width, endX = size.width + depth),
            topLeft = Offset(size.width, 0f),
            size = Size(depth, size.height),
        )
        ToolbarDockEdge.RIGHT -> drawRect(
            Brush.horizontalGradient(*stops, startX = 0f, endX = -depth),
            topLeft = Offset(-depth, 0f),
            size = Size(depth, size.height),
        )
        ToolbarDockEdge.NONE -> Unit
    }
}
