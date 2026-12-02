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
import com.lavacrafter.notes.data.math.*
import java.io.File
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalSerializationApi::class)
class MathNumericEditorDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun label(id: Int) = context.getString(id)
    private fun screenshot(name: String) {
        val directory = File(context.getExternalFilesDir(null), "math-numeric-fields").apply { mkdirs() }
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).takeScreenshot(File(directory, name))
    }
    private fun waitEnabled(id: Int) {
        compose.waitUntil(20_000) {
            if (id == R.string.math_add_to_page) compose.mathAddReady()
            else runCatching { compose.onNodeWithText(label(id)).assertIsEnabled(); true }.getOrDefault(false)
        }
    }

    @Test fun realCreationFormComputesRawCoordinatesAndSavesV9Definition() {
        var request by mutableStateOf(MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0), point = MathPoint(0.0, 0.0)))
        var draft by mutableStateOf<MathEditorDraft?>(null)
        var created: List<MathWidget> = emptyList()
        compose.setContent { LavaNoteTheme(SettingsUiState()) {
            MathEditorDialog(true, request, emptyList(), onDismiss = {}, onRequestChange = { request = it },
                onCreateWidgets = { created = it }, retainedDraft = draft, onDraftChange = { draft = it })
        } }
        compose.onNodeWithText(label(R.string.math_x)).performTextReplacement("2^(1+1)")
        compose.waitUntil(20_000) { request.numericInputsReady && request.point?.x == 4.0 }
        compose.onNodeWithText(label(R.string.math_x)).performTextReplacement("1/3+1/6")
        compose.onNodeWithText(label(R.string.math_y)).performTextReplacement("16777217.125")
        waitEnabled(R.string.math_add_to_page)
        compose.onNodeWithText(label(R.string.math_x)).performScrollTo()
        screenshot("creation-exact.png")
        compose.onNodeWithText(label(R.string.math_add_to_page)).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, created.size)
            val point = created.single().geoObjects.single() as GeoObject.Point
            assertEquals(.5, point.x, 0.0); assertEquals(16777217.125, point.y, 0.0)
            val file = File(context.cacheDir, "numeric-editor-source.bin")
            try {
                val store = MathSourceSnapshotStore(ProtoBuf)
                store.write(file, MathSnapshot(widgets = created.map { it.toSnapshot() }))
                val reopened = store.read(file)!!
                assertEquals(9, reopened.version)
                val definition = reopened.widgets.single().toMathWidget().dependency!!
                assertEquals("1/3+1/6", MathEditorDraft.fromRequest(definition.toRequest(null)).pointX)
                val exact = definition.scalarInputs.getValue("pointX").calculation()!!
                assertEquals(MathCalculationStatus.EXACT, exact.status)
                assertEquals("1/2", exact.value!!.plainText())
                assertEquals(reopened.sourceRevision, exact.revision)
            } finally { file.delete() }
        }
    }

    @Test fun realPointSettingsRejectInvalidAndKeepOnlyLatestTypedRawInput() {
        val widget = MathWidget(id = 171, geoObjects = listOf(GeoObject.Point(0.0, 2.0)))
        var committed: MathWidget? = null
        var preview: MathWidget? = null
        compose.setContent { LavaNoteTheme(SettingsUiState()) {
            MathPointSettingsDialog(true, widget, onPreviewChange = { preview = it }, onDismiss = {}, onDelete = {}, onConfirm = { committed = it })
        } }
        compose.onNodeWithText(label(R.string.math_x)).performTextReplacement("1/0")
        compose.waitUntil(20_000) { runCatching { compose.onNodeWithText(label(R.string.math_result_undefined)).assertExists(); true }.getOrDefault(false) }
        compose.onNodeWithText(label(R.string.math_confirm_changes)).assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.math_x)).performTextReplacement("1/3")
        compose.onNodeWithText(label(R.string.math_x)).performTextReplacement("1/2")
        waitEnabled(R.string.math_confirm_changes)
        compose.runOnIdle {
            assertNull(committed)
            assertEquals(.5, (preview!!.geoObjects.single() as GeoObject.Point).x, 0.0)
        }
        compose.onNodeWithText(label(R.string.math_confirm_changes)).performScrollTo().performClick()
        compose.runOnIdle {
            val point = committed!!.geoObjects.single() as GeoObject.Point
            assertEquals(.5, point.x, 0.0)
            assertEquals("1/2", MathPointSettingsDraft.fromWidget(committed!!, point).xText)
            assertEquals(MathCalculationStatus.EXACT, point.metadata!!.scalarInputs.getValue("x").calculation()!!.status)
        }
    }

    @Test fun realRadiusSettingsWaitForCoreAndConfirmExplicitly() {
        val widget = MathWidget(id = 172, geoObjects = listOf(GeoObject.Circle(0.0, 0.0, 1.0)))
        var committed: MathWidget? = null
        compose.setContent { LavaNoteTheme(SettingsUiState()) {
            MathCircleSettingsDialog(true, widget, onPreviewChange = {}, onDismiss = {}, onDelete = {}, onConfirm = { committed = it })
        } }
        compose.onNodeWithText(label(R.string.math_radius_value)).performTextReplacement("sqrt(8)")
        waitEnabled(R.string.math_confirm_changes)
        compose.runOnIdle { assertNull(committed) }
        screenshot("radius-exact.png")
        compose.onNodeWithText(label(R.string.math_confirm_changes)).performScrollTo().performClick()
        compose.runOnIdle {
            val circle = committed!!.geoObjects.single() as GeoObject.Circle
            assertEquals(kotlin.math.sqrt(8.0), circle.radius, 1e-14)
            val input = circle.metadata!!.scalarInputs.getValue("radius")
            assertEquals("sqrt(8)", input.raw)
            assertEquals(MathCalculationStatus.EXACT, input.calculation()!!.status)
        }
    }
}
