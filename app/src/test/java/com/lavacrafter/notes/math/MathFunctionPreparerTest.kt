// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.RectF
import com.lavacrafter.notes.math.compute.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class MathFunctionPreparerTest {
    private fun graph(id: String = "object") = GeoObject.FunctionGraph("x", rawInput = "y=x",
        metadata = MathObjectMetadata(id, sourceId = "source"))
    private fun widget(graph: GeoObject.FunctionGraph = graph()) = MathWidget(id = 21,
        bounds = RectF(0f, 0f, 100f, 100f), contentViewport = RectF(-2f, -2f, 2f, 2f), geoObjects = listOf(graph))
    private fun result(q: MathGraphQuery, engine: String = "fixture") = MathFunctionResult(q, engine, MathFunctionStatus.READY,
        ParsedGraphInput("x", "x", GraphOrientation.Y_OF_X), List(q.sampleCount) { i ->
            val axis = q.minAxis + (q.maxAxis - q.minAxis) * i / (q.sampleCount - 1)
            MathFunctionSample(axis, axis, i > 0)
        })

    @Test fun sharedEmbedsReuseComputationButKeepTheirObjectIdentity() = runBlocking {
        val calls = mutableListOf<MathGraphQuery>()
        val preparer = MathFunctionPreparer { q -> calls += q; result(q) }
        val first = widget()
        val second = widget(graph("independent-copy")).copy(id = 22)
        val prepared = preparer.prepare(listOf(first, second))
        assertEquals(1, calls.size); assertEquals(2, prepared.functionCount)
        assertEquals("fixture", prepared.engine)
        assertSame(prepared.geometryFor(first, first.geoObjects.single() as GeoObject.FunctionGraph),
            prepared.geometryFor(second, second.geoObjects.single() as GeoObject.FunctionGraph))
    }
    @Test fun inputDomainViewportDensityAndIdentityChangesCannotReadAnOldGeometry() = runBlocking {
        val graph = graph(); val widget = widget(graph)
        val prepared = MathFunctionPreparer { result(it) }.prepare(listOf(widget))
        assertNotNull(prepared.geometryFor(widget, graph.copy(color = 123)))
        listOf(graph.copy(rawInput = "y=x+1"), graph.copy(domainStart = 0.0), graph.copy(sampleSpacingPx = 1f),
            graph.copy(variableName = "y"), graph.copy(metadata = graph.metadata!!.copy(id = "new-object"))).forEach {
            assertNull(prepared.geometryFor(widget, it))
        }
        assertNull(prepared.geometryFor(widget.copy(contentViewport = RectF(-3f, -2f, 2f, 2f)), graph))
        assertNull(prepared.geometryFor(widget.copy(bounds = RectF(0f, 0f, 200f, 200f)), graph))
    }
    @Test fun mismatchedDirectionMissingSamplesAndCrossBatchEngineChangesRejectTheWholeSnapshot() = runBlocking {
        val widget = widget()
        val badDirection = MathFunctionPreparer { result(it).copy(graph = ParsedGraphInput("y", "y", GraphOrientation.X_OF_Y)) }
        try { badDirection.prepare(listOf(widget)); fail("Wrong direction") } catch (_: IllegalArgumentException) { }
        try { MathFunctionPreparer { result(it).copy(samples = emptyList()) }.prepare(listOf(widget)); fail("Partial output") }
        catch (_: IllegalArgumentException) { }
        var count = 0
        val changing = MathFunctionPreparer { result(it, "engine-${count++}") }
        val other = widget(graph().copy(rawInput = "y=x+1"))
        try { changing.prepare(listOf(widget, other)); fail("Mixed engine") } catch (_: IllegalArgumentException) { }
    }
    @Test fun canceledPreparationDoesNotPublishAndThePreparerCanBeReused() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        var block = true
        val preparer = MathFunctionPreparer { q ->
            if (block) { entered.complete(Unit); awaitCancellation() }
            result(q)
        }
        var published: MathPreparedFunctions? = null
        val job = launch { published = preparer.prepare(listOf(widget())) }
        withTimeout(5000) { entered.await() }; job.cancelAndJoin()
        assertNull(published)
        block = false
        assertEquals(1, preparer.prepare(listOf(widget())).functionCount)
    }
    @Test fun queriesRetainOriginalInputCanonicalDomainAndVerticalAxisWithoutHostEvaluation() {
        val graph = GeoObject.FunctionGraph("y^(1/3)", variableName = "y", orientation = GraphOrientation.X_OF_Y,
            rawInput = "x=\\sqrt[3]{y}", domainStart = 1.0, domainEnd = -1.0)
        val query = widget(graph).functionQuery(graph, 9)
        assertEquals("x=\\sqrt[3]{y}", query.input); assertEquals(9L, query.revision)
        assertEquals(-1.0, query.domainMin, 0.0); assertEquals(1.0, query.domainMax, 0.0)
        assertEquals("x=y^(1/3)", widget(graph).functionQuery(graph.copy(rawInput = null), 10).input)
    }
}
