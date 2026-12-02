// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import com.lavacrafter.notes.data.MathSnapshot
import com.lavacrafter.notes.data.MathSourceSnapshotStore
import com.lavacrafter.notes.data.toMathWidget
import com.lavacrafter.notes.data.toSnapshot
import java.nio.file.Files
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * P7-C1: a construction without a result is kept as undefined instead of deleted, its dependents
 * follow, and it comes back (same widget) when its sources allow it again. Deleted sources, cycles
 * in stored data and timeouts have their own states; undefined widgets are saved, not drawn, not hit
 * and never used as a source.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalSerializationApi::class)
class MathUndefinedDependencyTest {
    private fun point(id: Long, x: Double, y: Double) = buildMathWidgetsFromRequest(
        MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0), point = MathPoint(x, y)), emptyList(), solver = PureGeometryOnly)
        .single().copy(id = id)

    /** E(-3, 0) and F(3, y) define L; C is the circle of radius 2 at the origin; X = L ∩ C near (2, 0); M = midpoint(X, E). */
    private fun page(fy: Double = 0.0): MutableList<MathWidget> {
        val e = point(1, -3.0, 0.0); val f = point(2, 3.0, fy)
        val line = buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.LINE, MathPoint(0.0, 0.0),
            lineMode = MathLineDefinitionMode.LINE, selectedWidgetIds = listOf(1L, 2L)), listOf(e, f), solver = PureGeometryOnly).single().copy(id = 3)
        val circle = buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.CIRCLE, MathPoint(0.0, 0.0),
            circleCenter = MathPoint(0.0, 0.0), circleRadius = 2.0), emptyList(), solver = PureGeometryOnly).single().copy(id = 4)
        val x = buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.INTERSECTION, MathPoint(0.0, 0.0),
            guess = MathPoint(2.0, 0.0), selectedWidgetIds = listOf(3L, 4L)), listOf(e, f, line, circle), solver = PureGeometryOnly).single().copy(id = 5)
        val m = buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.MIDPOINT, MathPoint(0.0, 0.0),
            guess = MathPoint(-.5, 0.0), selectedWidgetIds = listOf(5L, 1L)), listOf(e, f, line, circle, x), solver = PureGeometryOnly).single().copy(id = 6)
        return mutableListOf(e, f, line, circle, x, m)
    }
    private fun MutableList<MathWidget>.byId(id: Long) = first { it.id == id }
    private fun MutableList<MathWidget>.moveF(y: Double) { this[indexOfFirst { it.id == 2L }] = point(2, 3.0, y) }
    private fun MutableList<MathWidget>.rebuild(vararg changed: Long) = rebuildMathWorkspaceDependentWidgets(this, changed.toSet(), MathSolveCache())
    private fun MathWidget.point() = geoObjects.single() as GeoObject.Point

    @Test fun aLostIntersectionIsKeptUndefinedWithItsDependentsAndComesBack() {
        val widgets = page()
        assertEquals(2.0, widgets.byId(5).point().x, 1e-9)
        assertEquals(-.5, widgets.byId(6).point().x, 1e-9)

        // F moves up: L (through (-3, 0) and (3, 6)) misses the circle.
        widgets.moveF(6.0)
        widgets.rebuild(2)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), widgets.map { it.id })
        assertEquals(MathUndefinedReason.NO_RESULT, widgets.byId(5).undefinedReason)
        assertEquals(MathUndefinedReason.SOURCE_UNDEFINED, widgets.byId(6).undefinedReason)
        assertTrue(widgets.byId(3).isDefined)
        // The last geometry is kept, but nothing shows or uses it.
        assertEquals(2.0, widgets.byId(5).point().x, 1e-9)
        assertNull(widgets.byId(5).hitTestGeometry(widgets.byId(5).contentToDocument(Offset(2f, 0f)), 4f))
        assertFalse(widgets.byId(5).hitTestPointObject(widgets.byId(5).contentToDocument(Offset(2f, 0f)), 4f))
        assertEquals(listOf(5L, 6L), widgets.unresolvedMathWidgets().map { it.id })

        // F moves back: the same widgets are defined again, at the crossing and midpoint.
        widgets.moveF(0.0)
        widgets.rebuild(2)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), widgets.map { it.id })
        assertTrue(widgets.all { it.isDefined && !it.outdated })
        assertEquals(2.0, widgets.byId(5).point().x, 1e-9)
        assertEquals(-.5, widgets.byId(6).point().x, 1e-9)
    }

    @Test fun aTapPicksTheNearestPointNotTheTopmost() {
        val widgets = page()
        // The touch radius covers F (3, 0) and X (2, 0, on top); the tap is on F.
        val router = MathTouchRouter(widgetsProvider = { widgets }, updateWidget = { _, _ -> }, screenToDocument = { x, y -> Offset(x, y) },
            hitRadiusPx = 1.2f)
        val f = widgets.byId(2)
        assertEquals(MathWidgetPickTarget.Widget(2L), router.pickTargetAt(f.contentToDocument(Offset(2.95f, 0f))))
        assertEquals(MathWidgetPickTarget.Widget(5L), router.pickTargetAt(f.contentToDocument(Offset(2.1f, 0f))))
    }

    @Test fun aDeletedSourceLeavesItsDependentsUndefinedNotDeleted() {
        val widgets = page()
        widgets.removeAll { it.id == 1L }  // E: L loses a defining point; M loses one too.
        widgets.rebuild(1)
        assertEquals(listOf(2L, 3L, 4L, 5L, 6L), widgets.map { it.id })
        assertEquals(MathUndefinedReason.SOURCE_MISSING, widgets.byId(3).undefinedReason)
        assertEquals(MathUndefinedReason.SOURCE_UNDEFINED, widgets.byId(5).undefinedReason)
        assertEquals(MathUndefinedReason.SOURCE_MISSING, widgets.byId(6).undefinedReason)
        // A new construction cannot use an undefined widget.
        assertTrue(buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.INTERSECTION, MathPoint(0.0, 0.0),
            guess = MathPoint(2.0, 0.0), selectedWidgetIds = listOf(3L, 4L)), widgets, solver = PureGeometryOnly).isEmpty())
    }

    @Test fun storedCyclesAreMarkedAndNeverRebuilt() {
        val widgets = page()
        // As only stored data can have it: X lists M (its own dependent) as a source.
        val x = widgets.byId(5)
        widgets[widgets.indexOf(x)] = x.copy(dependency = x.dependency!!.copy(sourceWidgetIds = x.dependency!!.sourceWidgetIds + 6L))
        widgets.rebuild(2)
        assertEquals(MathUndefinedReason.CYCLE, widgets.byId(5).undefinedReason)
        assertEquals(MathUndefinedReason.CYCLE, widgets.byId(6).undefinedReason)
        assertTrue(widgets.byId(3).isDefined)
        // A self-loop is a cycle too.
        val line = widgets.byId(3)
        widgets[widgets.indexOf(line)] = line.copy(dependency = line.dependency!!.copy(sourceWidgetIds = listOf(1L, 3L)))
        assertTrue(markMathDependencyCycles(widgets))
        assertEquals(MathUndefinedReason.CYCLE, widgets.byId(3).undefinedReason)
        assertFalse(markMathDependencyCycles(widgets))
    }

    @Test fun aTimedOutRebuildKeepsTheLastResultMarkedOutdated() {
        // A function zero: the solver only timed out.
        val graph = createMathFunctionWidget(input = "y=x-1", preparedInput = ParsedGraphInput("x-1", "x", GraphOrientation.Y_OF_X)).copy(id = 10)
        val solved = object : MathGraphSolver {
            override fun solve(problem: MathSolveProblem) = MathSolveOutcome(MathSolveStatus.READY, GraphOrientation.Y_OF_X, listOf(MathPoint(1.0, 0.0)))
        }
        val zero = buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.ZERO, MathPoint(0.0, 0.0), guess = MathPoint(1.0, 0.0),
            selectedWidgetIds = listOf(10L)), listOf(graph), solver = solved).single().copy(id = 11)
        val widgets = mutableListOf(graph, zero)
        val problems = mutableListOf<MathSolveProblem>()
        buildMathWidgetsFromDependency(zero.dependency!!, widgets, solver = { problems += it; null })
        val timeout = problems.associateWith { MathSolveOutcome(MathSolveStatus.TIMEOUT) }
        rebuildMathWorkspaceDependentWidgets(widgets, setOf(10L), MathSolveCache(), timeout)
        assertTrue(widgets.byId(11).isDefined)
        assertTrue(widgets.byId(11).outdated)
        assertEquals(listOf(11L), widgets.unresolvedMathWidgets().map { it.id })
    }

    @Test fun undefinedStateIsSavedAsVersion10AndNotDrawn() {
        val widgets = page()
        widgets.moveF(6.0)
        widgets.rebuild(2)
        val root = Files.createTempDirectory("math-undefined-").toFile()
        try {
            val file = java.io.File(root, "math_snapshot.bin")
            val store = MathSourceSnapshotStore(ProtoBuf)
            store.write(file, MathSnapshot(widgets = widgets.map { it.copy(storageRole = MathWidgetStorageRole.WORKSPACE, workspaceId = 1, workspacePageId = 1).toSnapshot() }))
            val read = store.read(file)!!
            assertEquals(10, read.version)
            assertEquals(listOf(null, null, null, null, MathUndefinedReason.NO_RESULT, MathUndefinedReason.SOURCE_UNDEFINED),
                read.widgets.map { it.toMathWidget().undefinedReason })
        } finally { root.deleteRecursively() }
        // The renderer draws nothing for it.
        val bitmap = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(android.graphics.Color.WHITE)
            val x = widgets.byId(5).copy(bounds = RectF(0f, 0f, 64f, 64f), contentViewport = RectF(0f, -2f, 4f, 2f))
            MathWidgetRenderer().draw(android.graphics.Canvas(bitmap), x, RectF(0f, 0f, 64f, 64f), 1f)
            assertTrue((0 until 64).all { i -> (0 until 64).all { j -> bitmap.getPixel(i, j) == android.graphics.Color.WHITE } })
        } finally { bitmap.recycle() }
    }
}
