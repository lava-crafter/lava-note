// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import com.lavacrafter.notes.data.ToolbarDockPolicy

sealed interface ToolbarPlacement {
    data class Floating(val position: ToolbarPosition) : ToolbarPlacement

    data class Docked(
        val edge: ToolbarDockEdge,
        val offset: Float,
    ) : ToolbarPlacement
}

data class ToolbarPixelPosition(
    val x: Float,
    val y: Float,
)

data class ToolbarPixelSize(
    val width: Float,
    val height: Float,
)

/** The usable horizontal dock span after fixed edge controls reserve their touch targets. */
internal data class ToolbarHorizontalDockLayout(
    val leadingInsetPx: Float,
    val trailingInsetPx: Float,
    val availableWidthPx: Float,
)

internal fun resolveHorizontalDockLayout(
    viewportWidthPx: Float,
    leadingInsetPx: Float,
    trailingInsetPx: Float,
): ToolbarHorizontalDockLayout {
    val viewportWidth = viewportWidthPx.coerceAtLeast(0f)
    val leading = leadingInsetPx.coerceIn(0f, viewportWidth)
    val trailing = trailingInsetPx.coerceIn(0f, viewportWidth - leading)
    return ToolbarHorizontalDockLayout(
        leadingInsetPx = leading,
        trailingInsetPx = trailing,
        availableWidthPx = (viewportWidth - leading - trailing).coerceAtLeast(0f),
    )
}

internal data class ToolbarPlacementTransition(
    val from: ToolbarPixelPosition,
    val to: ToolbarPixelPosition,
)

