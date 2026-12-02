// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.data.*
import java.io.File
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Run only under the disposable emulator's absent-plugin fixture. */
@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalSerializationApi::class)
class MathFunctionOfflineDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun existingFunctionStyleAndRawSourceSaveWithoutPlugin() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertThrows(android.content.pm.PackageManager.NameNotFoundException::class.java) {
            context.packageManager.getPackageInfo("com.lavacrafter.math.plugin.debug", 0)
        }
        val graph = GeoObject.FunctionGraph("(x^2-1)/(x-1)", rawInput = "y=\\frac{x^2-1}{x-1}", domainStart = 1.0/3)
        val widget = MathWidget(id = 182, geoObjects = listOf(graph))
        var committed: MathWidget? = null
        compose.setContent { LavaNoteTheme(SettingsUiState()) {
            MathFunctionSettingsDialog(true, widget, onPreviewChange = {}, onDismiss = {}, onDelete = {}, onConfirm = { committed = it })
        } }
        compose.onNodeWithText("#000000").performScrollTo().performTextReplacement("#112233")
        compose.onNodeWithText(context.getString(R.string.math_confirm_changes)).performScrollTo().performClick()
        compose.runOnIdle {
            val file = File(context.cacheDir, "function-offline-source.bin")
            try {
                val store = MathSourceSnapshotStore(ProtoBuf)
                store.write(file, MathSnapshot(widgets = listOf(committed!!.toSnapshot())))
                val after = store.read(file)!!.widgets.single().toMathWidget().geoObjects.single() as GeoObject.FunctionGraph
                assertEquals(graph.rawInput, after.rawInput); assertEquals(graph.expression, after.expression)
                assertEquals(graph.domainStart!!.toBits(), after.domainStart!!.toBits())
                assertEquals(0xFF112233.toInt(), after.color)
            } finally { file.delete() }
        }
    }
}
