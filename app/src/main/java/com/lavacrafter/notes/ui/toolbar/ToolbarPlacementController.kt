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

/** Pure geometry for toolbar dragging, edge previews, docking, and undocking. */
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

    fun resolvedOrientation(config: ToolbarLayoutConfig): ToolbarOrientation = when (config.dockEdge) {
        ToolbarDockEdge.TOP, ToolbarDockEdge.BOTTOM -> ToolbarOrientation.HORIZONTAL
        ToolbarDockEdge.LEFT, ToolbarDockEdge.RIGHT -> ToolbarOrientation.VERTICAL
        ToolbarDockEdge.NONE -> config.orientation
    }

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
            ToolbarDockEdge.TOP -> ToolbarPixelPosition(config.dockedOffset.coerceIn(0f, 1f) * maxX, 0f)
            ToolbarDockEdge.BOTTOM -> ToolbarPixelPosition(config.dockedOffset.coerceIn(0f, 1f) * maxX, maxY)
            ToolbarDockEdge.LEFT -> ToolbarPixelPosition(0f, config.dockedOffset.coerceIn(0f, 1f) * maxY)
            ToolbarDockEdge.RIGHT -> ToolbarPixelPosition(maxX, config.dockedOffset.coerceIn(0f, 1f) * maxY)
        }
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
        val position = positionFor(config, viewport, toolbar)
        val maxX = (viewport.width - toolbar.width).coerceAtLeast(1f)
        val maxY = (viewport.height - toolbar.height).coerceAtLeast(1f)
        val offset = when (edge) {
            ToolbarDockEdge.TOP, ToolbarDockEdge.BOTTOM -> position.x / maxX
            ToolbarDockEdge.LEFT, ToolbarDockEdge.RIGHT -> position.y / maxY
            ToolbarDockEdge.NONE -> 0.5f
        }
        return config.copy(dockEdge = edge, dockedOffset = offset.coerceIn(0f, 1f)).sanitized()
    }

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
        if (inwardDistance > releaseThresholdPx) {
            val dockedPosition = positionFor(config, viewport, toolbar)
            return config.copy(
                dockEdge = ToolbarDockEdge.NONE,
                position = normalizedFloatingPosition(
                    ToolbarPixelPosition(
                        x = dockedPosition.x + totalDeltaX,
                        y = dockedPosition.y + totalDeltaY,
                    ),
                    viewport,
                    toolbar,
                ),
            ).sanitized()
        }

        val maxAlongEdge = when (config.dockEdge) {
            ToolbarDockEdge.TOP, ToolbarDockEdge.BOTTOM -> (viewport.width - toolbar.width).coerceAtLeast(1f)
            ToolbarDockEdge.LEFT, ToolbarDockEdge.RIGHT -> (viewport.height - toolbar.height).coerceAtLeast(1f)
            ToolbarDockEdge.NONE -> 1f
        }
        val alongDelta = when (config.dockEdge) {
            ToolbarDockEdge.TOP, ToolbarDockEdge.BOTTOM -> totalDeltaX
            ToolbarDockEdge.LEFT, ToolbarDockEdge.RIGHT -> totalDeltaY
            ToolbarDockEdge.NONE -> 0f
        }
        return config.copy(dockedOffset = (config.dockedOffset + alongDelta / maxAlongEdge).coerceIn(0f, 1f))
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

        val maxAlongEdge = when (config.dockEdge) {
            ToolbarDockEdge.TOP, ToolbarDockEdge.BOTTOM -> (viewport.width - toolbar.width).coerceAtLeast(1f)
            ToolbarDockEdge.LEFT, ToolbarDockEdge.RIGHT -> (viewport.height - toolbar.height).coerceAtLeast(1f)
            ToolbarDockEdge.NONE -> 1f
        }
        val alongDelta = when (config.dockEdge) {
            ToolbarDockEdge.TOP, ToolbarDockEdge.BOTTOM -> deltaX
            ToolbarDockEdge.LEFT, ToolbarDockEdge.RIGHT -> deltaY
            ToolbarDockEdge.NONE -> 0f
        }
        return config.copy(
            dockedOffset = (config.dockedOffset + alongDelta / maxAlongEdge).coerceIn(0f, 1f),
        ).sanitized()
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
