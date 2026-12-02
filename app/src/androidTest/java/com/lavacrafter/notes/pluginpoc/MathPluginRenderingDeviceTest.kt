// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.pluginpoc

import android.content.Intent
import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Size
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.lavacrafter.notes.canvas.scene.*
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.math.*
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.plugin.api.PluginProtocol
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MathPluginRenderingDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private var scenario: ActivityScenario<MathPluginPocActivity>? = null
    private var model: MathPluginPocViewModel? = null
    private lateinit var initialCurve: PocHostState
    private val artifacts get() = File(context.getExternalFilesDir(null), "plugin-p3").apply { mkdirs() }

    @Before fun prepare() {
        File(context.filesDir, "plugin-poc").deleteRecursively()
        scenario = ActivityScenario.launch(Intent(context, MathPluginPocActivity::class.java))
        scenario!!.onActivity { model = it.model }
        waitFor { state().ready && !state().computing && !state().stale && !state().exactComputing && !state().exactStale }
        initialCurve = state()
        var ime = false
        scenario!!.onActivity { ime = ViewCompat.getRootWindowInsets(it.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
        if (ime) device.pressBack()
        waitFor { !state().computing && !state().stale && !state().exactComputing && !state().exactStale }
    }
    @After fun close() { scenario?.close(); model?.storageClosed?.get(10, TimeUnit.SECONDS) }

    @Test fun sharedGeometryReusesCacheRendersAllOutputsAndSurvivesPluginDeath() = runBlocking {
        expression("x*x-2")
        val fresh = state()
        assertTrue(fresh.engine.startsWith("symja-core-3.2.0/"))
        val pssBefore = Debug.getPss()
        expression("cos(x)")
        val calls = state().evaluationCount
        val hits = state().cacheHits
        expression("x*x-2")
        assertEquals(calls, state().evaluationCount)
        assertTrue(state().cacheHits > hits)
        val key = state().curve!!.key
        val width = device.findObject(By.desc("math-graph")).visibleBounds.width()
        scenario!!.onActivity { it.model.viewport(key.minX + .01, key.maxX - .01, key.minY + .01, key.maxY - .01, width) }
        waitFor { !state().computing && !state().stale && !state().exactComputing && !state().exactStale }
        assertEquals(calls, state().evaluationCount)
        assertTrue(state().cacheEntries <= 8 && state().cacheBytes <= 1024 * 1024)

        val snapshot = state()
        val geometry = requireNotNull(snapshot.curve).geometry
        val viewport = RectF(-5f, -3f, 5f, 3f)
        val widgets = listOf(PocRenderScene.plot(snapshot, RectF(10f, 10f, 250f, 240f), viewport),
            PocRenderScene.plot(snapshot, RectF(265f, 265f, 495f, 495f), viewport, 2).copy(rotationDegrees = 15f))
        val frames = widgets.associate { it.id to PocRenderScene.content(snapshot) }
        assertSame(frames[1L]!!.geometry, frames[2L]!!.geometry)
        val metrics = JSONObject()
        val reference = widgets[0].copy(geoObjects = listOf(GeoObject.FunctionGraph("x*x-2", color = 0xFF2665C6.toInt())))
        val referenceFunctions = com.lavacrafter.notes.math.compute.MathFunctionPreparer(context).prepare(listOf(reference))
        scenario!!.onActivity { activity ->
            val overlay = MathOverlayView(activity).apply {
                layout(0, 0, 512, 512)
                mathWidgets = widgets; computedMathContent = frames
                viewportRect = RectF(0f, 0f, 512f, 512f)
                viewportTransform = CanvasViewportTransform(1f, 0f, 0f)
                showWidgetChrome = false
            }
            val scene = CanvasSceneCoordinator().snapshot(CanvasSceneInput(1, "p3", DrawingData(), 1, 1,
                CanvasConfig(), Size(512, 512), null, 0f, emptyList(), emptyList(), widgets, null,
                CanvasViewportTransform(1f, 0f, 0f), RectF(0f, 0f, 512f, 512f), false))
            val mainCanvas = CanvasDocumentContentView(activity).apply {
                layout(0, 0, 512, 512); setComputedMathContent(frames); applyScene(scene)
            }
            for ((name, view) in listOf("workspace" to overlay, "canvas" to mainCanvas)) {
                val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.WHITE); view.draw(Canvas(bitmap))
                    assertTrue("$name must draw external curve", bluePixels(bitmap) > 100)
                    File(artifacts, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                } finally { bitmap.recycle() }
            }
            val point = widgets[0].contentToDocument(MathPoint(0.0, -2.0))
            val started = System.nanoTime()
            repeat(300) { assertTrue(geometry.hitTest(widgets[0], point.x.toFloat(), point.y.toFloat(), 4f)) }
            metrics.put("hitTest300Nanos", System.nanoTime() - started)
            val widget = widgets[0].copy(geoObjects = emptyList())
            val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
            try {
                for ((name, renderer, sample) in listOf(
                    Triple("computed", MathWidgetRenderer(computedContent = frames), widget),
                    Triple("preparedFunction", MathWidgetRenderer(preparedFunctions = referenceFunctions), reference))) {
                    val canvas = Canvas(bitmap); renderer.drawBody(canvas, sample, 1f)
                    val start = System.nanoTime()
                    repeat(50) { renderer.drawBody(canvas, sample, 1f) }
                    metrics.put("${name}Draw50Nanos", System.nanoTime() - start)
                }
            } finally { bitmap.recycle() }
        }
        assertEquals(calls, state().evaluationCount)
        val exported = PocRenderScene.export(context, snapshot, File(artifacts, "export"))
        val preview = BitmapFactory.decodeFile(exported.preview.path)
        try { assertTrue(bluePixels(preview) > 50) } finally { preview.recycle() }
        PdfRenderer(ParcelFileDescriptor.open(exported.pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use { pdf ->
            assertEquals(1, pdf.pageCount)
            pdf.openPage(0).use { page ->
                val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    assertTrue(bluePixels(bitmap) > 100)
                    File(artifacts, "pdf-render.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                } finally { bitmap.recycle() }
            }
        }
        metrics.put("freshRoundTripNanos", fresh.roundTripNanos).put("decodeNanos", fresh.decodeNanos)
            .put("initialRoundTripNanos", initialCurve.roundTripNanos)
            .put("initialComputeNanos", initialCurve.curve!!.batch.computeNanos)
            .put("gcCount", Debug.getRuntimeStat("art.gc.gc-count"))
            .put("gcTimeMs", Debug.getRuntimeStat("art.gc.gc-time"))
            .put("computeNanos", fresh.curve!!.batch.computeNanos).put("pssBeforeKb", pssBefore)
            .put("pssAfterKb", Debug.getPss()).put("exportNanos", exported.elapsedNanos)
            .put("pdfBytes", exported.pdf.length()).put("cacheEntries", snapshot.cacheEntries)
            .put("cacheEstimatedBytes", snapshot.cacheBytes)
        File(artifacts, "metrics.json").writeText(metrics.toString(2))
        val pid = state().pluginPid
        device.executeShellCommand("am force-stop --user 0 ${MathPluginConfig.PLUGIN_PACKAGE}")
        waitFor { !state().ready && state().stale }
        assertSame(geometry, state().curve!!.geometry)
        assertThrows(IllegalStateException::class.java) { PocRenderScene.requireExportable(state()) }
        scenario!!.onActivity { it.model.changeExpression("x+1") }
        device.wait(Until.findObject(By.text("重连")), 5_000)!!.click()
        waitFor { state().ready && !state().stale && !state().computing && state().pluginPid != pid }
        assertEquals(1.0, state().samples.minBy { kotlin.math.abs(it.x) }.y, .05)
    }

    @Test fun undefinedPointsAndBasicPolesHaveExplicitSegmentBreaks() {
        expression("1/x")
        var points = state().curve!!.batch.points
        assertFalse(points.zipWithNext().any { (a, b) -> b.connected && a.x < 0 && b.x > 0 })
        assertTrue(points.any { it.y.isNaN() })
        expression("sqrt(x)")
        points = state().curve!!.batch.points
        assertTrue(points.filter { it.x < 0 }.all { it.y.isNaN() && !it.connected })
        expression("tan(x)")
        points = state().curve!!.batch.points
        assertFalse(points.zipWithNext().any { (a, b) -> b.connected && a.x < Math.PI / 2 && b.x > Math.PI / 2 })
    }

    private fun expression(value: String) {
        device.wait(Until.findObject(By.desc("formula-input")), 5_000)!!.text = value
        waitFor { state().document.expression == value && !state().computing && !state().stale && !state().exactComputing && !state().exactStale }
    }
    private fun state(): PocHostState {
        var result: PocHostState? = null
        scenario!!.onActivity { result = it.model.state.value }
        return requireNotNull(result)
    }
    private fun waitFor(condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < end) {
            if (runCatching(condition).getOrDefault(false)) return
            SystemClock.sleep(100)
        }
        fail("P3 state timed out: ${state()}")
    }
    private fun bluePixels(bitmap: Bitmap): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.count { Color.blue(it) > 120 && Color.blue(it) > Color.red(it) * 1.35 && Color.blue(it) > Color.green(it) * 1.15 }
    }
}