/** Pure geometry for toolbar dragging, edge previews, and docking. */
class ToolbarPlacementController(
    private val snapThresholdPx: Float,
    private val releaseThresholdPx: Float,
) {
    fun placement(config: ToolbarLayoutConfig): ToolbarPlacement =
        if (config.dockEdge == ToolbarDockEdge.NONE) {
            ToolbarPlacement.Floating(config.position.clamped())
        } else {
            ToolbarPlacement.Docked(config.dockEdge, config.dockedOffset.coerceIn(0f, 1f))
        }

    fun resolvedOrientation(config: ToolbarLayoutConfig): ToolbarOrientation = config.resolvedOrientation()

    fun positionFor(
        config: ToolbarLayoutConfig,
        viewport: ToolbarPixelSize,
        toolbar: ToolbarPixelSize,
    ): ToolbarPixelPosition {
        val maxX = (viewport.width - toolbar.width).coerceAtLeast(0f)
        val maxY = (viewport.height - toolbar.height).coerceAtLeast(0f)
        return when (config.dockEdge) {
            ToolbarDockEdge.NONE -> ToolbarPixelPosition(
                x = config.position.x.coerceIn(0f, 1f) * maxX,
                y = config.position.y.coerceIn(0f, 1f) * maxY,
            )
            ToolbarDockEdge.TOP -> ToolbarPixelPosition(maxX / 2f, 0f)
            ToolbarDockEdge.BOTTOM -> ToolbarPixelPosition(maxX / 2f, maxY)
            ToolbarDockEdge.LEFT -> ToolbarPixelPosition(0f, maxY / 2f)
            ToolbarDockEdge.RIGHT -> ToolbarPixelPosition(maxX, maxY / 2f)
        }
    }

    /** Positions a horizontally docked toolbar inside the usable span of the viewport. */
    internal fun positionForHorizontalDock(
        config: ToolbarLayoutConfig,
        viewport: ToolbarPixelSize,
        toolbar: ToolbarPixelSize,
        layout: ToolbarHorizontalDockLayout,
    ): ToolbarPixelPosition {
        val position = positionFor(
            config = config,
            viewport = viewport,
            toolbar = toolbar,
        )
        // The toolbar is initially measured at zero width. Anchor that first frame to the
        // leading usable edge so its subsequently measured content cannot flash over either
        // reserved control region before onSizeChanged triggers a reposition.
        if (toolbar.width <= 0f) return position.copy(x = layout.leadingInsetPx)
        return clampHorizontalDockPosition(
            // Centred on the whole band, and moved only as far as the reserved ends need.
            position = position,
            viewport = viewport,
            toolbar = toolbar,
            layout = layout,
        )
    }

    /** Clamps a measured toolbar position without changing the toolbar's layout or hit bounds. */
    internal fun clampHorizontalDockPosition(
        position: ToolbarPixelPosition,
        viewport: ToolbarPixelSize,
        toolbar: ToolbarPixelSize,
        layout: ToolbarHorizontalDockLayout,
    ): ToolbarPixelPosition {
        val minX = layout.leadingInsetPx
        val maxX = (viewport.width - layout.trailingInsetPx - toolbar.width).coerceAtLeast(minX)
        return position.copy(x = position.x.coerceIn(minX, maxX))
    }

    /** Captures a placement change so the caller can animate it without changing live drag math. */
    internal fun placementTransition(
        from: ToolbarLayoutConfig,
        to: ToolbarLayoutConfig,
        viewport: ToolbarPixelSize,
        toolbar: ToolbarPixelSize,
    ): ToolbarPlacementTransition? {
        val transition = ToolbarPlacementTransition(
            from = positionFor(from, viewport, toolbar),
            to = positionFor(to, viewport, toolbar),
        )
        return transition.takeIf { it.from != it.to }
    }

    /** Interpolates pixel placement while retaining the controller's clamped endpoints. */
    internal fun interpolatePosition(
        from: ToolbarPixelPosition,
        to: ToolbarPixelPosition,
        fraction: Float,
    ): ToolbarPixelPosition {
        val progress = fraction.coerceIn(0f, 1f)
        return ToolbarPixelPosition(
            x = from.x + (to.x - from.x) * progress,
            y = from.y + (to.y - from.y) * progress,
        )
    }

    fun dragFloating(
        config: ToolbarLayoutConfig,
        deltaX: Float,
        deltaY: Float,
        viewport: ToolbarPixelSize,
        toolbar: ToolbarPixelSize,
    ): ToolbarLayoutConfig {
        val current = positionFor(config.undocked(), viewport, toolbar)
        val next = ToolbarPixelPosition(current.x + deltaX, current.y + deltaY)
        return config.copy(
            dockEdge = ToolbarDockEdge.NONE,
            position = normalizedFloatingPosition(next, viewport, toolbar),
        )
    }

    fun dockPreviewEdge(
        config: ToolbarLayoutConfig,
        viewport: ToolbarPixelSize,
        toolbar: ToolbarPixelSize,
        policy: ToolbarDockPolicy,
    ): ToolbarDockEdge? {
        if (policy != ToolbarDockPolicy.AUTO_EDGE || config.dockEdge != ToolbarDockEdge.NONE) return null
        val position = positionFor(config, viewport, toolbar)
        val distances = listOf(
            ToolbarDockEdge.TOP to position.y,
            ToolbarDockEdge.BOTTOM to (viewport.height - toolbar.height - position.y).coerceAtLeast(0f),
            ToolbarDockEdge.LEFT to position.x,
            ToolbarDockEdge.RIGHT to (viewport.width - toolbar.width - position.x).coerceAtLeast(0f),
        )
        val nearest = distances.minBy { it.second }
        return nearest.first.takeIf { nearest.second <= snapThresholdPx }
    }

    fun finishFloatingDrag(
        config: ToolbarLayoutConfig,
        viewport: ToolbarPixelSize,
        toolbar: ToolbarPixelSize,
        policy: ToolbarDockPolicy,
    ): ToolbarLayoutConfig {
        val edge = dockPreviewEdge(config, viewport, toolbar, policy) ?: return config.undocked().sanitized()
        return config.copy(dockEdge = edge, dockedOffset = 0.5f).sanitized()
    }

    /** Docked toolbars ignore along-edge motion and release only after an inward drag. */
    fun dragDocked(
        config: ToolbarLayoutConfig,
        totalDeltaX: Float,
        totalDeltaY: Float,
        viewport: ToolbarPixelSize,
        toolbar: ToolbarPixelSize,
    ): ToolbarLayoutConfig {
        if (config.dockEdge == ToolbarDockEdge.NONE) return config
        val inwardDistance = when (config.dockEdge) {
            ToolbarDockEdge.TOP -> totalDeltaY
            ToolbarDockEdge.BOTTOM -> -totalDeltaY
            ToolbarDockEdge.LEFT -> totalDeltaX
            ToolbarDockEdge.RIGHT -> -totalDeltaX
            ToolbarDockEdge.NONE -> 0f
        }
        if (inwardDistance <= releaseThresholdPx) return config

        val dockedPosition = positionFor(config, viewport, toolbar)
        val floatingToolbar = floatingToolbarSize(config, toolbar)
        return config.copy(
            dockEdge = ToolbarDockEdge.NONE,
            position = normalizedFloatingPosition(
                ToolbarPixelPosition(
                    x = dockedPosition.x + totalDeltaX + (toolbar.width - floatingToolbar.width) / 2f,
                    y = dockedPosition.y + totalDeltaY + (toolbar.height - floatingToolbar.height) / 2f,
                ),
                viewport,
                floatingToolbar,
            ),
        ).sanitized()
    }

    fun floatingToolbarSize(
        dockedConfig: ToolbarLayoutConfig,
        dockedToolbar: ToolbarPixelSize,
    ): ToolbarPixelSize = if (resolvedOrientation(dockedConfig) == dockedConfig.orientation) {
        dockedToolbar
    } else {
        ToolbarPixelSize(width = dockedToolbar.height, height = dockedToolbar.width)
    }

    /** Applies a small keyboard nudge without changing the toolbar's floating/docked mode. */
    fun nudge(
        config: ToolbarLayoutConfig,
        deltaX: Float,
        deltaY: Float,
        viewport: ToolbarPixelSize,
        toolbar: ToolbarPixelSize,
    ): ToolbarLayoutConfig {
        if (config.dockEdge == ToolbarDockEdge.NONE) {
            return dragFloating(config, deltaX, deltaY, viewport, toolbar).sanitized()
        }

        return config.sanitized()
    }

    fun applyPolicy(config: ToolbarLayoutConfig, policy: ToolbarDockPolicy): ToolbarLayoutConfig =
        if (policy == ToolbarDockPolicy.DISABLED) config.undocked().sanitized() else config.sanitized()

    private fun normalizedFloatingPosition(
        position: ToolbarPixelPosition,
        viewport: ToolbarPixelSize,
        toolbar: ToolbarPixelSize,
    ): ToolbarPosition {
        val maxX = (viewport.width - toolbar.width).coerceAtLeast(0f)
        val maxY = (viewport.height - toolbar.height).coerceAtLeast(0f)
        return ToolbarPosition(
            x = if (maxX == 0f) 0f else position.x.coerceIn(0f, maxX) / maxX,
            y = if (maxY == 0f) 0f else position.y.coerceIn(0f, maxY) / maxY,
        )
    }
}
