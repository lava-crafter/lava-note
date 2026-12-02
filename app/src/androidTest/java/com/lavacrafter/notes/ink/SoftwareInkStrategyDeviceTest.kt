// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.util.Log
import android.util.Size
import androidx.ink.nativeloader.InkInternalOnlyApi
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Same SDK Path strategy and pixels; counts pointers, not native bytes or physical release. */
@OptIn(InkInternalOnlyApi::class)
@RunWith(AndroidJUnit4::class)
class SoftwareInkStrategyDeviceTest {
    @Test fun forcedPathAvoidsNativePointerAllocationsOnSoftwareCanvas() {
        val count = 50
        val manager = StrokeManager()
        val strokes = (1..count).map { id ->
            val x = 10f + (id % 10) * 20f
            val y = 10f + (id / 10) * 30f
            checkNotNull(manager.buildStrokeFromData(StrokeData(
                id = id, toolType = if (id % 3 == 0) 1 else 0,
                color = if (id % 2 == 0) Color.argb(180, 20, 80, 220) else Color.argb(110, 220, 70, 30),
                width = 2f + (id % 4), epsilon = .1f,
                points = listOf(PointData(x, y, .3f, 0L), PointData(x + 8f, y + 8f, .7f, 8L),
                    PointData(x + 16f, y + 2f, 1f, 16L)), pageIndex = 0)))
        }
        val defaultRenderer = CanvasStrokeRenderer.create()
        val pathRenderer = CanvasStrokeRenderer.create(forcePathRendering = true)
        val normal = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val path = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val production = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val productionRenderer = AndroidxInkHistoryRenderer()
        val background = PageBackgroundRenderer(InstrumentationRegistry.getInstrumentation().targetContext) { _, _ -> null }
        val state = InkHistoryRenderState(
            drawingData = DrawingData().apply { this.strokes.addAll(strokes) },
            hiddenStrokeIds = emptySet(), canvasConfig = CanvasConfig(), canvasDimensions = Size(256, 256),
            pageLayout = null, pageGapPx = 0f,
            viewportTransform = CanvasViewportTransform(scale = 1f, offsetX = 0f, offsetY = 0f),
            viewportRect = RectF(0f, 0f, 256f, 256f), contentRevision = 1L,
            pageBackgroundRenderer = background, renderPageBackgrounds = false,
        )
        val matrix = Matrix()
        val normalCanvas = Canvas(normal)
        val pathCanvas = Canvas(path)
        val productionCanvas = Canvas(production)
        try {
            assertTrue(!normalCanvas.isHardwareAccelerated && !pathCanvas.isHardwareAccelerated)
            strokes.forEach { defaultRenderer.draw(normalCanvas, it.inkStroke, matrix) }
            strokes.forEach { pathRenderer.draw(pathCanvas, it.inkStroke, matrix) }
            productionRenderer.render(productionCanvas, state)
            val observerClass = Class.forName("androidx.ink.nativeloader.NativePointerObserver")
            val observer = observerClass.getField("INSTANCE").get(null)
            val getter = observerClass.getMethod("getOnAlloc")
            val setter = observerClass.methods.single { it.name == "setOnAlloc" && it.parameterTypes.size == 1 }
            @Suppress("UNCHECKED_CAST")
            val original = getter.invoke(observer) as ((Long) -> Unit)?
            val defaultAllocations = AtomicLong()
            val pathAllocations = AtomicLong()
            val productionAllocations = AtomicLong()
            try {
                val defaultObserver: (Long) -> Unit = { pointer -> original?.invoke(pointer); defaultAllocations.incrementAndGet() }
                setter.invoke(observer, defaultObserver)
                repeat(3) {
                    normal.eraseColor(Color.TRANSPARENT)
                    strokes.forEach { defaultRenderer.draw(normalCanvas, it.inkStroke, matrix) }
                }
                val pathObserver: (Long) -> Unit = { pointer -> original?.invoke(pointer); pathAllocations.incrementAndGet() }
                setter.invoke(observer, pathObserver)
                repeat(3) {
                    path.eraseColor(Color.TRANSPARENT)
                    strokes.forEach { pathRenderer.draw(pathCanvas, it.inkStroke, matrix) }
                }
                val productionObserver: (Long) -> Unit = { pointer -> original?.invoke(pointer); productionAllocations.incrementAndGet() }
                setter.invoke(observer, productionObserver)
                repeat(3) {
                    production.eraseColor(Color.TRANSPARENT)
                    productionRenderer.render(productionCanvas, state)
                }
            } finally { setter.invoke(observer, original) }
            val normalPixels = IntArray(256 * 256)
            val pathPixels = IntArray(normalPixels.size)
            val productionPixels = IntArray(normalPixels.size)
            normal.getPixels(normalPixels, 0, 256, 0, 0, 256, 256)
            path.getPixels(pathPixels, 0, 256, 0, 0, 256, 256)
            production.getPixels(productionPixels, 0, 256, 0, 0, 256, 256)
            assertTrue("Default rendering must not be blank", normalPixels.any { it != Color.TRANSPARENT })
            assertTrue("Software rendering must preserve exact pixels", normalPixels.contentEquals(pathPixels))
            assertTrue("Production software renderer must preserve exact SDK pixels", normalPixels.contentEquals(productionPixels))
            assertTrue("default=${defaultAllocations.get()}", defaultAllocations.get() >= count * 3L)
            assertTrue("path=${pathAllocations.get()} default=${defaultAllocations.get()}",
                pathAllocations.get() <= defaultAllocations.get() - count * 3L / 2)
            assertTrue("production=${productionAllocations.get()} default=${defaultAllocations.get()}",
                productionAllocations.get() <= defaultAllocations.get() - count * 3L / 2)
            Log.i("Phase41cSoftwareStrategy", "strokes=$count passes=3 sdkNativePointerAllocsDefault=${defaultAllocations.get()} " +
                "sdkNativePointerAllocsPath=${pathAllocations.get()} sdkNativePointerAllocsProduction=${productionAllocations.get()} " +
                "pixelsEqual=true scope=allocation-count-not-native-bytes;software-canvas-only;no-gc")
        } finally {
            normalCanvas.setBitmap(null)
            pathCanvas.setBitmap(null)
            productionCanvas.setBitmap(null)
            productionRenderer.close()
            background.close()
            assertEquals(0, normalCanvas.width)
            assertEquals(0, pathCanvas.width)
            normal.recycle()
            path.recycle()
            production.recycle()
        }
    }
}
