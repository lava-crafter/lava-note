package com.lavacrafter.notes.canvas.ui

import android.graphics.RectF
import com.lavacrafter.notes.canvas.CanvasInputState
import com.lavacrafter.notes.canvas.CanvasTransientState
import com.lavacrafter.notes.canvas.CanvasUiState
import com.lavacrafter.notes.canvas.math.CanvasMathState
import com.lavacrafter.notes.canvas.scene.CanvasSceneCoordinator
import com.lavacrafter.notes.canvas.scene.CanvasSceneInput
import com.lavacrafter.notes.canvas.render.CanvasRuntimeState
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathRenderConfig
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.ToolType
import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Test

class CanvasRouteLayerStateFactoryTest {
    @Test
    fun surfaceCarriesMinimumReachableViewportScale() {
        val scene = CanvasSceneCoordinator().snapshot(
            CanvasSceneInput(
                noteId = 1L,
                branchId = "main",
                drawingData = DrawingData(),
                sceneContentRevision = 0L,
                layoutRevision = 0L,
                canvasConfig = CanvasConfig(),
                canvasDimensions = null,
                pageLayout = null,
                pageGapPx = 0f,
                pageContents = emptyList(),
                imageObjects = emptyList(),
                mathWidgets = emptyList(),
                noteContentFileStore = null,
                viewportTransform = CanvasViewportTransform(1f, 0f, 0f),
                viewportRect = RectF(0f, 0f, 100f, 100f),
                isInteracting = false,
            ),
        )
        val uiState = CanvasUiState(initialSavedCanvasPageHeight = null)

        val result = CanvasRouteLayerStateFactory.surface(
            sceneSnapshot = scene,
            mathState = CanvasMathState(
                initialMathEditorRequest = MathEditorRequest(MathEditorOperation.FUNCTION, com.lavacrafter.notes.math.MathPoint(0.0, 0.0)),
            ),
            mathRenderConfig = MathRenderConfig.fromDecimalPlaces(5),
            loadVersion = 0,
            appliedLoadVersion = 0,
            useAndroidxInkBackend = true,
            inputRouteState = CanvasInputRouteState.from(
                inputState = CanvasInputState(uiState),
                transientState = CanvasTransientState(uiState),
            ),
            selectedToolType = ToolType.PEN,
            runtimeState = CanvasRuntimeState.VisibleFocused,
            minimumReachableViewportScale = 0.28f,
        )

        assertEquals(0.28f, result.render.minimumReachableViewportScale, 0f)
        assertEquals(5, result.math.renderConfig.decimalPlaces)
    }
}
