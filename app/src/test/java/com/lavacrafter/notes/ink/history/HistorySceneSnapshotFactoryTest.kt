// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.history

import android.graphics.RectF
import android.util.Size
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.ink.InkHistoryRenderState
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
import org.junit.Assert.assertNull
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
    fun independentPaneCapturesKeepTheSameSdkStrokeReference() {
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val original = testStroke(id = 13, bounds = RectF(10f, 20f, 30f, 40f))
        val drawingData = DrawingData().apply { strokes += original }
        try {
            val first = checkNotNull(HistorySceneSnapshotFactory.capture(state(drawingData, backgroundRenderer)))
                .pages.single().strokes.single().stroke
            val second = checkNotNull(HistorySceneSnapshotFactory.capture(
                state(drawingData, backgroundRenderer).copy(viewportRect = RectF(0f, 0f, 50f, 50f))))
                .pages.single().strokes.single().stroke
            assertNotSame(original, first)
            assertNotSame(first, second)
            assertSame(original.inkStroke, first.inkStroke)
            assertSame(original.inkStroke, second.inkStroke)
            assertTrue(first.points.isEmpty())
            assertTrue(second.points.isEmpty())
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
            val temporary = testStroke(id = 99, bounds = RectF(1f, 1f, 2f, 2f))
            drawingData.strokes.add(temporary)
            drawingData.strokes.removeAt(1)
            val secondScene = checkNotNull(
                HistorySceneSnapshotFactory.capture(
                    state = initialState.copy(contentRevision = drawingData.contentRevision),
                    previous = firstScene,
                ),
            )

            assertSame(firstSnapshot, secondScene.pages.single().strokes.single())
            assertNull(secondScene.mutationFromPrevious)

            drawingData.strokes[0] = original.copy(bounds = RectF(50f, 60f, 70f, 80f))
            val thirdScene = checkNotNull(
                HistorySceneSnapshotFactory.capture(
                    state = initialState.copy(contentRevision = drawingData.contentRevision),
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
    fun captureRejectsAStateWhoseContentRevisionLostTheMutationRace() {
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val drawingData = DrawingData()
        val staleState = state(drawingData, backgroundRenderer)
        try {
            drawingData.strokes.add(testStroke(id = 13, bounds = RectF(10f, 20f, 30f, 40f)))

            assertNull(HistorySceneSnapshotFactory.capture(staleState))
        } finally {
            backgroundRenderer.close()
        }
    }

    @Test
    fun appendAndRemovalUpdateOnlyTouchedImmutableChunks() {
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val initialStrokes = (0 until 300).map { testStroke(it, RectF(10f, 20f, 30f, 40f)) }
        val drawingData = DrawingData().apply { strokes.addAll(initialStrokes) }
        val initialState = state(drawingData, backgroundRenderer).copy(
            contentRevision = drawingData.contentRevision,
        )
        try {
            val first = checkNotNull(HistorySceneSnapshotFactory.capture(initialState))
            val firstChunks = first.pages.single().chunkedStrokes().chunks
            assertEquals(3, firstChunks.size)

            val appendedStroke = testStroke(300, RectF(50f, 60f, 70f, 80f))
            drawingData.strokes.add(appendedStroke)
            val second = checkNotNull(
                HistorySceneSnapshotFactory.capture(
                    state = initialState.copy(
                        contentRevision = drawingData.contentRevision,
                        historyInvalidationScope = HistoryInvalidationScope.handoffStrokeAdded(appendedStroke),
                    ),
                    previous = first,
                ),
            )
            val secondChunks = second.pages.single().chunkedStrokes().chunks
            assertEquals(listOf(300), second.mutationFromPrevious?.added?.map { it.stroke.stroke.id })
            assertSame(firstChunks[0], secondChunks[0])
            assertSame(firstChunks[1], secondChunks[1])
            assertNotSame(firstChunks[2], secondChunks[2])

            val removedStroke = drawingData.strokes[150]
            drawingData.strokes.removeAt(150)
            val third = checkNotNull(
                HistorySceneSnapshotFactory.capture(
                    state = initialState.copy(
                        contentRevision = drawingData.contentRevision,
                        historyInvalidationScope = HistoryInvalidationScope.strokesRemoved(listOf(removedStroke)),
                    ),
                    previous = second,
                ),
            )
            val thirdChunks = third.pages.single().chunkedStrokes().chunks
            assertEquals(listOf(removedStroke.id), third.mutationFromPrevious?.removed?.map { it.stroke.stroke.id })
            assertSame(secondChunks[0], thirdChunks[0])
            assertNotSame(secondChunks[1], thirdChunks[1])
            assertSame(secondChunks[2], thirdChunks[2])
            assertEquals(300, first.pages.single().strokes.size)
            assertEquals(301, second.pages.single().strokes.size)
            assertEquals(300, third.pages.single().strokes.size)
        } finally {
            backgroundRenderer.close()
        }
    }

    @Test
    fun continuousAppendsStayIncrementalAfterInitialCapture() {
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val drawingData = DrawingData()
        val initialState = state(drawingData, backgroundRenderer).copy(
            contentRevision = drawingData.contentRevision,
        )
        try {
            var scene = checkNotNull(HistorySceneSnapshotFactory.capture(initialState))
            repeat(300) { id ->
                val added = testStroke(id, RectF(10f, 20f, 30f, 40f))
                drawingData.strokes.add(added)
                scene = checkNotNull(
                    HistorySceneSnapshotFactory.capture(
                        state = initialState.copy(
                            contentRevision = drawingData.contentRevision,
                            historyInvalidationScope = HistoryInvalidationScope.handoffStrokeAdded(added),
                        ),
                        previous = scene,
                    ),
                )
                assertEquals(listOf(id), scene.mutationFromPrevious?.added?.map { it.stroke.stroke.id })
            }
            assertEquals(300, scene.pages.single().strokes.size)
        } finally {
            backgroundRenderer.close()
        }
    }

    @Test
    fun oversizedAppendFallsBackToFullCaptureWithoutRetainingAnUnboundedJournal() {
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val drawingData = DrawingData()
        val initialState = state(drawingData, backgroundRenderer)
        try {
            val first = checkNotNull(HistorySceneSnapshotFactory.capture(initialState))
            val added = (0..4_096).map { id ->
                testStroke(id, RectF(10f, 20f, 30f, 40f))
            }
            drawingData.strokes.addAll(added)

            val second = checkNotNull(
                HistorySceneSnapshotFactory.capture(
                    state = initialState.copy(
                        contentRevision = drawingData.contentRevision,
                        historyInvalidationScope = HistoryInvalidationScope.StrokeMutation(
                            addedStrokes = added,
                            removedStrokes = emptyList(),
                        ),
                    ),
                    previous = first,
                ),
            )

            assertNull(second.mutationFromPrevious)
            assertEquals(added.size, second.pages.single().strokes.size)
        } finally {
            backgroundRenderer.close()
        }
    }

    @Test
    fun coalescedWriteEraseAndEraseWritePreserveCompleteJournalProofAndOrder() {
        val background = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val survivor = testStroke(1, RectF(10f, 20f, 30f, 40f))
        val erased = testStroke(2, RectF(40f, 20f, 60f, 40f))
        val transient = testStroke(3, RectF(70f, 20f, 90f, 40f))
        val data = DrawingData().apply { strokes.addAll(listOf(survivor, erased)) }
        val initial = state(data, background)
        try {
            val source = checkNotNull(HistorySceneSnapshotFactory.capture(initial))
            data.strokes.add(transient)
            data.strokes.remove(transient)
            data.strokes.remove(erased)
            data.strokes.add(erased) // Re-add the same instance, with a new source order.
            val scope = HistoryInvalidationScope.handoffStrokeAdded(transient)
                .merge(HistoryInvalidationScope.strokesRemoved(listOf(transient, erased)))
                .merge(HistoryInvalidationScope.strokesAdded(listOf(erased)))
            val captured = checkNotNull(HistorySceneSnapshotFactory.capture(initial.copy(
                contentRevision = data.contentRevision, historyInvalidationScope = scope), source))
            assertEquals(listOf(1, 2), captured.pages.single().strokes.map { it.stroke.id })
            assertSame(source.pages.single().strokes[0], captured.pages.single().strokes[0])
            assertTrue(captured.pages.single().strokes[1].sourceOrder > source.pages.single().strokes[1].sourceOrder)
            assertEquals(setOf(2, 3), captured.mutationFromPrevious?.added?.map { it.stroke.stroke.id }?.toSet())
            assertEquals(setOf(2, 3), captured.mutationFromPrevious?.removed?.map { it.stroke.stroke.id }?.toSet())
            val undeclared = checkNotNull(HistorySceneSnapshotFactory.capture(initial.copy(
                contentRevision = data.contentRevision,
                historyInvalidationScope = HistoryInvalidationScope.strokesAdded(listOf(erased))), source))
            assertNull("Incomplete declarations cannot prove regional reuse", undeclared.mutationFromPrevious)
        } finally { background.close() }
    }

    @Test
    fun frozenRegionQueryPreservesOrderAndConservativelyIncludesInvalidAndExpandedBounds() {
        val snapshots = (0 until 300).map { id ->
            val bounds = when (id) {
                140 -> HistoryRect(Float.NaN, 0f, 5f, 5f)
                150 -> null
                else -> HistoryRect(id * 10f, 20f, id * 10f + 1f, 21f)
            }
            HistoryStrokeSnapshot(testStroke(id, RectF()), bounds, sourceOrder = id.toLong())
        }
        val index = HistoryChunkedStrokeList.from(snapshots)
        // Brush radius + AA pad extends x=2000's bounds to x=1996.
        val query = listOf(HistoryRect(1996f, 20f, 1998f, 21f))
        assertEquals(listOf(140, 150, 200), index.queryRegions(query).map { it.stroke.id })
        assertEquals(listOf(150, 200), index.queryRegions(query, setOf(150, 200)).map { it.stroke.id })
        val reused = HistoryChunkedStrokeList.fromChunks(index.chunks, index)
        assertEquals(index.queryRegions(query), reused.queryRegions(query))
        assertEquals(emptyList<HistoryStrokeSnapshot>(), reused.queryRegions(emptyList()))
    }

    @Test
    fun intersectsAnyMatchesNonEmptyRegionQuery() {
        val bounded = (0 until 300).map { id ->
            HistoryStrokeSnapshot(testStroke(id, RectF()), HistoryRect(id * 10f, 20f, id * 10f + 1f, 21f),
                sourceOrder = id.toLong())
        }
        val conservative = bounded + listOf(
            HistoryStrokeSnapshot(testStroke(400, RectF()), null, sourceOrder = 400L),
            HistoryStrokeSnapshot(testStroke(401, RectF()), HistoryRect(Float.NaN, 0f, 5f, 5f), sourceOrder = 401L),
        )
        val probes = listOf(
            HistoryRect(1996f, 20f, 1998f, 21f), // expanded bounds of id 200 only
            HistoryRect(0f, 100f, 50f, 200f), // below every bounded stroke
            HistoryRect(5000f, 0f, 6000f, 50f), // beyond the last chunk
            HistoryRect(-50f, 0f, -10f, 50f),
        )
        for (strokes in listOf(bounded, conservative)) {
            val index = HistoryChunkedStrokeList.from(strokes)
            for (rect in probes) {
                assertEquals("rect=$rect size=${strokes.size}", index.queryRegions(listOf(rect)).isNotEmpty(),
                    index.intersectsAny(rect))
            }
        }
        assertEquals(false, HistoryChunkedStrokeList.from(bounded).intersectsAny(probes[1]))
        assertEquals(true, HistoryChunkedStrokeList.from(conservative).intersectsAny(probes[1]))
    }

    @Test
    fun hidingAndShowingAWholeChunkKeepsChunksWithinChunkSize() {
        val backgroundRenderer = PageBackgroundRenderer(RuntimeEnvironment.getApplication())
        val size = HistoryChunkedStrokeList.CHUNK_SIZE
        val drawingData = DrawingData().apply {
            repeat(size * 2) { id -> strokes += testStroke(id = id, bounds = RectF(1f, 1f + id * 0.1f, 2f, 2f + id * 0.1f)) }
        }
        val visible = state(drawingData, backgroundRenderer)
        try {
            val first = checkNotNull(HistorySceneSnapshotFactory.capture(visible))
            assertEquals(listOf(size, size), first.pages.single().chunkedStrokes().chunks.map { it.size })
            // A lasso selection that is exactly the first chunk: hiding it empties that chunk, so the scene drops it.
            val hiddenIds = (0 until size).toList()
            val hiddenScene = checkNotNull(HistorySceneSnapshotFactory.capture(
                visible.copy(
                    hiddenStrokeIds = hiddenIds.toSet(),
                    historyInvalidationScope = HistoryInvalidationScope.hiddenStrokesChanged(emptyList(), hiddenIds),
                ),
                previous = first,
            ))
            assertEquals(size, hiddenScene.pages.single().strokes.size)
            val shown = checkNotNull(HistorySceneSnapshotFactory.capture(
                visible.copy(historyInvalidationScope = HistoryInvalidationScope.hiddenStrokesChanged(hiddenIds, emptyList())),
                previous = hiddenScene,
            ))

            assertTrue("shown again as a delta", shown.mutationFromPrevious != null)
            val chunks = shown.pages.single().chunkedStrokes().chunks
            assertTrue("chunk sizes ${chunks.map { it.size }}", chunks.all { it.size <= size })
            assertEquals((0 until size * 2).toList(), shown.pages.single().strokes.map { it.stroke.id })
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
        contentRevision = drawingData.contentRevision,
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
