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
        }
    }

    @Test
    fun dockedOffsetIsClamped() {
        val config = ToolbarLayoutConfig(
            dockEdge = ToolbarDockEdge.TOP,
            dockedOffset = 0.95f,
        )
        assertEquals(
            1f,
            controller.dragDocked(config, 500f, 0f, viewport, horizontalToolbar).dockedOffset,
        )
        assertEquals(
            0f,
            controller.dragDocked(config, -1000f, 0f, viewport, horizontalToolbar).dockedOffset,
        )
    }

    @Test
    fun inwardDragReleasesDockAndKeepsLastFloatingOrientation() {
        val config = ToolbarLayoutConfig(
            orientation = ToolbarOrientation.VERTICAL,
            position = ToolbarPosition(0.7f, 0.3f),
            dockEdge = ToolbarDockEdge.TOP,
        )
        assertEquals(ToolbarOrientation.HORIZONTAL, controller.resolvedOrientation(config))

        val result = controller.dragDocked(
            config,
            totalDeltaX = 0f,
            totalDeltaY = 80f,
            viewport = viewport,
            toolbar = horizontalToolbar,
        )

        assertEquals(ToolbarDockEdge.NONE, result.dockEdge)
        assertEquals(ToolbarOrientation.VERTICAL, controller.resolvedOrientation(result))
        assertEquals(ToolbarOrientation.VERTICAL, result.orientation)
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
    fun keyboardNudgeMovesFloatingAndDockedToolbarWithoutChangingMode() {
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
        assertEquals(ToolbarDockEdge.TOP, docked.dockEdge)
        assertTrue(docked.dockedOffset > 0.5f)
    }

    private fun edgePositions(): List<ToolbarPosition> = listOf(
        ToolbarPosition(x = 0.5f, y = 0f),
        ToolbarPosition(x = 0.5f, y = 1f),
        ToolbarPosition(x = 0f, y = 0.5f),
        ToolbarPosition(x = 1f, y = 0.5f),
    )
}
