// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.math.compute.MathConstructionSolver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Function constructions computed by the installed math plugin (math2/4 solveGraphs), through the
 * same build and dependency-rebuild path the math page uses for previews and edits.
 */
@RunWith(AndroidJUnit4::class)
class MathConstructionSolveDeviceTest {
    private val solver = MathConstructionSolver(com.lavacrafter.notes.math.compute.MathInputClient(
        InstrumentationRegistry.getInstrumentation().targetContext))

    private fun function(id: Long, raw: String) = MathWidget(id = id,
        geoObjects = listOf(GeoObject.FunctionGraph(raw.substringAfter("="), rawInput = raw)))

    private fun build(request: MathEditorRequest, widgets: List<MathWidget>) = runBlocking {
        solver.build { buildMathWidgetsFromRequest(request, widgets, solver = it) }
    }

    @Test fun zeroExtremumAndIntersectionPreviewsComeFromThePlugin() {
        val parabola = function(1L, "y=x^2-2")
        val zero = build(MathEditorRequest(MathEditorOperation.ZERO, MathPoint(0.0, 0.0), guess = MathPoint(1.5, 0.0),
            selectedWidgetIds = listOf(1L)), listOf(parabola)).single().firstPointDocumentMathPointOrNull()!!
        assertEquals(sqrt(2.0), zero.x, 1e-5)
        // The point is (root, f(root)) with the root bisected to 1e-6, as with the former host solver.
        assertEquals(0.0, zero.y, 1e-5)
        val minimum = build(MathEditorRequest(MathEditorOperation.EXTREMUM_MIN, MathPoint(0.0, 0.0), guess = MathPoint(0.1, -2.0),
            selectedWidgetIds = listOf(1L)), listOf(parabola)).single().firstPointDocumentMathPointOrNull()!!
        assertEquals(0.0, minimum.x, 0.05)
        assertEquals(-2.0, minimum.y, 1e-3)
        val line = MathWidget(id = 2L, geoObjects = listOf(GeoObject.LineSegment(-5.0, -5.0, 5.0, 5.0, representation = LineRepresentation.LINE)))
        val crossing = build(MathEditorRequest(MathEditorOperation.INTERSECTION, MathPoint(0.0, 0.0), guess = MathPoint(2.0, 2.0),
            searchRadius = 5.0), listOf(parabola, line)).single().firstPointDocumentMathPointOrNull()!!
        // x^2 - 2 = x at x = 2.
        assertEquals(2.0, crossing.x, 1e-5)
        assertEquals(2.0, crossing.y, 1e-5)
        // An unsupported function produces no point instead of a guessed one.
        assertTrue(build(MathEditorRequest(MathEditorOperation.ZERO, MathPoint(0.0, 0.0), guess = MathPoint(1.0, 0.0),
            selectedWidgetIds = listOf(3L)), listOf(function(3L, "y=unknown(x)"))).isEmpty())
    }

    @Test fun dependentZeroFollowsItsFunctionOnceThePluginAnswers() {
        val widgets = mutableListOf(function(1L, "y=x-1"))
        widgets += build(MathEditorRequest(MathEditorOperation.ZERO, MathPoint(0.0, 0.0), guess = MathPoint(1.0, 0.0),
            selectedWidgetIds = listOf(1L)), widgets).single().copy(id = 2L)
        assertEquals(1.0, widgets[1].firstPointDocumentMathPointOrNull()!!.x, 1e-6)

        widgets[0] = function(1L, "y=x-3")
        // Exactly what the math page does: rebuild, resolve what is pending, rebuild again.
        val first = rebuildMathWorkspaceDependentWidgets(widgets, setOf(1L), solver.cache)
        assertTrue(first.pending.isNotEmpty())
        assertEquals("the dependent keeps its previous position while pending", 1.0, widgets[1].firstPointDocumentMathPointOrNull()!!.x, 1e-6)
        val transient = runBlocking { solver.resolve(first.pending) }
        assertTrue(transient.isEmpty())
        val second = rebuildMathWorkspaceDependentWidgets(widgets, setOf(1L), solver.cache, transient)
        assertTrue(second.rebuilt && second.pending.isEmpty())
        assertEquals(2L, widgets[1].id)
        assertTrue(abs(widgets[1].firstPointDocumentMathPointOrNull()!!.x - 3.0) < 1e-6)
    }
}
