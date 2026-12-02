// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.math.compute.MathComputeConfig
import com.lavacrafter.notes.math.compute.MathConstructionSolver
import com.lavacrafter.notes.math.compute.MathInputClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Run with the math plugin uninstalled: function constructions must neither guess nor delete. */
@RunWith(AndroidJUnit4::class)
class MathConstructionOfflineDeviceTest {
    @Test fun missingPluginKeepsDependentsAndOffersNoNewFunctionConstruction() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertThrows(PackageManager.NameNotFoundException::class.java) {
            context.packageManager.getPackageInfo(MathComputeConfig.PLUGIN_PACKAGE, 0)
        }
        val solver = MathConstructionSolver(MathInputClient(context))
        fun function(raw: String) = MathWidget(id = 1L, geoObjects = listOf(GeoObject.FunctionGraph(raw.substringAfter("="), rawInput = raw)))
        val request = MathEditorRequest(MathEditorOperation.ZERO, MathPoint(0.0, 0.0), guess = MathPoint(1.0, 0.0), selectedWidgetIds = listOf(1L))
        assertTrue(runBlocking { solver.build { buildMathWidgetsFromRequest(request, listOf(function("y=x-1")), solver = it) } }.isEmpty())

        // A zero created earlier (stored in the source) stays where it was when its function changes offline.
        val dependent = createMathPointWidgetAt(MathPoint(1.0, 0.0), interactionMode = MathWidgetInteractionMode.LOCKED,
            dependency = request.toDependencySpec(groupId = 900L, sourceWidgetIds = listOf(1L))).copy(id = 2L)
        val widgets = mutableListOf(function("y=x-3"), dependent)
        val pending = rebuildMathWorkspaceDependentWidgets(widgets, setOf(1L), solver.cache).pending
        assertTrue(pending.isNotEmpty())
        val transient = runBlocking { solver.resolve(pending) }
        assertTrue(transient.values.all { it.status == MathSolveStatus.UNAVAILABLE })
        val after = rebuildMathWorkspaceDependentWidgets(widgets, setOf(1L), solver.cache, transient)
        assertTrue(after.pending.isEmpty())
        assertEquals(listOf(1L, 2L), widgets.map { it.id })
        assertEquals(MathPoint(1.0, 0.0), widgets[1].firstPointDocumentMathPointOrNull())
    }
}
