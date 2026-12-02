// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.math.compute.*
import com.lavacrafter.plugin.math.CurveBatch
import com.lavacrafter.plugin.math.GraphResult
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class MathFunctionInputsTest {
    private val query = MathGraphQuery("x=y^2", sampleCount = 2)
    private fun result(query: MathGraphQuery = this.query) = GraphResult(query.revision,
        GraphResult.hashInput(query.input, query.defaultVariable), "fixture", GraphResult.READY, "y^2", "y", GraphResult.X_OF_Y,
        query.minAxis, query.maxAxis, query.minValue, query.maxValue, query.domainMin, query.domainMax, 0,
        listOf(CurveBatch.Point(query.minAxis, 100.0, false), CurveBatch.Point(query.maxAxis, 100.0, false)))

    @Test fun semanticDirectionAndDisconnectedSamplesAreAdaptedWithoutHostParsing() {
        val converted = result().toHostFunction(query, "fixture")
        assertEquals(ParsedGraphInput("y^2", "y", GraphOrientation.X_OF_Y), converted.graph)
        assertEquals(100.0, converted.samples.last().value, 0.0)
        assertFalse(converted.samples.last().connected)
        assertEquals(MathFunctionStatus.READY, converted.status)
    }
    @Test fun identityViewportDomainAndCountChangesRejectOldResults() {
        val result = result()
        listOf(query.copy(input = "y^3"), query.copy(defaultVariable = "y"), query.copy(revision = 1),
            query.copy(minAxis = -11.0), query.copy(maxValue = 11.0), query.copy(domainMin = 0.0), query.copy(sampleCount = 3)).forEach {
            assertThrows(IllegalArgumentException::class.java) { result.toHostFunction(it, "fixture") }
        }
        assertThrows(IllegalArgumentException::class.java) { result.toHostFunction(query, "new-engine") }
    }
    @Test fun pendingInvalidAndStaleInputCannotProduceAFunction() {
        val parsed = ParsedGraphInput("y^2", "y", GraphOrientation.X_OF_Y)
        val state = MathFunctionInput(query.input, "x", MathFunctionStatus.READY, parsed)
        assertNull(state.graphFor("x=y^3", "x")); assertNull(state.graphFor(query.input, "y"))
        assertNull(state.copy(status = MathFunctionStatus.PENDING).graphFor(query.input, "x"))
        val request = MathEditorRequest(MathEditorOperation.FUNCTION, MathPoint(0.0, 0.0), expression = query.input,
            preparedGraph = PreparedGraphInput(query.input, "x", parsed))
        assertEquals("y^2", buildMathWidgetsFromRequest(request, emptyList(), solver = PureGeometryOnly).single().geoObjects.filterIsInstance<GeoObject.FunctionGraph>().firstOrNull()!!.expression)
        assertTrue(buildMathWidgetsFromRequest(request.copy(expression = "y=x+1"), emptyList(), solver = PureGeometryOnly).isEmpty())
        assertTrue(buildMathWidgetsFromRequest(request.copy(numericInputsReady = false), emptyList(), solver = PureGeometryOnly).isEmpty())
        // Without the plugin's interpretation there is no host parser to fall back to.
        assertTrue(buildMathWidgetsFromRequest(request.copy(preparedGraph = null), emptyList(), solver = PureGeometryOnly).isEmpty())
    }
    @Test fun existingStyleChangesKeepRawSourceDomainIdentityAndDoublePrecisionOffline() {
        val raw = "\\frac{x^2-1}{x-1}"
        val graph = GeoObject.FunctionGraph("(x^2-1)/(x-1)", rawInput = raw, domainStart = 1.0/3, domainEnd = 16777217.125,
            metadata = MathObjectMetadata(id = "object-id"))
        val widget = MathWidget(id = 71, geoObjects = listOf(graph))
        val draft = MathFunctionSettingsDraft.fromWidget(widget, graph).copy(colorArgb = 123)
        val changed = updateMathFunctionSettings(widget, draft, null)!!
        val after = changed.geoObjects.filterIsInstance<GeoObject.FunctionGraph>().firstOrNull()!!
        assertEquals(raw, after.rawInput); assertEquals(graph.expression, after.expression)
        assertEquals(graph.domainStart!!.toBits(), after.domainStart!!.toBits())
        assertEquals(graph.domainEnd!!.toBits(), after.domainEnd!!.toBits())
        assertEquals(graph.metadata, after.metadata); assertEquals(widget.bounds, changed.bounds)
        assertNull(updateMathFunctionSettings(widget, draft.copy(expressionText = "x^3"), null))
    }
}
