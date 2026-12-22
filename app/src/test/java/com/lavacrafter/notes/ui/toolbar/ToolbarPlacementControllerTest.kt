// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ui.toolbar

import com.lavacrafter.notes.data.ToolbarDockPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolbarPlacementControllerTest {
    private val viewport = ToolbarPixelSize(width = 1000f, height = 700f)
    private val horizontalToolbar = ToolbarPixelSize(width = 400f, height = 48f)
    private val controller = ToolbarPlacementController(
        snapThresholdPx = 40f,
        releaseThresholdPx = 56f,
    )

    @Test
    fun disabledPolicyNeverDocksNearAnyEdge() {
        edgePositions().forEach { position ->
            val result = controller.finishFloatingDrag(
                ToolbarLayoutConfig(position = position),
                viewport,
                horizontalToolbar,
                ToolbarDockPolicy.DISABLED,
            )
            assertEquals(ToolbarDockEdge.NONE, result.dockEdge)
        }
    }

    @Test
    fun autoEdgePolicyDocksAtAllFourEdges() {
        val expected = listOf(
            ToolbarDockEdge.TOP,
            ToolbarDockEdge.BOTTOM,
            ToolbarDockEdge.LEFT,
            ToolbarDockEdge.RIGHT,
        )
        edgePositions().zip(expected).forEach { (position, edge) ->
            val result = controller.finishFloatingDrag(
                ToolbarLayoutConfig(position = position),
                viewport,
                horizontalToolbar,
                ToolbarDockPolicy.AUTO_EDGE,
            )
            assertEquals(edge, result.dockEdge)
            assertEquals(0.5f, result.dockedOffset)
        }
    }

    @Test
    fun dockedToolbarIsCenteredAndIgnoresAlongEdgeDrag() {
        val config = ToolbarLayoutConfig(
            dockEdge = ToolbarDockEdge.TOP,
            dockedOffset = 0.95f,
        )
        assertEquals(ToolbarPixelPosition(300f, 0f), controller.positionFor(config, viewport, horizontalToolbar))
        assertEquals(config, controller.dragDocked(config, 500f, 0f, viewport, horizontalToolbar))
        assertEquals(config, controller.dragDocked(config, -1000f, 0f, viewport, horizontalToolbar))
    }

    @Test
    fun inwardDragReleasesDockAndKeepsLastFloatingOrientation() {
        val dockedToolbar = ToolbarPixelSize(width = 96f, height = 48f)
        val floatingToolbar = ToolbarPixelSize(width = 48f, height = 96f)
        val config = ToolbarLayoutConfig(
            orientation = ToolbarOrientation.VERTICAL,
            position = ToolbarPosition(0.7f, 0.3f),
            dockEdge = ToolbarDockEdge.TOP,
        )

        val result = controller.dragDocked(
            config = config,
            totalDeltaX = 0f,
            totalDeltaY = 80f,
            viewport = viewport,
            toolbar = dockedToolbar,
        )

        assertEquals(ToolbarDockEdge.NONE, result.dockEdge)
        assertEquals(ToolbarOrientation.VERTICAL, controller.resolvedOrientation(result))
        assertEquals(ToolbarOrientation.VERTICAL, result.orientation)
        val floatingPosition = controller.positionFor(result, viewport, floatingToolbar)
        assertEquals(500f, floatingPosition.x + floatingToolbar.width / 2f, 0.01f)
        assertEquals(104f, floatingPosition.y + floatingToolbar.height / 2f, 0.01f)
        val continued = controller.dragFloating(
            config = result,
            deltaX = 20f,
            deltaY = 15f,
            viewport = viewport,
            toolbar = controller.floatingToolbarSize(config, dockedToolbar),
        )
        val continuedPosition = controller.positionFor(continued, viewport, floatingToolbar)
        assertEquals(floatingPosition.x + 20f, continuedPosition.x, 0.01f)
        assertEquals(floatingPosition.y + 15f, continuedPosition.y, 0.01f)
    }

    @Test
    fun windowResizeAlwaysProducesLegalPosition() {
        val resizedViewport = ToolbarPixelSize(width = 180f, height = 120f)
        val oversizedToolbar = ToolbarPixelSize(width = 240f, height = 160f)
        val position = controller.positionFor(
            ToolbarLayoutConfig(position = ToolbarPosition(1f, 1f)),
            resizedViewport,
            oversizedToolbar,
        )
        assertEquals(0f, position.x)
        assertEquals(0f, position.y)
    }

    @Test
    fun disablingPolicyRestoresStoredFloatingPosition() {
        val config = ToolbarLayoutConfig(
            position = ToolbarPosition(0.72f, 0.41f),
            dockEdge = ToolbarDockEdge.RIGHT,
            dockedOffset = 0.9f,
        )
        val result = controller.applyPolicy(config, ToolbarDockPolicy.DISABLED)
        assertEquals(ToolbarDockEdge.NONE, result.dockEdge)
        assertEquals(ToolbarPosition(0.72f, 0.41f), result.position)
    }

    @Test
    fun placementModelReflectsFloatingAndDockedConfig() {
        assertTrue(controller.placement(ToolbarLayoutConfig()) is ToolbarPlacement.Floating)
        val docked = controller.placement(
            ToolbarLayoutConfig(dockEdge = ToolbarDockEdge.BOTTOM, dockedOffset = 0.25f),
        )
        assertEquals(ToolbarPlacement.Docked(ToolbarDockEdge.BOTTOM, 0.25f), docked)
    }

    @Test
    fun dockTransitionCapturesLivePositionAndDockTarget() {
        val floating = ToolbarLayoutConfig(position = ToolbarPosition(x = 0.5f, y = 0.5f))
        val docked = floating.copy(dockEdge = ToolbarDockEdge.TOP)

        val transition = requireNotNull(
            controller.placementTransition(floating, docked, viewport, horizontalToolbar),
        )

        assertEquals(ToolbarPixelPosition(300f, 326f), transition.from)
        assertEquals(ToolbarPixelPosition(300f, 0f), transition.to)
        assertEquals(
            ToolbarPixelPosition(300f, 163f),
            controller.interpolatePosition(transition.from, transition.to, 0.5f),
        )
    }

    @Test
    fun unchangedPixelPlacementDoesNotCreateTransition() {
        val config = ToolbarLayoutConfig(dockEdge = ToolbarDockEdge.TOP)

        assertEquals(
            null,
            controller.placementTransition(config, config.copy(dockedOffset = 0.9f), viewport, horizontalToolbar),
        )
        assertEquals(
            ToolbarPixelPosition(300f, 326f),
            controller.interpolatePosition(
                ToolbarPixelPosition(300f, 0f),
                ToolbarPixelPosition(300f, 326f),
                fraction = 2f,
            ),
        )
    }

    @Test
    fun keyboardNudgeMovesOnlyFloatingToolbar() {
        val floating = controller.nudge(
            config = ToolbarLayoutConfig(position = ToolbarPosition(0.5f, 0.5f)),
            deltaX = 100f,
            deltaY = -50f,
            viewport = viewport,
            toolbar = horizontalToolbar,
        )
        assertEquals(ToolbarDockEdge.NONE, floating.dockEdge)
        assertTrue(floating.position.x > 0.5f)
        assertTrue(floating.position.y < 0.5f)

        val docked = controller.nudge(
            config = ToolbarLayoutConfig(dockEdge = ToolbarDockEdge.TOP, dockedOffset = 0.5f),
            deltaX = 100f,
            deltaY = 200f,
            viewport = viewport,
            toolbar = horizontalToolbar,
        )
        assertEquals(
            ToolbarLayoutConfig(dockEdge = ToolbarDockEdge.TOP, dockedOffset = 0.5f).sanitized(),
            docked,
        )
    }

    @Test
    fun dockEdgesResolveToExpectedOrientation() {
        listOf(ToolbarDockEdge.TOP, ToolbarDockEdge.BOTTOM).forEach { edge ->
            val config = ToolbarLayoutConfig(orientation = ToolbarOrientation.VERTICAL, dockEdge = edge)
            assertEquals(
                ToolbarOrientation.HORIZONTAL,
                config.resolvedOrientation(),
            )
            assertEquals(
                config.resolvedOrientation(),
                controller.resolvedOrientation(config),
            )
        }
        listOf(ToolbarDockEdge.LEFT, ToolbarDockEdge.RIGHT).forEach { edge ->
            val config = ToolbarLayoutConfig(orientation = ToolbarOrientation.HORIZONTAL, dockEdge = edge)
            assertEquals(
                ToolbarOrientation.VERTICAL,
                config.resolvedOrientation(),
            )
            assertEquals(
                config.resolvedOrientation(),
                controller.resolvedOrientation(config),
            )
        }
    }

    @Test
    fun horizontalDockLayoutReservesBothEdgeControlTargets() {
        val layout = resolveHorizontalDockLayout(
            viewportWidthPx = 320f,
            leadingInsetPx = 48f,
            trailingInsetPx = 48f,
        )

        assertEquals(48f, layout.leadingInsetPx, 0f)
        assertEquals(48f, layout.trailingInsetPx, 0f)
        assertEquals(224f, layout.availableWidthPx, 0f)
    }

    @Test
    fun measuredHorizontalDockPositionStaysInsideReservedSpan() {
        val layout = resolveHorizontalDockLayout(
            viewportWidthPx = 320f,
            leadingInsetPx = 48f,
            trailingInsetPx = 48f,
        )
        val toolbar = ToolbarPixelSize(width = 204f, height = 48f)
        val dockViewport = viewport.copy(width = 320f)

        val position = controller.positionForHorizontalDock(
            config = ToolbarLayoutConfig(dockEdge = ToolbarDockEdge.TOP),
            viewport = dockViewport,
            toolbar = toolbar,
            layout = layout,
        )

        assertEquals(58f, position.x, 0f)
        assertTrue(position.x >= layout.leadingInsetPx)
        assertTrue(position.x + toolbar.width <= dockViewport.width - layout.trailingInsetPx)
    }

    /** Only the sidebar button is reserved: the toolbar keeps to the middle, and makes way only when it is wide. */
    @Test
    fun aDockedToolbarIsCentredOnTheWholeBandUntilItReachesTheSidebarButton() {
        val layout = resolveHorizontalDockLayout(viewportWidthPx = 320f, leadingInsetPx = 48f, trailingInsetPx = 0f)
        fun left(width: Float) = controller.positionForHorizontalDock(
            config = ToolbarLayoutConfig(dockEdge = ToolbarDockEdge.TOP),
            viewport = viewport.copy(width = 320f),
            toolbar = ToolbarPixelSize(width = width, height = 48f),
            layout = layout,
        ).x

        assertEquals(60f, left(200f), 0f)
        assertEquals(48f, left(260f), 0f)
        assertEquals(48f, left(272f), 0f)
    }

    @Test
    fun unmeasuredHorizontalDockPositionStartsAtLeadingReservedEdge() {
        val layout = resolveHorizontalDockLayout(
            viewportWidthPx = 320f,
            leadingInsetPx = 48f,
            trailingInsetPx = 48f,
        )

        val position = controller.positionForHorizontalDock(
            config = ToolbarLayoutConfig(dockEdge = ToolbarDockEdge.TOP),
            viewport = viewport.copy(width = 320f),
            toolbar = ToolbarPixelSize(width = 0f, height = 0f),
            layout = layout,
        )

        assertEquals(48f, position.x, 0f)
    }

    private fun edgePositions(): List<ToolbarPosition> = listOf(
        ToolbarPosition(x = 0.5f, y = 0f),
        ToolbarPosition(x = 0.5f, y = 1f),
        ToolbarPosition(x = 0f, y = 0.5f),
        ToolbarPosition(x = 1f, y = 0.5f),
    )
}
