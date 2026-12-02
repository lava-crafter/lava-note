// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import com.lavacrafter.notes.data.math.*
import com.lavacrafter.notes.data.toMathWidget
import com.lavacrafter.notes.data.toSnapshot
import com.lavacrafter.notes.math.compute.MathNumericInputs
import java.math.BigInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R2-4: exact values follow constraints and dependency chains through settings edits, drags and
 * rebuilds, and an edited or dragged value never keeps an exact value it no longer has.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MathConstraintExactTest {
    /** Exact rational arithmetic standing in for the plugin, for midpoints and projections. */
    private class Q(n: BigInteger, d: BigInteger) {
        val n: BigInteger; val d: BigInteger
        init { val g = n.gcd(d).let { if (d.signum() < 0) it.negate() else it }; this.n = n / g; this.d = d / g }
        operator fun plus(o: Q) = Q(n * o.d + o.n * d, d * o.d)
        operator fun minus(o: Q) = Q(n * o.d - o.n * d, d * o.d)
        operator fun times(o: Q) = Q(n * o.n, d * o.d)
        operator fun div(o: Q) = Q(n * o.d, d * o.n)
        fun node() = if (d == BigInteger.ONE) MathValueNode(MathValueKind.INTEGER, n.toString()) else MathValueNode(MathValueKind.RATIONAL, n.toString(), d.toString())
        fun double() = n.toDouble() / d.toDouble()
    }
    private fun q(node: MathValueNode): Q? = when (node.kind) {
        MathValueKind.INTEGER -> Q(BigInteger(node.text), BigInteger.ONE)
        MathValueKind.RATIONAL -> Q(BigInteger(node.text), BigInteger(node.denominator))
        else -> null
    }
    private fun exact(value: Q) = MathCalculation(1, "a".repeat(64), "engine", MathCalculationStatus.EXACT, value.node(), value.double().toString(), 53)

    /** Like the plugin: exact for exact operands, otherwise Ready with approximate values. */
    private inner class FakePlugin : MathExactSolver {
        val asked = mutableListOf<MathExactItem>()
        override fun solve(item: MathExactItem): MathExactOutcome {
            asked += item
            val v = item.operands.map { operand -> (operand as? MathExactOperand.Exact)?.value?.let(::q) ?: return approximate(item) }
            val two = Q(BigInteger.TWO, BigInteger.ONE)
            val point = when (item.kind) {
                MathExactKind.MIDPOINT -> listOf((v[0] + v[2]) / two, (v[1] + v[3]) / two)
                MathExactKind.PROJECT -> {
                    val dx = v[4] - v[2]; val dy = v[5] - v[3]
                    val t = ((v[0] - v[2]) * dx + (v[1] - v[3]) * dy) / (dx * dx + dy * dy)
                    listOf(v[2] + t * dx, v[3] + t * dy)
                }
                else -> return MathExactOutcome(MathSolveStatus.UNSUPPORTED)
            }
            return MathExactOutcome(MathSolveStatus.READY, listOf(point.map(::exact)))
        }
    }

    private fun approximate(item: MathExactItem): MathExactOutcome {
        val v = item.operands.map { operand -> when (operand) {
            is MathExactOperand.Approximate -> operand.value
            is MathExactOperand.Exact -> q(operand.value)?.double() ?: return MathExactOutcome(MathSolveStatus.UNSUPPORTED)
            is MathExactOperand.Raw -> return MathExactOutcome(MathSolveStatus.UNSUPPORTED)
        } }
        val point = when (item.kind) {
            MathExactKind.MIDPOINT -> listOf((v[0] + v[2]) / 2, (v[1] + v[3]) / 2)
            MathExactKind.PROJECT -> projectPointToLine(MathPoint(v[0], v[1]), MathLine(MathPoint(v[2], v[3]), MathPoint(v[4], v[5]))).let { listOf(it.x, it.y) }
            else -> return MathExactOutcome(MathSolveStatus.UNSUPPORTED)
        }
        return MathExactOutcome(MathSolveStatus.READY, listOf(point.map { value ->
            MathCalculation(1, "a".repeat(64), "engine", MathCalculationStatus.APPROXIMATE, MathValueNode(MathValueKind.DECIMAL, value.toString()), value.toString(), 53)
        }))
    }

    private val values = mapOf("0" to Q(BigInteger.ZERO, BigInteger.ONE), "1" to Q(BigInteger.ONE, BigInteger.ONE),
        "3" to Q(BigInteger.valueOf(3), BigInteger.ONE), "1/2" to Q(BigInteger.ONE, BigInteger.TWO),
        "1/3" to Q(BigInteger.ONE, BigInteger.valueOf(3)), "-3" to Q(BigInteger.valueOf(-3), BigInteger.ONE),
        "-2" to Q(BigInteger.valueOf(-2), BigInteger.ONE))
    private fun calc(raw: String) = values.getValue(raw).let { MathCalculation(1, MathCalculation.hash(raw), "engine",
        MathCalculationStatus.EXACT, it.node(), it.double().toString(), 53) }
    private fun typed(raw: String) = MathScalarInput(raw, values.getValue(raw).double(), calc(raw).json().toString())
    private val numbers = MathNumericInputs(values.keys, values.keys.associateWith(::calc), ready = true)

    private fun point(id: Long, x: String, y: String, widgets: List<MathWidget> = emptyList(), constraint: Long? = null) =
        buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0),
            point = MathPoint(values.getValue(x).double(), values.getValue(y).double()),
            pointConstraintWidgetId = constraint, pointConstraintLineIndex = constraint?.let { 0 },
            scalarInputs = mapOf("pointX" to typed(x), "pointY" to typed(y))), widgets, solver = PureGeometryOnly).single().copy(id = id)
    /**
     * Review: a rotated (or mirrored) copy kept its source object's identity, and the page then could not be
     * saved. As on the page: the point is saved and read back (with its stored identity) before it is rotated.
     */
    @Test fun aRotatedCopyIsANewObjectAndThePageSaves() {
        val root = java.nio.file.Files.createTempDirectory("rotated-copy-").toFile()
        try {
            val store = com.lavacrafter.notes.data.MathSourceSnapshotStore(kotlinx.serialization.protobuf.ProtoBuf)
            val file = java.io.File(root, "math_snapshot.bin")
            store.write(file, com.lavacrafter.notes.data.MathSnapshot(widgets = listOf(point(1, "1", "3").toSnapshot())))
            val source = store.read(file)!!.widgets.single().toMathWidget()
            val rotated = buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.ROTATE, MathPoint(0.0, 0.0), angle = 90.0,
                selectedWidgetIds = listOf(1L)), listOf(source), solver = PureGeometryOnly).single().copy(id = 2)
            val sourceObject = source.geoObjects.single().metadata!!
            val copyObject = rotated.geoObjects.single().metadata!!
            assertNotEquals(sourceObject.id, copyObject.id)
            assertTrue(copyObject.derivedValues.isEmpty())
            store.write(file, com.lavacrafter.notes.data.MathSnapshot(widgets = listOf(source, rotated).map { it.toSnapshot() }))
            val saved = store.read(file)!!.widgets.associate { it.id to it.toMathWidget().geoObjects.single().metadata!!.id }
            assertEquals(sourceObject.id, saved[1L])
            assertNotEquals(sourceObject.id, saved[2L])
        } finally { root.deleteRecursively() }
    }

    private fun midpoint(id: Long, of: List<Long>, guess: MathPoint, widgets: List<MathWidget>) =
        buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.MIDPOINT, MathPoint(0.0, 0.0), guess = guess,
            selectedWidgetIds = of), widgets, solver = PureGeometryOnly).single().copy(id = id)
    private fun enrich(widgets: List<MathWidget>, plugin: MathExactSolver): MutableList<MathWidget> {
        var current = widgets
        repeat(4) { current = exactGeometryPass(current, plugin) }
        return current.toMutableList()
    }
    private fun MathWidget.shown(key: String) = geoObjects.single().fieldLabelText(key, geoObjects.single().exactFieldValue(key)!!, 4)
    private fun MathWidget.edit(x: String? = null, y: String? = null): MathWidget {
        val draft = MathPointSettingsDraft.fromWidget(this, geoObjects.single() as GeoObject.Point)
        return applyPointSettingsDraft(draft.copy(xText = x ?: draft.xText, yText = y ?: draft.yText), numbers)!!
    }
    private fun MutableList<MathWidget>.byId(id: Long) = first { it.id == id }

    @Test fun midpointChainFollowsSettingsEdits() {
        val a = point(1, "1/3", "0"); val b = point(2, "1", "0")
        val m = midpoint(3, listOf(1, 2), MathPoint(0.6, 0.0), listOf(a, b))
        val n = midpoint(4, listOf(3, 2), MathPoint(0.8, 0.0), listOf(a, b, m))
        val plugin = FakePlugin()
        var widgets = enrich(listOf(a, b, m, n), plugin)
        assertEquals("2/3", widgets.byId(3).shown("x"))
        assertEquals("5/6", widgets.byId(4).shown("x"))

        // A is edited to 1/2 in its settings: the whole chain is rebuilt and becomes 3/4 and 7/8.
        widgets[0] = widgets[0].applyPointSettingsDraft(MathPointSettingsDraft.fromWidget(widgets[0], widgets[0].geoObjects.single() as GeoObject.Point)
            .copy(xText = "1/2"), numbers)!!
        rebuildMathWorkspaceDependentWidgets(widgets, setOf(1L), MathSolveCache())
        widgets = enrich(widgets, plugin)
        assertEquals("1/2", widgets.byId(1).shown("x"))
        assertEquals("3/4", widgets.byId(3).shown("x"))
        assertEquals("7/8", widgets.byId(4).shown("x"))

    }

    @Test fun pointOnALineIsProjectedFromItsTypedGuessAndFollowsItsRebuiltLineExactly() {
        // On the math page geometry is not dragged; a line moves when its defining points are edited.
        val e = point(1, "-3", "-2"); val f = point(2, "3", "-2")
        val line = buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.LINE, MathPoint(0.0, 0.0),
            selectedWidgetIds = listOf(1L, 2L)), listOf(e, f), solver = PureGeometryOnly).single().copy(id = 3)
        val p = point(4, "1/3", "1", listOf(e, f, line), constraint = 3)
        val plugin = FakePlugin()
        var widgets = enrich(listOf(e, f, line, p), plugin)
        assertEquals("1/3", widgets.byId(4).shown("x"))
        assertEquals("-2", widgets.byId(4).shown("y"))

        // Settings: typed coordinates are the guess and are projected; the point never leaves its line.
        val settings = MathPointSettingsDraft.fromWidget(widgets[3], widgets[3].geoObjects.single() as GeoObject.Point)
        assertEquals("1/3", settings.xText); assertEquals("1", settings.yText)
        widgets[3] = widgets[3].edit(x = "1/2", y = "3")
        val edited = widgets[3].geoObjects.single() as GeoObject.Point
        assertEquals(0.5, edited.x, 0.0); assertEquals(-2.0, edited.y, 0.0)
        assertEquals(3.0, widgets[3].dependency!!.pointY!!, 0.0)
        widgets = enrich(widgets, plugin)
        assertEquals("1/2", widgets.byId(4).shown("x"))
        // Changing only y keeps x's typed guess, so the projection stays exact.
        widgets[3] = widgets[3].edit(y = "1")
        assertEquals("1/2", widgets[3].dependency!!.scalarInputs.getValue("pointX").raw)
        widgets = enrich(widgets, plugin)
        assertEquals("1/2", widgets.byId(4).shown("x"))
        widgets[3] = widgets[3].edit(y = "3")

        // F is edited: L is rebuilt through (-3,-2) and (3,1), and P is projected from its guess
        // (1/2, 3) onto it, exactly: (9/5, 2/5).
        widgets[1] = widgets[1].edit(y = "1")
        rebuildMathWorkspaceDependentWidgets(widgets, setOf(2L), MathSolveCache())
        widgets = enrich(widgets, plugin)
        val rebuilt = widgets.byId(4).geoObjects.single() as GeoObject.Point
        assertEquals(MathLine(MathPoint(-3.0, -2.0), MathPoint(3.0, 1.0)), rebuilt.constraintLineOrNull())
        assertEquals("9/5", widgets.byId(4).shown("x"))
        assertEquals("2/5", widgets.byId(4).shown("y"))
    }

    @Test fun aTypedValueIsNoSourceOnceItsObjectNoLongerHasIt() {
        val a = point(1, "1/3", "0")
        assertEquals(MathExactOperand.Exact(values.getValue("1/3").node()), MathExactIndex(listOf(a)).operand(1.0 / 3))
        // Any geometry change that leaves the typed input behind (a future drag, a direct edit).
        val moved = a.copy(geoObjects = a.geoObjects.map { (it as GeoObject.Point).copy(x = 0.6) })
        assertEquals(MathExactOperand.Approximate(1.0 / 3), MathExactIndex(listOf(moved)).operand(1.0 / 3))
        assertEquals("0.6", moved.shown("x"))
    }

    @Test fun anApproximateAnswerFromEarlierInAChainIsReplacedOnceTheOperandsAreExact() {
        // M depends on P, which only becomes exact after its projection is computed: the first
        // round answers M approximately, and that answer must not block the exact one.
        val line = buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.LINE, MathPoint(0.0, 0.0),
            lineStart = MathPoint(-3.0, -2.0), lineEnd = MathPoint(3.0, -2.0),
            scalarInputs = mapOf("lineStartX" to typed("-3"), "lineStartY" to typed("-2"), "lineEndX" to typed("3"), "lineEndY" to typed("-2"))),
            emptyList(), solver = PureGeometryOnly).single().copy(id = 1)
        val p = point(2, "1/3", "1", listOf(line), constraint = 1)
        val a = point(3, "1/2", "1")
        val m = midpoint(4, listOf(3, 2), MathPoint(0.4, 0.0), listOf(line, p, a))
        val first = exactGeometryPass(listOf(line, p, a, m), FakePlugin())
        assertEquals(MathCalculationStatus.APPROXIMATE, first[3].geoObjects.single().exactValue("x")!!.status)
        val widgets = enrich(first, FakePlugin())
        assertEquals("1/3", widgets.byId(2).shown("x"))
        assertEquals("5/12", widgets.byId(4).shown("x"))
        assertEquals("-1/2", widgets.byId(4).shown("y"))
    }

    @Test fun cancelledAndOverwrittenEditsNeverReceiveAnOlderAnswer() {
        val a = point(1, "1/3", "0"); val b = point(2, "1", "0")
        val m = midpoint(3, listOf(1, 2), MathPoint(0.6, 0.0), listOf(a, b))
        val committed = mutableListOf(a, b, m)
        // Values computed for a state the user has since edited again (fast edits) are not merged.
        val computedForOld = enrich(committed, FakePlugin())
        committed[0] = committed[0].applyPointSettingsDraft(MathPointSettingsDraft.fromWidget(committed[0], committed[0].geoObjects.single() as GeoObject.Point)
            .copy(xText = "1/2"), numbers)!!
        rebuildMathWorkspaceDependentWidgets(committed, setOf(1L), MathSolveCache())
        val merged = mergeExactValues(committed, computedForOld)
        assertFalse(merged.containsKey(0)); assertFalse(merged.containsKey(2))
        assertNull(committed.byId(3).geoObjects.single().exactValue("x"))
        // A timed-out or unreachable plugin leaves values approximate rather than wrong.
        val failed = enrich(committed, MathExactSolver { MathExactOutcome(MathSolveStatus.TIMEOUT) })
        assertNull(failed.byId(3).geoObjects.single().exactValue("x"))
        assertEquals("0.75", failed.byId(3).shown("x"))
    }
}
