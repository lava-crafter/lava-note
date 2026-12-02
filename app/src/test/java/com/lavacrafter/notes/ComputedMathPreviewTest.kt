// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PageSizeData
import com.lavacrafter.notes.math.*
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComputedMathPreviewTest {
    @Test fun previewContainsAlreadyComputedEmbed() {
        val page = PageContentData(pageId = 1, pageSize = PageSizeData(100f, 100f))
        val layout = PageLayout.build(listOf(page), 100f, 100f, 0f)
        val widget = MathWidget(id = 7, bounds = RectF(10f, 10f, 90f, 90f),
            contentViewport = RectF(-1f, -1f, 1f, 1f), notePageId = 1,
            storageRole = MathWidgetStorageRole.EMBED, gridVisible = false, axisVisible = false,
            showMeasurements = false)
        val geometry = MathComputedGeometry(listOf(MathCurvePoint(-1.0, 0.0, false), MathCurvePoint(1.0, 0.0, true)))
        val painter = NotePdfPagePainter(RuntimeEnvironment.getApplication(),
            computedMathContent = mapOf(7L to MathComputedContent(geometry)))
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        try {
            painter.drawPdfAndInkPage(Canvas(bitmap), 1, DrawingData(), layout, layout.pageSpec(0)!!,
                CanvasConfig(), listOf(page), null, linkedMapOf(), listOf(widget), MathRenderConfig.Default, 1f)
            val pixel = bitmap.getPixel(50, 50)
            assertTrue("Computed embed curve must appear in preview", Color.blue(pixel) > Color.red(pixel) * 1.3)
        } finally { bitmap.recycle() }
    }
}
