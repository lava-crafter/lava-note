// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.graphics.RectF
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.NotePdfExporter
import com.lavacrafter.notes.NotePdfExportOptions
import com.lavacrafter.notes.data.*
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Run only under the disposable API24 emulator's absent-plugin fixture. */
@RunWith(AndroidJUnit4::class)
class MathFunctionExportOfflineDeviceTest {
    @Test fun missingPluginDoesNotReplaceAnExistingPreviewOrPdfWithAnEmptyCurve() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertThrows(android.content.pm.PackageManager.NameNotFoundException::class.java) {
            context.packageManager.getPackageInfo("com.lavacrafter.math.plugin.debug", 0)
        }
        val root = File(context.cacheDir, "function-export-offline-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val fileStore = NoteContentFileStore(context, root)
            val pages = listOf(PageContentData(pageId = 1, pageSize = PageSizeData(256f, 256f)))
            val widget = MathWidget(id = 372, bounds = RectF(24f, 24f, 232f, 232f), contentViewport = RectF(-8f, -8f, 8f, 8f),
                geoObjects = listOf(GeoObject.FunctionGraph("x^(1/3)", rawInput = "y=\\sqrt[3]{x}")),
                storageRole = MathWidgetStorageRole.NOTE_PAGE, notePageId = 1, pageIndex = 1)
            val preview = fileStore.previewFile(774).apply { parentFile!!.mkdirs(); writeText("retained-preview") }
            val pdf = File(root, "retained.pdf").apply { writeText("retained-pdf") }
            val result = NotePreviewGenerator(context, fileStore).generate(774, NotePreviewContent(emptyList(), pages, listOf(widget)))
            assertTrue(result.toString(), result is NotePreviewGenerationResult.Failed)
            assertEquals("retained-preview", preview.readText())
            try {
                NotePdfExporter(context).exportToUri(Uri.fromFile(pdf), 774, DrawingData(), listOf(widget),
                    PageLayout.build(pages, 256f, 256f, 0f), CanvasConfig(), pages, emptyList(), fileStore,
                    NotePdfExportOptions(listOf(0), dpi = 96))
                fail("Missing computation must fail before opening the destination")
            } catch (expected: IllegalStateException) {
                // Review H1: the message the export screen shows names the function the plugin could not calculate.
                assertTrue(expected.message, expected.message!!.contains("372"))
            }
            assertEquals("retained-pdf", pdf.readText())
            assertEquals("y=\\sqrt[3]{x}", (widget.geoObjects.single() as GeoObject.FunctionGraph).rawInput)
        } finally { root.deleteRecursively() }
    }
}
