// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.workspace.ui

import android.util.Log
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.safeDrawing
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.canvas.ui.CanvasHostedChromeContent
import com.lavacrafter.notes.canvas.ui.CanvasSidebarContent
import com.lavacrafter.notes.canvas.ui.CanvasSidebarHostState
import com.lavacrafter.notes.canvas.ui.gateCanvasFingerInteraction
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

internal fun resolveCanvasChromeRegions(
    dockEdge: ToolbarDockEdge,
    dockedRegionThickness: Dp = resolveToolbarMetrics(ToolbarLayoutConfig()).dockedRegionThickness,
): CanvasChromeRegions = CanvasChromeRegions(
    topChromeHeight = if (dockEdge == ToolbarDockEdge.TOP) dockedRegionThickness else 0.dp,
    leftChromeWidth = if (dockEdge == ToolbarDockEdge.LEFT) dockedRegionThickness else 0.dp,
    rightChromeWidth = if (dockEdge == ToolbarDockEdge.RIGHT) dockedRegionThickness else 0.dp,
    bottomChromeHeight = if (dockEdge == ToolbarDockEdge.BOTTOM) dockedRegionThickness else 0.dp,
)

/**
 * Owns the workspace/tab, edge-toolbar, sidebar and canvas regions.
 * Docked chrome is measured outside [content], while the sidebar floats over it without covering
 * the rest of the page: a touch on the page reaches the canvas, which closes the sidebar.
 */
@Composable
internal fun WorkspaceChromeHost(
    sidebarContent: CanvasSidebarContent?,
    chromeContent: WorkspaceChromeContent?,
    sidebarState: CanvasSidebarHostState? = null,
    /** The chrome of a canvas in view while the focus is on another page. Its docked region is kept free, and the tabs stay. */
    canvasBeside: WorkspaceChromeContent? = null,
    /** A canvas has the focus. Its chrome and toolbar may still be missing, as after a change of the note. */
    canvasFocused: Boolean = false,
    /** The toolbar in the root's coordinates, which the tabs stay clear of. */
    toolbarBounds: Rect? = null,
    /** The tab bar, given the most width it can take; null without one. */
    workspaceTabsContent: (@Composable (maxWidth: Dp) -> Unit)? = null,
    /** Where the tab bar is, in the root's coordinates; null while there is none. */
    onWorkspaceTabsBoundsChanged: (Rect?) -> Unit = {},
    onToolbarRegionBoundsChanged: (Rect?) -> Unit = {},
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val dockingChrome = chromeContent ?: canvasBeside
    val dockEdge = dockingChrome?.dockEdge ?: ToolbarDockEdge.NONE
    val dockedRegionThickness = dockingChrome?.dockedRegionThickness
        ?: resolveToolbarMetrics(ToolbarLayoutConfig()).dockedRegionThickness
    val regions = resolveCanvasChromeRegions(
        dockEdge = dockEdge,
        dockedRegionThickness = dockedRegionThickness,
    )
    var origin by remember { mutableStateOf(Offset.Zero) }
    // What the tabs were last placed by. They stay there until the chrome of the next note is complete, and
    // while the page beside a canvas has the focus: it starts below them, and would move under the press that focuses it.
    val tabsPlacedBy = remember { arrayOfNulls<TabsPlacedBy>(1) }

    BoxWithConstraints(modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }) {
        val sidebarPlacement = sidebarPlacement(
            availableWidth = maxWidth,
            availableHeight = maxHeight,
            regions = regions,
            dockEdge = dockEdge,
        )
        val toggleInSidebar = sidebarContent != null && (sidebarPlacement as? SidebarCardPlacement)?.coversToggle == true
        SideEffect { sidebarState?.holdsToggle = toggleInSidebar }
        val sidebarVisible = sidebarState?.visible == true
        LaunchedEffect(
            chromeContent != null,
            sidebarContent != null,
            sidebarVisible,
            workspaceTabsContent != null,
            dockEdge,
            regions,
            sidebarPlacement,
        ) {
            if (LONG_NOTE_INK_EXPERIMENT_LOGS_ENABLED) {
                Log.d(
                    LONG_NOTE_INK_EXPERIMENT_TAG,
                    "workspaceInput: stage=workspaceChrome chrome=${chromeContent != null} sidebar=${sidebarContent != null} " +
                        "sidebarVisible=$sidebarVisible sidebar=$sidebarPlacement tabs=${workspaceTabsContent != null} " +
                        "dock=$dockEdge regions=$regions",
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
            ToolbarDockEdge.TOP -> Modifier.align(Alignment.TopStart).fillMaxWidth().height(dockedRegionThickness)
            ToolbarDockEdge.BOTTOM -> Modifier.align(Alignment.BottomStart).fillMaxWidth().height(dockedRegionThickness)
            ToolbarDockEdge.LEFT -> Modifier.align(Alignment.TopStart).width(dockedRegionThickness).fillMaxHeight()
            ToolbarDockEdge.RIGHT -> Modifier.align(Alignment.TopEnd).width(dockedRegionThickness).fillMaxHeight()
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

        if (chromeContent != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { onToolbarRegionBoundsChanged(it.boundsInRoot()) },
                content = chromeContent.toolbarContent,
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

        // A screen that fills the editor, such as the PDF export, has its own buttons in that corner.
        if (workspaceTabsContent != null && chromeContent?.fillsEditor != true) {
            val density = LocalDensity.current
            val incomplete = canvasFocused && (chromeContent == null || toolbarBounds == null)
            val now = TabsPlacedBy(regions, toolbarBounds, maxWidth, maxHeight)
            val last = tabsPlacedBy[0]
            // In an editor of another size, or with another docked edge, the toolbar would not be where it was.
            val keptBesideCanvas = canvasBeside != null && last?.copy(toolbar = now.toolbar) == now
            val placedBy = last?.takeIf { incomplete || keptBesideCanvas } ?: now
            SideEffect { if (!incomplete && !keptBesideCanvas) tabsPlacedBy[0] = now }
            val safe = WindowInsets.safeDrawing
            val placement = workspaceTabBarPlacement(
                editorWidth = maxWidth,
                regions = placedBy.regions,
                insetTop = with(density) { safe.getTop(density).toDp() },
                insetEnd = with(density) {
                    val direction = LocalLayoutDirection.current
                    (if (direction == LayoutDirection.Ltr) safe.getRight(density, direction) else safe.getLeft(density, direction)).toDp()
                },
                toolbar = placedBy.toolbar?.translate(-origin)?.let { with(density) { DpBounds(it.left.toDp(), it.top.toDp(), it.right.toDp(), it.bottom.toDp()) } },
            )
            // Over the page, which keeps its place and size whether or not the tabs are shown.
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = placement.top, end = placement.end)
                    .onGloballyPositioned { onWorkspaceTabsBoundsChanged(it.boundsInRoot()) }
                    .gateCanvasFingerInteraction(chromeContent?.activeStylusStroke == true),
            ) { workspaceTabsContent(placement.maxWidth) }
            DisposableEffect(Unit) { onDispose { onWorkspaceTabsBoundsChanged(null) } }
        }

        if (sidebarContent != null && sidebarState != null) {
            WorkspaceSidebarFrame(
                state = sidebarState,
                placement = sidebarPlacement,
                content = sidebarContent,
            )
        }
    }
}

private data class TabsPlacedBy(val regions: CanvasChromeRegions, val toolbar: Rect?, val editorWidth: Dp, val editorHeight: Dp)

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
