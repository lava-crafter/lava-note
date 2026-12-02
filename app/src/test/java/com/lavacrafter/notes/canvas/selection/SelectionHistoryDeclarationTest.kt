// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.selection

import android.graphics.Color
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.SelectionBounds
import com.lavacrafter.notes.SelectionController
import com.lavacrafter.notes.SelectionHandle
import com.lavacrafter.notes.StrokeSelectionState
import com.lavacrafter.notes.canvas.history.CanvasHistoryController
import com.lavacrafter.notes.canvas.history.CanvasHistoryState
import com.lavacrafter.notes.canvas.history.HistoryRedrawScheduler
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.ink.HistoryInvalidationScope
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #164: a selection edit changes the drawing data at once, so its stroke scope must reach the history view in the
 * same step (`recordInvalidation`), not with the coalesced redraw 16 ms later. In between, a history frame would see
 * the new revision with an undeclared journal, fall back to a full capture and evict every HIGH tile.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SelectionHistoryDeclarationTest {
    @Test fun committedLassoMoveDeclaresTheReplacementBeforeAnyRedraw() {
        val fixture = Fixture()
        fixture.select(1, 2)
        fixture.controller.beginSelectionMoveOrTransform(
            SelectionHandle.MOVE, Offset(5f, 5f), null, { null }, { false }, {},
        )
        fixture.controller.commitSelectionTransform(
            selectedImageObjectId = null,
            currentBounds = BOUNDS,
            imageTransformStartObject = null,
            selectedImageObjectProvider = { null },
            replaceImageObject = {},
            currentPageLayoutProvider = { null },
            transformStroke = { stroke, _ -> stroke.copy(bounds = RectF(50f, 50f, 60f, 60f)) },
            imageTransformStartObjectSetter = {},
        )

        val declared = fixture.scheduler.recorded.single() as HistoryInvalidationScope.StrokeMutation
        assertEquals(listOf(1, 2), declared.removedStrokes.map { it.id })
        assertEquals(listOf(1, 2), declared.addedStrokes.map { it.id })
        fixture.assertRedrawsCarryNoStrokeScope()
    }

    @Test fun deletedSelectionDeclaresTheRemovalBeforeAnyRedraw() {
        val fixture = Fixture()
        fixture.select(2)
        assertTrue(fixture.controller.deleteSelection(selectedImageObjectId = null))

        val declared = fixture.scheduler.recorded.single() as HistoryInvalidationScope.StrokeMutation
        assertEquals(listOf(2), declared.removedStrokes.map { it.id })
        assertTrue(declared.addedStrokes.isEmpty())
        fixture.assertRedrawsCarryNoStrokeScope()
    }

    private class RecordingScheduler : HistoryRedrawScheduler {
        val recorded = mutableListOf<HistoryInvalidationScope>()
        val redraws = mutableListOf<HistoryInvalidationScope>()
        override fun recordInvalidation(invalidationScope: HistoryInvalidationScope) { recorded += invalidationScope }
        override fun requestRedraw(reason: String, invalidationScope: HistoryInvalidationScope) { redraws += invalidationScope }
        override fun requestRedrawAfterInputIdle(reason: String, invalidationScope: HistoryInvalidationScope) {
            redraws += invalidationScope
        }
        override fun flushNow(reason: String, invalidationScope: HistoryInvalidationScope) { redraws += invalidationScope }
        override fun onRealtimeInputStarted() = Unit
        override fun onRealtimeInputEnded() = Unit
    }

    private class Fixture {
        val scheduler = RecordingScheduler()
        private val images = mutableListOf<ImageObjectData>()
        private val selection = StrokeSelectionState()
        private val drawing = DrawingData().apply { (1..3).forEach { strokes += stroke(it) } }
        private val history = CanvasHistoryController(drawing, images, historyStateProvider = { CanvasHistoryState() })
        private val frame = SelectionController()
        private val imageSelection = ImageSelectionController(images)
        val controller = CanvasSelectionController(
            selectionController = frame,
            strokeSelectionState = selection,
            historyCanvasViewProvider = { null },
            historyRedrawScheduler = scheduler,
            selectionOverlayViewProvider = { null },
            documentContentViewProvider = { null },
            selectedImageObjectIdSetter = {},
            imageTransformStartObjectSetter = {},
            selectionMenuVisibleSetter = {},
            selectionMenuAnchorSetter = {},
            activeLassoPageIndexSetter = {},
            activeLassoPageIndexProvider = { null },
            currentPageLayoutProvider = { null },
            viewportTransformProvider = { CanvasViewportTransform(1f, 0f, 0f) },
            selectedToolTypeProvider = { ToolType.LASSO },
            selectionSessionController = SelectionSessionController(
                drawing, images, selectionController = frame, strokeSelectionState = selection, historyController = history,
            ),
            strokeIntersectsLasso = { _, _ -> false },
            selectionBoundsFromStrokeDataProvider = { null },
            selectionBoundsFromStrokesProvider = { BOUNDS },
            selectedStrokesProvider = { emptyList() },
            imageObjectsProvider = { images },
            mathWidgetsProvider = { emptyList() },
            imageSelectionController = imageSelection,
            historyController = history,
            persistImageObjects = {},
            persistMathWidgets = {},
            removeMathWidgetById = { false },
            replaceImageObject = imageSelection::replaceImageObject,
            updateMathWidgetById = { _, _ -> },
            persistSelectionMutation = { _, _ -> },
            imageCropSession = ImageCropSession(),
        )

        fun select(vararg ids: Int) {
            selection.setSelectedStrokeIds(ids.toList())
            frame.setSelection(BOUNDS)
        }

        fun assertRedrawsCarryNoStrokeScope() {
            assertTrue("a redraw was requested", scheduler.redraws.isNotEmpty())
            assertTrue(
                "stroke scope must not wait for the coalesced redraw: ${scheduler.redraws}",
                scheduler.redraws.none { it is HistoryInvalidationScope.StrokeMutation || it == HistoryInvalidationScope.Full },
            )
        }

        private fun stroke(id: Int) = Stroke(
            id = id,
            brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
            inkStroke = allocateWithoutConstructor(InkStroke::class.java),
            bounds = RectF(id * 10f, 0f, id * 10f + 5f, 5f),
            points = listOf(StrokePoint(id * 10f, 0f, 1f, 0L)),
            pageIndex = 0,
        )

        @Suppress("UNCHECKED_CAST")
        private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
            val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
            unsafeField.isAccessible = true
            return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
        }
    }

    private companion object {
        val BOUNDS = SelectionBounds(0f, 0f, 40f, 10f)
    }
}
