// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.pluginpoc

import android.content.*
import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.os.*
import android.util.Size
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.lavacrafter.notes.canvas.scene.*
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.math.*
import com.lavacrafter.notes.math.*
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import com.lavacrafter.plugin.math.*
import java.io.File
import java.util.UUID
import java.util.concurrent.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MathPluginExactDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private var scenario: ActivityScenario<MathPluginPocActivity>? = null
    private var model: MathPluginPocViewModel? = null
    private val artifacts get() = File(context.getExternalFilesDir(null), "plugin-p5b").apply { mkdirs() }
    @Before fun prepare() { File(context.filesDir, "plugin-poc").deleteRecursively() }
    @After fun close() { closeActivity() }
    private fun launch(requireCurve: Boolean = true) {
        scenario = ActivityScenario.launch(Intent(context, MathPluginPocActivity::class.java))
        scenario!!.onActivity { model = it.model }
        waitFor { state().ready && (!requireCurve || (!state().computing && !state().stale)) && !state().exactComputing && !state().exactStale }
    }
    private fun closeActivity() { scenario?.close(); model?.storageClosed?.get(10, TimeUnit.SECONDS); scenario = null; model = null }
    private fun state() = requireNotNull(model).state.value
    private fun change(input: String) {
        device.wait(Until.findObject(By.desc("formula-input")), 5000)!!.text = input
        waitFor { state().document.expression == input && !state().exactComputing && !state().exactStale && !state().computing && !state().stale }
    }
    private fun waitFor(condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 25_000
        while (SystemClock.uptimeMillis() < end) {
            if (runCatching(condition).getOrDefault(false)) return
            SystemClock.sleep(100)
        }
        fail("Exact state timed out: ${model?.state?.value}")
    }
    private fun integer(value: String) = MathValueNode(MathValueKind.INTEGER, value)
    private fun sqrt(value: String) = MathValueNode(MathValueKind.APPLY, operator = MathOperator.SQRT, arguments = listOf(integer(value)))

    @Test fun sixExactCasesCrossBinderSaveReopenAndRenderWorkspaceEmbedPreviewAndPdf() = runBlocking {
        launch()
        val cases = listOf("1/3+1/6" to MathValueNode(MathValueKind.RATIONAL, "1", "2"),
            "sqrt(8)" to MathValueNode(MathValueKind.APPLY, operator = MathOperator.TIMES, arguments = listOf(integer("2"), sqrt("2"))),
            "sin(Pi/6)" to MathValueNode(MathValueKind.RATIONAL, "1", "2"),
            "Pi" to MathValueNode(MathValueKind.SYMBOL, "Pi"), "sqrt(2)" to sqrt("2"),
            "9007199254740993+1" to integer("9007199254740994"))
        val evidence = JSONArray()
        for ((index, pair) in cases.withIndex()) {
            val (input, expected) = pair
            change(input)
            val result = requireNotNull(state().document.calculation)
            assertEquals(MathCalculationStatus.EXACT, result.status)
            assertEquals(input, expected, result.value)
            assertEquals(MathCalculation.hash(input), result.inputHash)
            assertTrue(device.findObject(By.desc("exact-result")).text.contains(result.value!!.plainText()))
            scenario!!.onActivity { it.model.save() }
            waitFor { !state().saving && !state().dirty }
            val saved = state().document
            assertEquals(state().revision, saved.calculation!!.revision)
            val persisted = requireNotNull(model).store.snapshot()
            assertEquals(saved, persisted.document)
            assertEquals(saved, MathDocument.decode(requireNotNull(persisted.source)))
            closeActivity(); launch()
            assertEquals(saved.expressionId, state().document.expressionId)
            assertEquals(saved.pointId, state().document.pointId)
            assertEquals(input, state().document.expression)
            assertEquals(expected, state().document.calculation!!.value)
            assertFalse(state().dirty)
            val snapshot = state()
            val directory = File(artifacts, "case-$index").apply { mkdirs() }
            val viewport = RectF(-5f, -3f, 5f, 3f)
            val widgets = listOf(PocRenderScene.plot(snapshot, RectF(10f, 10f, 500f, 245f), viewport),
                PocRenderScene.plot(snapshot, RectF(40f, 275f, 470f, 495f), viewport, 2).copy(rotationDegrees = 8f))
            val frames = widgets.associate { it.id to PocRenderScene.content(snapshot) }
            scenario!!.onActivity { activity ->
                val overlay = MathOverlayView(activity).apply {
                    layout(0, 0, 512, 512); mathWidgets = widgets; computedMathContent = frames
                    viewportRect = RectF(0f, 0f, 512f, 512f); viewportTransform = CanvasViewportTransform(1f, 0f, 0f); showWidgetChrome = false
                }
                val scene = CanvasSceneCoordinator().snapshot(CanvasSceneInput(1, "p5b", DrawingData(), 1, 1,
                    CanvasConfig(), Size(512, 512), null, 0f, emptyList(), emptyList(), widgets, null,
                    CanvasViewportTransform(1f, 0f, 0f), RectF(0f, 0f, 512f, 512f), false))
                val embed = CanvasDocumentContentView(activity).apply {
                    layout(0, 0, 512, 512); setComputedMathContent(frames); applyScene(scene)
                }
                for ((name, view) in listOf("workspace" to overlay, "embed" to embed)) {
                    val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(Color.WHITE); view.draw(Canvas(bitmap))
                        if (index == 5) assertTrue("Big integer glyphs must have readable advances", purpleWidth(bitmap, 0, 245) > 160)
                        assertTrue("$input $name must render exact nodes in both embeds", purplePixels(bitmap, 0, 260) > 20 && purplePixels(bitmap, 260, 512) > 20)
                        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    } finally { bitmap.recycle() }
                }
            }
            val exported = PocRenderScene.export(context, snapshot, File(directory, "export"))
            val preview = BitmapFactory.decodeFile(exported.preview.path)
            try { assertTrue("$input preview", purplePixels(preview) > 30) } finally { preview.recycle() }
            PdfRenderer(ParcelFileDescriptor.open(exported.pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use { pdf ->
                assertEquals(1, pdf.pageCount)
                pdf.openPage(0).use { page ->
                    val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(Color.WHITE); page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        assertTrue("$input pdf", purplePixels(bitmap) > 30)
                        if (index == 5) assertTrue("PDF big integer glyph advances", purpleWidth(bitmap, 0, 260) > 160)
                        File(directory, "pdf.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    } finally { bitmap.recycle() }
                }
            }
            evidence.put(JSONObject().put("input", input).put("expected", expected.plainText()).put("result", result.json())
                .put("revision", snapshot.revision).put("workspaceEmbedPreviewPdf", true))
        }
        File(artifacts, "exact-cases.json").writeText(evidence.toString(2))
    }

    @Test fun statusesAndZeroBudgetAreExplicitAcrossRealBinder() {
        ExactClient().use { client ->
            val cases = listOf("0.1+0.2" to MathResult.Status.APPROXIMATE, "1/0" to MathResult.Status.UNDEFINED,
                "sqrt(-1)" to MathResult.Status.UNDEFINED, "unknown(x)" to MathResult.Status.UNSUPPORTED,
                "(x^2-1)/(x-1)" to MathResult.Status.UNEVALUATED)
            var generation = 0L
            for ((input, expected) in cases) {
                client.send(++generation, input)
                val result = client.await(generation)
                assertEquals(input, expected, result.status)
                assertEquals(7L, result.revision)
                assertEquals(CurveBatch.hashExpression(input), result.inputHash)
                if (expected == MathResult.Status.UNEVALUATED) assertTrue(result.value.toString().contains("POWER"))
            }
            client.send(++generation, "1/2", 0)
            assertEquals(MathResult.Status.TIMEOUT, client.await(generation).status)
            client.send(++generation, "1/2")
            assertEquals(MathValue.rational("1", "2"), client.await(generation).value)
        }
    }

    @Test fun exactLaneSurvivesPlotCancellationAndRejectsInvalidFdWithoutLeaking() {
        ExactClient().use { client ->
            val fds = File("/proc/self/fd").list()!!.size
            client.send(1, "sqrt(8)")
            client.remote.cancel(client.id, 1000)
            assertEquals(MathResult.Status.EXACT, client.await(1).status)
            repeat(60) { client.send(it + 2L, "sin(Pi/6)") }
            client.remote.cancelExact(client.id, 62)
            client.send(63, "9007199254740993+1")
            assertEquals(MathValue.integer("9007199254740994"), client.await(63).value)
            val pipe = ParcelFileDescriptor.createPipe()
            pipe[0].close(); pipe[1].use { client.remote.evaluateExact(client.id, 64, 7, "1/2", 2000, it) }
            assertTrue(client.errors.poll(15, TimeUnit.SECONDS)!!.contains("regular host file"))
            client.send(65, "1/2")
            assertEquals(MathValue.rational("1", "2"), client.await(65).value)
            client.clearOutputs()
            assertTrue("FD growth", File("/proc/self/fd").list()!!.size <= fds + 8)
        }
    }

    @Test fun inputReplacementAndOfflineSaveNeverPublishStaleExactCache() {
        launch(); change("1/3+1/6")
        val old = state().document.calculation
        scenario!!.onActivity { it.model.changeExpression("sqrt(8)"); it.model.changeExpression("9007199254740993+1") }
        waitFor { !state().exactComputing && !state().exactStale }
        assertEquals(integer("9007199254740994"), state().document.calculation!!.value)
        scenario!!.onActivity { it.model.save() }
        waitFor { !state().saving && !state().dirty }
        val pid = state().pluginPid
        device.executeShellCommand("am force-stop --user 0 ${MathPluginConfig.PLUGIN_PACKAGE}")
        waitFor { !state().ready && state().exactStale }
        assertNotEquals(old, state().document.calculation)
        scenario!!.onActivity { it.model.changeExpression("unknown(x)"); it.model.save() }
        waitFor { !state().saving && !state().dirty }
        val stored = requireNotNull(model).store.snapshot()
        assertEquals("unknown(x)", stored.document.expression)
        assertNull(stored.document.calculation)
        closeActivity(); launch(false)
        assertTrue(state().pluginPid != pid)
        assertEquals("unknown(x)", state().document.expression)
        assertEquals(MathCalculationStatus.UNSUPPORTED, state().document.calculation!!.status)
        assertFalse(state().dirty)
    }

    @Test fun offlineReopenShowsStoredExactAsStaleWithoutChangingInputOrBlockingSave() {
        launch(); change("sqrt(8)")
        scenario!!.onActivity { it.model.save() }
        waitFor { !state().saving && !state().dirty }
        val saved = state().document
        closeActivity()
        scenario = ActivityScenario.launch(Intent(context, MathPluginPocActivity::class.java).putExtra("protocolMajor", 99))
        scenario!!.onActivity { model = it.model }
        waitFor { state().hasDocument && state().status.contains("协议不兼容") }
        assertEquals(saved, state().document)
        assertTrue(state().exactStale)
        assertFalse(state().ready)
        assertTrue(device.findObject(By.desc("exact-result")).text.contains("旧结果"))
        scenario!!.onActivity { it.model.toggleWidth(); it.model.save() }
        waitFor { !state().saving && !state().dirty }
        assertEquals(saved.calculation!!.value, state().document.calculation!!.value)
        assertEquals(saved.expression, state().document.expression)
        assertEquals(saved.expressionId, state().document.expressionId)
        assertEquals(state().revision, requireNotNull(model).store.snapshot().document.calculation!!.revision)
    }

    private fun purpleWidth(bitmap: Bitmap, top: Int, bottom: Int): Int {
        var left = bitmap.width; var right = -1
        for (y in top until bottom) for (x in 0 until bitmap.width) {
            val color = bitmap.getPixel(x, y)
            if (Color.red(color) in 60..180 && Color.green(color) < 100 && Color.blue(color) > Color.red(color) * 1.1) {
                left = minOf(left, x); right = maxOf(right, x)
            }
        }
        return right - left
    }
    private fun purplePixels(bitmap: Bitmap, top: Int = 0, bottom: Int = bitmap.height): Int {
        val pixels = IntArray(bitmap.width * (bottom - top))
        bitmap.getPixels(pixels, 0, bitmap.width, 0, top, bitmap.width, bottom - top)
        return pixels.count { Color.red(it) in 60..180 && Color.green(it) < 100 && Color.blue(it) > Color.red(it) * 1.1 }
    }
    private inner class ExactClient : AutoCloseable {
        val id = UUID.randomUUID().toString()
        val remote: IMathPlugin
        private var binder: IBinder? = null
        private val connected = CountDownLatch(1)
        private val opened = CountDownLatch(1)
        private val results = LinkedBlockingQueue<Pair<Long, MathResult>>()
        val errors = LinkedBlockingQueue<String>()
        private val outputs = ConcurrentHashMap<Long, File>()
        private val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) { binder = service; connected.countDown() }
            override fun onServiceDisconnected(name: ComponentName) {}
        }
        private val events = object : IMathEvents.Stub() {
            override fun onOpened(id: String, pid: Int, engine: String) { opened.countDown() }
            override fun onEvaluated(id: String, generation: Long, error: String) {}
            override fun onError(id: String, code: String, message: String) { errors.add("$code: $message") }
            override fun onExactEvaluated(id: String, generation: Long, error: String) {
                val file = outputs.remove(generation)
                if (error.isNotEmpty()) errors.add(error)
                else if (file != null) runCatching { file.inputStream().use(MathResult::read) }
                    .onSuccess { results.add(generation to it) }.onFailure { errors.add(it.toString()) }
                file?.delete()
            }
        }
        init {
            assertTrue(context.bindService(Intent().setComponent(ComponentName(MathPluginConfig.PLUGIN_PACKAGE, MathPluginConfig.SERVICE))
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES), connection, Context.BIND_AUTO_CREATE))
            assertTrue(connected.await(10, TimeUnit.SECONDS))
            remote = MathPluginConfig.connect(requireNotNull(binder)); remote.openSession(id, events)
            assertTrue(opened.await(10, TimeUnit.SECONDS))
        }
        fun send(generation: Long, input: String, budget: Int = 2000) {
            val file = File.createTempFile("test-exact-", ".bin", context.cacheDir)
            outputs[generation] = file
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_WRITE_ONLY).use { remote.evaluateExact(id, generation, 7, input, budget, it) }
        }
        fun await(generation: Long): MathResult {
            val end = SystemClock.uptimeMillis() + 20_000
            while (SystemClock.uptimeMillis() < end) {
                val result = results.poll(100, TimeUnit.MILLISECONDS)
                if (result?.first == generation) return result.second
                check(errors.isEmpty()) { errors.peek() }
            }
            error("No exact result for $generation")
        }
        fun clearOutputs() { outputs.values.forEach(File::delete); outputs.clear() }
        override fun close() { runCatching { remote.closeSession(id) }; clearOutputs(); context.unbindService(connection) }
    }
}
