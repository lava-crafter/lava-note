// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lavacrafter.notes.data.math.MathCalculationStatus
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** C4-1: the words drawn on math content and the default names of constructions follow the app language. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MathLocalizedTextTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun point(id: Long, x: Double, y: Double) = buildMathWidgetsFromRequest(
        MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0), point = MathPoint(x, y)), emptyList(),
        solver = PureGeometryOnly).single().copy(id = id)

    private fun midpoint(widgets: List<MathWidget>, labels: MathConstructionLabels) = buildMathWidgetsFromRequest(
        MathEditorRequest(MathEditorOperation.MIDPOINT, MathPoint(0.0, 0.0), guess = MathPoint(1.0, 0.0),
            selectedWidgetIds = listOf(1L, 2L)), widgets, solver = PureGeometryOnly, labels = labels).single().copy(id = 3)

    @Test fun renderTextAndDefaultNamesAreEnglishByDefault() {
        val text = MathRenderText.of(context)
        assertEquals("Exact", text.status(MathCalculationStatus.EXACT))
        assertEquals("Old result · Exact", text.staleResult(text.status(MathCalculationStatus.EXACT)))
        assertEquals("Approx. ≈ 0.5", text.approximation("0.5"))
        assertEquals("Math source missing", text.sourceMissing)
        val a = point(1, 0.0, 0.0); val b = point(2, 2.0, 0.0)
        assertEquals("Midpoint", midpoint(listOf(a, b), MathConstructionLabels.of(context)).label)
    }

    @Test @Config(qualifiers = "b+zh+Hans") fun renderTextAndDefaultNamesAreChineseInChinese() {
        val text = MathRenderText.of(context)
        assertEquals("精确", text.status(MathCalculationStatus.EXACT))
        assertEquals("旧结果 · 近似", text.staleResult(text.status(MathCalculationStatus.APPROXIMATE)))
        assertEquals("计算待就绪", text.pending)
        val a = point(1, 0.0, 0.0); val b = point(2, 2.0, 0.0)
        assertEquals("中点", midpoint(listOf(a, b), MathConstructionLabels.of(context)).label)
    }

    @Test fun aRebuildKeepsTheStoredNameOfTheConstruction() {
        val a = point(1, 0.0, 0.0); val b = point(2, 2.0, 0.0)
        // Created in Chinese, then renamed; the default of the rebuilding language must not replace either.
        val chinese = MathConstructionLabels.Fallback.copy(midpoint = "中点")
        listOf("中点", "M").forEach { stored ->
            val widgets = mutableListOf(a, b, midpoint(listOf(a, b), chinese).copy(label = stored))
            widgets[0] = point(1, 4.0, 2.0)
            assertEquals(true, rebuildDependentMathWidgets(widgets, setOf(1L), MathSolveCache()).rebuilt)
            assertEquals(3L, widgets[2].id)
            assertEquals(stored, widgets[2].label)
            assertEquals(MathPoint(3.0, 1.0), widgets[2].firstPointDocumentMathPointOrNull())
        }
    }
}
