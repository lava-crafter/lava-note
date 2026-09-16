package com.lavacrafter.notes.ink.history

import android.graphics.RectF
import android.util.Size
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.ink.InkHistoryRenderState
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.ink.PageBackgroundRenderer
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistorySceneSnapshotFactoryTest {
    @Test
    fun destructiveInputsChangeContentIdentityButViewportMovementDoesNot() {
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val drawingData = DrawingData()
        val state = state(drawingData, backgroundRenderer)
        try {
            val identity = HistorySceneSnapshotFactory.identityFor(state)

            assertEquals(
                identity,
                HistorySceneSnapshotFactory.identityFor(
                    state.copy(
                        viewportRect = RectF(50f, 50f, 150f, 150f),
                        viewportGeneration = 99L,
                    ),
                ),
            )
            assertNotEquals(identity, HistorySceneSnapshotFactory.identityFor(state.copy(contentRevision = 2L)))
            assertNotEquals(identity, HistorySceneSnapshotFactory.identityFor(state.copy(activeBranchId = "other")))
            assertNotEquals(identity, HistorySceneSnapshotFactory.identityFor(state.copy(hiddenStrokeIds = setOf(4))))
            assertNotEquals(identity, HistorySceneSnapshotFactory.identityFor(state.copy(canvasDimensions = Size(200, 100))))
            assertNotEquals(
                identity,
                HistorySceneSnapshotFactory.identityFor(
                    state.copy(viewportTransform = state.viewportTransform.copy(invertYAxis = true)),
                ),
            )
        } finally {
            backgroundRenderer.close()
        }
    }

    @Test
    fun legacyCanvasCaptureCreatesPageAnchoredImmutableScene() {
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val state = state(DrawingData(), backgroundRenderer)
        try {
            val scene = checkNotNull(HistorySceneSnapshotFactory.capture(state))

            assertEquals(state.sceneGeneration, scene.sceneGeneration)
            assertEquals(HistoryRect(0f, 0f, 100f, 100f), scene.pages.single().identity.documentRect)
            assertEquals(scene.identity, scene.pages.single().identity.content)
        } finally {
            backgroundRenderer.close()
        }
    }

    @Test
    fun captureFreezesBoundsWithoutRetainingRawPoints() {
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val drawingData = DrawingData().apply {
            strokes += testStroke(id = 11, bounds = null)
        }
        try {
            val snapshot = checkNotNull(HistorySceneSnapshotFactory.capture(state(drawingData, backgroundRenderer)))
                .pages.single().strokes.single()

            assertEquals(HistoryRect(10f, 20f, 30f, 40f), snapshot.documentBounds)
            assertEquals(RectF(10f, 20f, 30f, 40f), snapshot.stroke.bounds)
            assertTrue(snapshot.stroke.points.isEmpty())
        } finally {
            backgroundRenderer.close()
        }
    }

    @Test
    fun captureReusesOnlyUnchangedStrokeInstancesAcrossContentRevisions() {
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val original = testStroke(id = 12, bounds = RectF(10f, 20f, 30f, 40f))
        val drawingData = DrawingData().apply { strokes += original }
        val initialState = state(drawingData, backgroundRenderer)
        try {
            val firstScene = checkNotNull(HistorySceneSnapshotFactory.capture(initialState))
            val firstSnapshot = firstScene.pages.single().strokes.single()
            val secondScene = checkNotNull(
                HistorySceneSnapshotFactory.capture(
                    state = initialState.copy(contentRevision = 2L),
                    previous = firstScene,
                ),
            )

            assertSame(firstSnapshot, secondScene.pages.single().strokes.single())

            drawingData.strokes[0] = original.copy(bounds = RectF(50f, 60f, 70f, 80f))
            val thirdScene = checkNotNull(
                HistorySceneSnapshotFactory.capture(
                    state = initialState.copy(contentRevision = 3L),
                    previous = secondScene,
                ),
            )
            val replacementSnapshot = thirdScene.pages.single().strokes.single()

            assertNotSame(firstSnapshot, replacementSnapshot)
            assertEquals(HistoryRect(50f, 60f, 70f, 80f), replacementSnapshot.documentBounds)
        } finally {
            backgroundRenderer.close()
        }
    }

    @Test
    fun provenTailAppendCapturesOnlyDeltaAndSharesExistingChunks() {
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val original = testStroke(id = 20, bounds = RectF(10f, 20f, 30f, 40f))
        val appended = testStroke(id = 21, bounds = RectF(40f, 50f, 60f, 70f))
        val drawingData = DrawingData().apply { strokes += original }
        val initialState = state(drawingData, backgroundRenderer).copy(contentRevision = drawingData.contentRevision)
        try {
            val first = checkNotNull(HistorySceneSnapshotFactory.capture(initialState))
            val originalSnapshot = first.pages.single().strokes.single()
            drawingData.strokes += appended

            val second = checkNotNull(
                HistorySceneSnapshotFactory.capture(
                    state = initialState.copy(
                        contentRevision = drawingData.contentRevision,
                        historyInvalidationScope = HistoryInvalidationScope.handoffStrokeAdded(appended),
                    ),
                    previous = first,
                )
            )

            assertSame(originalSnapshot, second.pages.single().strokes.first())
            assertEquals(listOf(21), second.appendDelta?.appendedStrokes?.map { it.stroke.stroke.id })
        } finally {
            backgroundRenderer.close()
        }
    }

    private fun state(drawingData: DrawingData, backgroundRenderer: PageBackgroundRenderer) = InkHistoryRenderState(
        drawingData = drawingData,
        hiddenStrokeIds = emptySet(),
        canvasConfig = CanvasConfig(),
        canvasDimensions = Size(100, 100),
        pageLayout = null,
        pageGapPx = 0f,
        viewportTransform = CanvasViewportTransform(1f, 0f, 0f),
        viewportRect = RectF(0f, 0f, 100f, 100f),
        sceneGeneration = 7L,
        contentRevision = 1L,
        noteId = 1L,
        activeBranchId = "main",
        pageBackgroundRenderer = backgroundRenderer,
        renderPageBackgrounds = false,
    )

    private fun testStroke(id: Int, bounds: RectF?): Stroke = Stroke(
        id = id,
        brush = Brush(type = ToolType.PEN, color = android.graphics.Color.BLACK, size = 4f),
        inkStroke = allocateWithoutConstructor(InkStroke::class.java),
        bounds = bounds,
        points = listOf(
            StrokePoint(10f, 20f, 1f, 0L),
            StrokePoint(30f, 40f, 1f, 8L),
        ),
        pageIndex = 0,
        coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }
}
