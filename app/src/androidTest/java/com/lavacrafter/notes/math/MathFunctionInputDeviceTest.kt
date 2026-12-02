// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.math.compute.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalSerializationApi::class)
class MathFunctionInputDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun label(id: Int) = context.getString(id)
    private fun waitEnabled(id: Int) {
        compose.waitUntil(20_000) {
            if (id == R.string.math_add_to_page) compose.mathAddReady()
            else runCatching { compose.onNodeWithText(label(id)).assertIsEnabled(); true }.getOrDefault(false)
        }
    }

    @Test fun realCreationRetainsRawFunctionAndDirectionAcrossSourceReopen() {
        var request by mutableStateOf(MathEditorRequest(MathEditorOperation.FUNCTION, MathPoint(0.0, 0.0), expression = "x=y^2"))
        var draft by mutableStateOf<MathEditorDraft?>(null)
        var created: List<MathWidget> = emptyList()
        compose.setContent { LavaNoteTheme(SettingsUiState()) {
            MathEditorDialog(true, request, emptyList(), onDismiss = {}, onRequestChange = { request = it },
                onCreateWidgets = { created = it }, retainedDraft = draft, onDraftChange = { draft = it })
        } }
        waitEnabled(R.string.math_add_to_page)
        compose.onNodeWithText(label(R.string.math_latex_equation)).performTextReplacement("x=\\frac{y^2-1}{y-1}")
        compose.waitUntil(20_000) { request.numericInputsReady && request.preparedGraph?.input == "x=\\frac{y^2-1}{y-1}" }
        compose.runOnIdle { assertTrue(created.isEmpty()) }
        compose.onNodeWithText(label(R.string.math_latex_equation)).performScrollTo()
        val directory = File(context.getExternalFilesDir(null), "math-function-input").apply { mkdirs() }
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).takeScreenshot(File(directory, "creation.png"))
        compose.onNodeWithText(label(R.string.math_add_to_page)).performScrollTo().performClick()
        compose.runOnIdle {
            val graph = created.single().geoObjects.filterIsInstance<GeoObject.FunctionGraph>().firstOrNull()!!
            assertEquals(GraphOrientation.X_OF_Y, graph.orientation); assertEquals("y", graph.variableName)
            assertEquals("x=\\frac{y^2-1}{y-1}", graph.rawInput)
            val file = File(context.cacheDir, "function-editor-source.bin")
            try {
                val store = MathSourceSnapshotStore(ProtoBuf)
                store.write(file, MathSnapshot(widgets = created.map { it.toSnapshot() }))
                val reopened = store.read(file)!!.widgets.single().toMathWidget()
                assertEquals(graph.rawInput, reopened.geoObjects.filterIsInstance<GeoObject.FunctionGraph>().firstOrNull()!!.rawInput)
                assertEquals(GraphOrientation.X_OF_Y, reopened.geoObjects.filterIsInstance<GeoObject.FunctionGraph>().firstOrNull()!!.orientation)
                assertEquals(graph.rawInput, reopened.dependency!!.expression)
            } finally { file.delete() }
        }
    }

    @Test fun settingsRejectUnknownSymbolsAndOnlyExplicitlyConfirmLatestInput() {
        val widget = MathWidget(id = 173, geoObjects = listOf(GeoObject.FunctionGraph("x^2", rawInput = "y=x^2")))
        var committed: MathWidget? = null
        var preview: MathWidget? = null
        compose.setContent { LavaNoteTheme(SettingsUiState()) {
            MathFunctionSettingsDialog(true, widget, onPreviewChange = { preview = it }, onDismiss = {}, onDelete = {}, onConfirm = { committed = it })
        } }
        compose.onNodeWithText(label(R.string.math_latex_equation)).performTextReplacement("x+y+z")
        // The reason, not just "unsupported" (user feedback).
        val reason = context.getString(R.string.math_reason_unknown_letters, "z")
        compose.waitUntil(20_000) { runCatching { compose.onNodeWithText(reason).assertExists(); true }.getOrDefault(false) }
        compose.onNodeWithText(label(R.string.math_confirm_changes)).assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.math_latex_equation)).performTextReplacement("x=y^3")
        compose.onNodeWithText(label(R.string.math_latex_equation)).performTextReplacement("x=y^4")
        waitEnabled(R.string.math_confirm_changes)
        compose.runOnIdle { assertNull(committed); assertEquals("y^4", preview!!.geoObjects.filterIsInstance<GeoObject.FunctionGraph>().firstOrNull()!!.expression) }
        compose.onNodeWithText(label(R.string.math_confirm_changes)).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals("x=y^4", committed!!.geoObjects.filterIsInstance<GeoObject.FunctionGraph>().firstOrNull()!!.rawInput)
            assertEquals(GraphOrientation.X_OF_Y, committed!!.geoObjects.filterIsInstance<GeoObject.FunctionGraph>().firstOrNull()!!.orientation)
        }
    }

    @Test fun mainClientSamplesFullBudgetDomainHolesAndIndependentLanes() = runBlocking {
        val client = MathInputClient(context)
        val full = client.evaluateGraph(MathGraphQuery("x=y^2", sampleCount = 16384, revision = 31))
        assertEquals(MathFunctionStatus.READY, full.status); assertEquals(16384, full.samples.size)
        assertEquals(31L, full.query.revision); assertEquals(GraphOrientation.X_OF_Y, full.graph!!.orientation)
        val hole = client.evaluateGraph(MathGraphQuery("(x^2-1)/(x-1)", minAxis = 0.0, maxAxis = 2.0, sampleCount = 5))
        assertTrue(hole.samples[2].value.isNaN()); assertFalse(hole.samples[3].connected)
        val domain = client.evaluateGraph(MathGraphQuery("x^2", minAxis = -2.0, maxAxis = 2.0,
            domainMin = -1.0, domainMax = 1.0, sampleCount = 5))
        assertTrue(domain.samples.first().value.isNaN()); assertTrue(domain.samples.last().value.isNaN())
        assertEquals(MathFunctionStatus.TIMEOUT, client.evaluateGraph(MathGraphQuery("x", budgetMillis = 0)).status)
        val pending = launch { client.evaluateGraph(MathGraphQuery("sin(x)", sampleCount = 16384)) }
        yield(); pending.cancelAndJoin()
        assertEquals("1/2", client.evaluate(listOf("1/2"), 32).single().value!!.plainText())
        assertTrue(File(context.cacheDir, "math-compute").listFiles().orEmpty().none { it.name.endsWith(".pending") })
    }
}
