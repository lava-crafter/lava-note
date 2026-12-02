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
import java.util.UUID
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalSerializationApi::class)
class MathNumericEditorOfflineDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun missingPluginStillAllowsStyleCommitAndRawSourceSave() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertThrows(android.content.pm.PackageManager.NameNotFoundException::class.java) {
            context.packageManager.getPackageInfo("com.lavacrafter.math.plugin.debug", 0)
        }
        val point = GeoObject.Point(1.0/3, 2.0, color = android.graphics.Color.BLACK,
            metadata = MathObjectMetadata(UUID.randomUUID().toString(), scalarInputs = mapOf("x" to MathScalarInput("1/3", 1.0/3))))
        val widget = MathWidget(id = 181, geoObjects = listOf(point))
        var committed: MathWidget? = null
        compose.setContent { LavaNoteTheme(SettingsUiState()) {
            MathPointSettingsDialog(true, widget, onPreviewChange = {}, onDismiss = {}, onDelete = {}, onConfirm = { committed = it })
        } }
        compose.onNodeWithText("#000000").performScrollTo().performTextReplacement("#112233")
        compose.onNodeWithText(context.getString(R.string.math_confirm_changes)).performScrollTo().performClick()
        compose.runOnIdle {
            val updated = committed!!.geoObjects.single() as GeoObject.Point
            assertEquals(point.x.toBits(), updated.x.toBits())
            assertEquals(0xFF112233.toInt(), updated.color)
            val file = File(context.cacheDir, "numeric-offline-source.bin")
            try {
                val store = MathSourceSnapshotStore(ProtoBuf)
                store.write(file, MathSnapshot(widgets = listOf(committed!!.toSnapshot())))
                val restored = store.read(file)!!.widgets.single().toMathWidget()
                assertEquals("1/3", MathPointSettingsDraft.fromWidget(restored, restored.geoObjects.single() as GeoObject.Point).xText)
            } finally { file.delete() }
        }
    }
}
