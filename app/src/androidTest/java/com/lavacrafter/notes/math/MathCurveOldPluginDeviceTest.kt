// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.math.compute.MathFunctionPreparer
import com.lavacrafter.notes.math.compute.MathFunctionStatus
import com.lavacrafter.notes.math.compute.MathInputClient
import com.lavacrafter.notes.math.compute.readMathFunctionInput
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Curves, run with a plugin that has no curves (math2/6, installed by the runner): a saved curve keeps
 * its text and is not drawn, functions beside it still are, and the function field says a newer
 * plugin is needed instead of rejecting the text.
 */
@RunWith(AndroidJUnit4::class)
class MathCurveOldPluginDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun curvesWaitForANewerPluginWhileFunctionsStillDraw() = runBlocking<Unit> {
        val curve = GeoObject.Curve("x^2+y^2=4", MathCurveKind.IMPLICIT)
        fun widget(id: Long, shape: GeoObject) = MathWidget(id = id, bounds = RectF(0f, 0f, 200f, 200f),
            contentViewport = RectF(-4f, -4f, 4f, 4f), geoObjects = listOf(shape))
        val curveWidget = widget(1, curve)
        val functionWidget = widget(2, GeoObject.FunctionGraph("x", rawInput = "y=x"))
        val prepared = MathFunctionPreparer(context).prepare(listOf(curveWidget, functionWidget))
        assertEquals(1, prepared.unsupportedCurveCount)
        assertTrue(prepared.curveUnsupported(curveWidget, curve))
        assertNull(prepared.geometryFor(curveWidget, curve))
        assertNotNull(prepared.geometryFor(functionWidget, functionWidget.geoObjects.single()))

        val client = MathInputClient(context)
        val read = readMathFunctionInput("x^2+y^2=4", "x", client::evaluateGraph, client::evaluateCurve)
        assertEquals(MathFunctionStatus.UNSUPPORTED, read.status)
        assertTrue(read.curvesUnavailable)
        assertNotNull(readMathFunctionInput("y=x^2", "x", client::evaluateGraph, client::evaluateCurve).graphFor("y=x^2", "x"))
    }
}
