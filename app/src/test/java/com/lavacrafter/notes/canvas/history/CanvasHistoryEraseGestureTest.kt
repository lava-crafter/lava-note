// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.history

import android.graphics.Color
import android.graphics.RectF
import androidx.ink.strokes.Stroke as InkStroke
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.HistoryAction
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.manager.Stroke
import com.lavacrafter.notes.manager.StrokePoint
import com.lavacrafter.notes.model.Brush
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** One eraser gesture (DOWN to UP or CANCEL) is one undo step. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasHistoryEraseGestureTest {
    private val ink: InkStroke = allocateWithoutConstructor(InkStroke::class.java)
    private val drawing = DrawingData()
    private val history = CanvasHistoryState()
    private val coordinator = CanvasHistoryCoordinator().also { it.register("main", history) }
    private val controller = CanvasHistoryController(
        drawingData = drawing,
        imageObjects = mutableListOf<ImageObjectData>(),
        historyStateProvider = { history },
        currentBranchId = { "main" },
        coordinator = coordinator,
    )

    init {
        (1..20).forEach { drawing.strokes.add(stroke(it)) }
    }

    /** What eraseStrokesAlong does on a hit. */
    private fun erase(vararg ids: Int) {
        val wanted = ids.toSet()
        controller.eraseStrokes(drawing.strokes.filter { it.id in wanted })
    }

    private fun ids() = drawing.strokes.map { it.id }.toSet()

    @Test
    fun everyHitOfOneGestureIsOneUndoStep() {
        controller.beginEraseGesture()
        erase(3, 4)
        erase(9)
        erase(15, 16, 17)
        controller.endEraseGesture()

        assertEquals(1, history.undoStack.size)
        assertEquals(listOf(3, 4, 9, 15, 16, 17), (history.undoStack.single() as HistoryAction.RemoveStrokes).strokes.map { it.id })
        controller.performUndo()
        assertEquals((1..20).toSet(), ids())
        assertTrue(history.undoStack.isEmpty())
        controller.performRedo()
        assertEquals((1..20).toSet() - setOf(3, 4, 9, 15, 16, 17), ids())
    }

    @Test
    fun availabilityDuringAGestureMatchesTheFinishedGesture() {
        controller.beginEraseGesture()
        erase(3)
        erase(4)

        assertEquals(HistoryAvailability(canUndo = true, canRedo = false), controller.availability())
        controller.endEraseGesture()
        assertEquals(HistoryAvailability(canUndo = true, canRedo = false), controller.availability())
        controller.performUndo()
        assertEquals(HistoryAvailability(canUndo = false, canRedo = true), controller.availability())
    }

    @Test
    fun undoRestoresAGestureInTheOriginalStackingOrderWhateverOrderItErasedIn() {
        controller.beginEraseGesture()
        erase(16, 15)
        erase(9)
        erase(17)
        erase(3, 4)
        controller.endEraseGesture()

        assertEquals(listOf(3, 4, 9, 15, 16, 17), (history.undoStack.single() as HistoryAction.RemoveStrokes).strokes.map { it.id })
        controller.performUndo()
        assertEquals("restored strokes keep their relative stacking order", listOf(3, 4, 9, 15, 16, 17), drawing.strokes.map { it.id }.takeLast(6))
    }

    @Test
    fun twoGesturesAreTwoStepsAndUndoRestoresTheLastOneFirst() {
        controller.beginEraseGesture(); erase(1); erase(2); controller.endEraseGesture()
        controller.beginEraseGesture(); erase(5); erase(6); controller.endEraseGesture()

        assertEquals(2, history.undoStack.size)
        controller.performUndo()
        assertEquals((1..20).toSet() - setOf(1, 2), ids())
        controller.performUndo()
        assertEquals((1..20).toSet(), ids())
    }

    @Test
    fun aGestureThatErasesNothingLeavesNoUndoStep() {
        controller.beginEraseGesture()
        controller.eraseStrokes(emptyList())
        controller.endEraseGesture()
        assertTrue(history.undoStack.isEmpty())
    }

    @Test
    fun anotherActionPushedDuringTheGestureStartsANewStepInsteadOfMergingIntoIt() {
        controller.beginEraseGesture()
        erase(1)
        controller.addUndoAction(HistoryAction.AddImageObject(image()))
        erase(2)
        controller.endEraseGesture()

        assertEquals(listOf(listOf(1), null, listOf(2)), history.undoStack.map { (it as? HistoryAction.RemoveStrokes)?.strokes?.map(Stroke::id) })
    }

    @Test
    fun undoDuringTheGestureIsNotUndoneAgainByLaterHits() {
        controller.beginEraseGesture()
        erase(1, 2)
        controller.performUndo()
        erase(7)
        controller.endEraseGesture()

        assertEquals(1, history.undoStack.size)
        assertEquals(listOf(7), (history.undoStack.single() as HistoryAction.RemoveStrokes).strokes.map { it.id })
        assertTrue("a new erase clears redo", history.redoStack.isEmpty())
        assertEquals((1..20).toSet() - 7, ids())
    }

    @Test
    fun erasingOutsideAGestureIsOneStepPerCall() {
        erase(1)
        erase(2)
        assertEquals(2, history.undoStack.size)
    }

    @Test
    fun aGroupedStepCountsOnceAgainstTheUndoLimit() {
        controller.addUndoAction(HistoryAction.AddImageObject(image()))
        controller.beginEraseGesture()
        (1..20).forEach { erase(it) }
        controller.endEraseGesture()
        assertEquals("the earlier action survives a long erase", 2, history.undoStack.size)
    }

    /** Later hits join the open entry without rebuilding it; it is rebuilt once when the gesture ends. */
    @Test
    fun laterHitsOfAGestureDoNotRebuildTheUndoEntry() {
        controller.beginEraseGesture()
        erase(9)
        val first = history.undoStack.single()
        erase(3)
        erase(15, 4)
        assertSame("hits inside the gesture leave the entry alone", first, history.undoStack.single())
        controller.endEraseGesture()

        assertEquals(listOf(3, 4, 9, 15), (history.undoStack.single() as HistoryAction.RemoveStrokes).strokes.map { it.id })
    }

    /** An undo in the middle of a gesture still restores every stroke the gesture erased so far, in stacking order. */
    @Test
    fun undoInTheMiddleOfAGestureRestoresEveryHitSoFar() {
        controller.beginEraseGesture()
        erase(12)
        erase(5)
        erase(8, 2)
        controller.performUndo()

        assertEquals((1..20).toSet(), ids())
        assertEquals(listOf(2, 5, 8, 12), drawing.strokes.map { it.id }.takeLast(4))
        erase(7)
        controller.endEraseGesture()
        assertEquals(listOf(listOf(7)), history.undoStack.map { (it as HistoryAction.RemoveStrokes).strokes.map(Stroke::id) })
        assertTrue(history.redoStack.isEmpty())
    }

    /** Another action pushed in the middle of a gesture keeps the hits before it in the earlier entry. */
    @Test
    fun hitsBufferedBeforeAnotherActionStayInTheEarlierEntry() {
        controller.beginEraseGesture()
        erase(6)
        erase(1)
        controller.addUndoAction(HistoryAction.AddImageObject(image()))
        erase(4)
        erase(3)
        controller.endEraseGesture()

        assertEquals(
            listOf(listOf(1, 6), null, listOf(3, 4)),
            history.undoStack.map { (it as? HistoryAction.RemoveStrokes)?.strokes?.map(Stroke::id) },
        )
    }

    @Test
    fun aGestureOfThousandsOfSingleHitsStaysOneSortedStep() {
        val many = DrawingData()
        val manyHistory = CanvasHistoryState()
        val manyController = CanvasHistoryController(
            drawingData = many,
            imageObjects = mutableListOf<ImageObjectData>(),
            historyStateProvider = { manyHistory },
            currentBranchId = { "main" },
            coordinator = CanvasHistoryCoordinator().also { it.register("main", manyHistory) },
        )
        (1..5_000).forEach { many.strokes.add(stroke(it)) }
        val order = (1..5_000).shuffled(java.util.Random(10_005L))
        manyController.beginEraseGesture()
        order.forEach { id -> manyController.eraseStrokes(many.strokes.filter { it.id == id }) }
        manyController.endEraseGesture()

        assertEquals((1..5_000).toList(), (manyHistory.undoStack.single() as HistoryAction.RemoveStrokes).strokes.map { it.id })
        manyController.performUndo()
        assertEquals((1..5_000).toList(), many.strokes.map { it.id })
    }

    /**
     * Panes showing the same note and branch share one history. An undo in another pane during the
     * gesture must restore every stroke the gesture erased so far, not only the first hit.
     */
    @Test
    fun undoInAnotherPaneDuringAGestureRestoresEveryHitSoFar() {
        val otherPane = CanvasHistoryController(
            drawingData = drawing,
            imageObjects = mutableListOf<ImageObjectData>(),
            historyStateProvider = { history },
            currentBranchId = { "main" },
            coordinator = coordinator,
        )
        controller.beginEraseGesture()
        erase(12)
        erase(5)
        erase(8, 2)
        otherPane.performUndo()

        assertEquals((1..20).toSet(), ids())
        assertEquals(listOf(2, 5, 8, 12), drawing.strokes.map { it.id }.takeLast(4))
        controller.endEraseGesture()
        assertEquals(listOf(listOf(2, 5, 8, 12)), history.redoStack.map { (it as HistoryAction.RemoveStrokes).strokes.map(Stroke::id) })
        otherPane.performRedo()
        assertEquals((1..20).toSet() - setOf(2, 5, 8, 12), ids())
    }

    /** A branch switch before the gesture ends leaves its hits in the entry of the branch it began on. */
    @Test
    fun aBranchSwitchDuringAGestureKeepsEveryHitInTheEarlierBranchEntry() {
        var branch = "main"
        val other = CanvasHistoryState().also { coordinator.register("other", it) }
        val switching = CanvasHistoryController(
            drawingData = drawing,
            imageObjects = mutableListOf<ImageObjectData>(),
            historyStateProvider = { if (branch == "main") history else other },
            currentBranchId = { branch },
            coordinator = coordinator,
        )
        fun eraseWith(vararg ids: Int) = switching.eraseStrokes(drawing.strokes.filter { it.id in ids.toSet() })

        switching.beginEraseGesture()
        eraseWith(9)
        eraseWith(3)
        eraseWith(15, 4)
        branch = "other"
        switching.endEraseGesture()
        assertEquals(listOf(3, 4, 9, 15), (history.undoStack.single() as HistoryAction.RemoveStrokes).strokes.map { it.id })
        assertTrue(other.undoStack.isEmpty())

        branch = "main"
        switching.beginEraseGesture()
        eraseWith(1)
        eraseWith(2)
        branch = "other"
        eraseWith(6)
        eraseWith(7)
        switching.endEraseGesture()
        assertEquals(listOf(listOf(3, 4, 9, 15), listOf(1, 2)),
            history.undoStack.map { (it as HistoryAction.RemoveStrokes).strokes.map(Stroke::id) })
        assertEquals(listOf(listOf(6, 7)), other.undoStack.map { (it as HistoryAction.RemoveStrokes).strokes.map(Stroke::id) })
        assertTrue("no gesture stays registered", history.openEraseGestures.isEmpty() && other.openEraseGestures.isEmpty())
    }

    private fun stroke(id: Int): Stroke {
        val bounds = RectF(id * 10f, 10f, id * 10f + 4f, 16f)
        return Stroke(
            id = id,
            brush = Brush(type = ToolType.PEN, color = Color.BLACK, size = 4f),
            inkStroke = ink,
            bounds = bounds,
            points = listOf(StrokePoint(bounds.left, bounds.top, 1f, 0L)),
            pageIndex = 0,
            coordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
            pageId = 1L,
        )
    }

    private fun image() = ImageObjectData(id = 1L, pageIndex = 0, sourcePath = "images/1.png", xOnPage = 0f, yOnPage = 0f,
        width = 10f, height = 10f)

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        return (unsafeField.get(null) as sun.misc.Unsafe).allocateInstance(clazz) as T
    }
}
