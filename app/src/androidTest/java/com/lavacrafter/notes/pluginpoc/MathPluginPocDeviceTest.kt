// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.pluginpoc

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Process
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.lavacrafter.plugin.api.PeerIdentity
import com.lavacrafter.plugin.math.MathProtocol
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MathPluginPocDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private var scenario: ActivityScenario<MathPluginPocActivity>? = null
    private var model: MathPluginPocViewModel? = null

    @Before fun prepare() {
        device.wakeUp()
        File(context.filesDir, "plugin-poc").deleteRecursively()
    }
    @After fun close() { scenario?.close(); model?.storageClosed?.get(10, TimeUnit.SECONDS) }

    @Test fun hostEditorUsesPluginSamplesAndSurvivesSaveResizeRecreateAndCrash() {
        launch()
        waitUntil { state().ready }
        assertTrue(state().pluginPid > 0 && state().pluginPid != Process.myPid())
        val formula = formula()
        formula.click()
        waitUntil {
            var visible = false
            scenario!!.onActivity {
                visible = ViewCompat.getRootWindowInsets(it.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
            }
            visible
        }
        formula.text = "x*x-"
        device.pressKeyCode(KeyEvent.KEYCODE_MOVE_END)
        device.pressKeyCode(KeyEvent.KEYCODE_2)
        waitUntil { formula().text.orEmpty().contains("x*x-2") }
        device.pressBack()
        device.waitForIdle(2_000)
        waitUntil { !state().computing && !state().stale && state().samples.size >= 201 }
        assertEquals(-2.0, state().samples.minBy { kotlin.math.abs(it.x) }.y, .05)
        formula().text = "unknown(x)"
        waitUntil { !state().computing && state().status.contains("计算失败") && state().samples.isEmpty() }
        val computations = state().evaluationCount
        scenario!!.onActivity {
            repeat(20) { index -> it.model.changeExpression(if (index % 2 == 0) "cos(x)" else "x*x-2") }
        }
        waitUntil { !state().computing && !state().stale && state().samples.size >= 201 }
        assertEquals(computations, state().evaluationCount)
        assertEquals(-2.0, state().samples.minBy { kotlin.math.abs(it.x) }.y, .05)
        button("工具").click()
        assertNotNull(device.wait(Until.findObject(By.text("cos(x)")), 5_000))
        button("收起工具").click()
        val graph = requireNotNull(device.wait(Until.findObject(By.desc("math-graph")), 5_000)).visibleBounds
        val evaluationCount = state().evaluationCount
        val x = graph.left + graph.width() * .6f
        val y = graph.centerY() - graph.width() * .1f
        assertTrue(device.swipe(x.toInt(), y.toInt(), (x + graph.width() * .1f).toInt(), y.toInt(), 20))
        waitUntil { pointX() > 1.15 }
        val fingerX = pointX()
        val stylusX = graph.left + graph.width() * (.5f + fingerX.toFloat() / 10f)
        stylusDrag(stylusX, y, stylusX + graph.width() * .08f, y)
        waitUntil { pointX() > fingerX + .1 && device.findObject(By.desc("point-state"))?.text.orEmpty().contains("Stylus") }
        assertEquals(evaluationCount, state().evaluationCount)
        button("保存到宿主").click()
        waitUntil { state().revision == 1L && !state().saving }
        val saved = snapshot()
        assertEquals("x*x-2", saved.document.expression)
        assertTrue(saved.document.pointX > fingerX + .1)

        val width = requireNotNull(device.findObject(By.desc("math-graph"))).visibleBounds.width()
        button("宽度").click()
        waitUntil { device.findObject(By.desc("math-graph"))?.visibleBounds?.width()?.let { it != width } == true }
        button("显示/隐藏").click()
        waitUntil { !device.hasObject(By.desc("math-graph")) }
        assertTrue(state().ready)
        button("显示/隐藏").click()
        waitUntil { device.hasObject(By.desc("math-graph")) }
        scenario!!.recreate()
        waitUntil { state().ready && formula().text.orEmpty().contains("x*x-2") }
        scenario!!.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        waitUntil { context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE && state().ready }
        scenario!!.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        waitUntil { context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT && state().ready }
        device.pressHome()
        context.startActivity(Intent(context, MathPluginPocActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        waitUntil { state().ready && device.hasObject(By.desc("formula-input")) }
        val oldPid = state().pluginPid
        device.executeShellCommand("am force-stop --user 0 ${MathPluginConfig.PLUGIN_PACKAGE}")
        waitUntil { !state().ready && state().status.contains("断开") }
        button("宽度").click()
        button("重连").click()
        waitUntil { state().ready && state().pluginPid != oldPid }
        assertTrue(formula().text.orEmpty().contains("x*x-2"))
        assertEquals(1L, state().revision)
        formula().text = "x+1"
        button("关闭").click()
        waitUntil { scenario!!.state == androidx.lifecycle.Lifecycle.State.DESTROYED }
        scenario = null
        assertEquals("x+1", snapshot().document.expression)
        launch()
        waitUntil { state().ready }
        assertTrue(formula().text.orEmpty().contains("x+1"))
        assertEquals(2L, state().revision)
    }

    @Test fun incompatibleProtocolStillAllowsIndependentHostSave() {
        launch(99)
        waitUntil { state().status.contains("协议不兼容") }
        assertFalse(state().ready)
        assertTrue(state().hasDocument)
        formula().text = "x+33"
        button("保存到宿主").click()
        waitUntil { state().revision == 1L && !state().saving }
        assertEquals("x+33", snapshot().document.expression)
        assertNotNull(snapshot().source)
    }

    @Test fun disconnectedClosePublishesHostSourceAndRestoresIt() {
        launch()
        waitUntil { state().ready }
        formula().text = "x+2"
        button("保存到宿主").click()
        waitUntil { state().revision == 1L && !state().saving }
        val formal = snapshot().source
        device.executeShellCommand("am force-stop --user 0 ${MathPluginConfig.PLUGIN_PACKAGE}")
        waitUntil { !state().ready }
        formula().text = "x+9"
        button("关闭").click()
        waitUntil { scenario!!.state == androidx.lifecycle.Lifecycle.State.DESTROYED }
        scenario = null
        assertFalse(formal!!.contentEquals(snapshot().source!!))
        assertEquals(2L, snapshot().revision)
        assertFalse(snapshot().dirty)
        launch()
        waitUntil { state().ready }
        assertEquals("x+9", state().document.expression)
        assertFalse(state().dirty)
        button("保存到宿主").click()
        waitUntil { state().revision == 3L && !state().saving }
        assertFalse(snapshot().dirty)
    }

    @Test fun wrongSignatureAndWrongCallingUidAreRejected() {
        val signature = assertThrows(SecurityException::class.java) { PeerIdentity.requireTrustedPackage(context, "android") }
        assertTrue(signature.message.orEmpty().contains("signature"))
        val uid = assertThrows(SecurityException::class.java) { PeerIdentity.requireCaller(context, MathPluginConfig.PLUGIN_PACKAGE) }
        assertTrue(uid.message.orEmpty().contains("caller UID"))
    }

    @Test fun lateSaveDoesNotOverwriteNewInputOrCloseTheEditor() {
        launch()
        waitUntil { state().ready }
        formula().text = "x*x-2"
        waitUntil { !state().computing && state().samples.isNotEmpty() }
        lateinit var store: PocDocumentStore
        scenario!!.onActivity { store = it.model.store }
        synchronized(store) {
            button("关闭").click()
            waitUntil { state().saving }
            device.executeShellCommand("am force-stop --user 0 ${MathPluginConfig.PLUGIN_PACKAGE}")
            waitUntil { !state().ready }
            assertTrue(state().saving)
            formula().text = "x+7"
            assertEquals("x+7", state().document.expression)
        }
        waitUntil { !state().saving && state().revision == 1L }
        val source = requireNotNull(snapshot().source)
        val envelope = com.lavacrafter.notes.data.plugins.DocumentEnvelope.decode(source)
        val objects = org.json.JSONObject(envelope.payload.toString(Charsets.UTF_8)).getJSONArray("objects")
        assertEquals("x*x-2", objects.getJSONObject(0).getString("input"))
        assertEquals("x+7", snapshot().document.expression)
        assertEquals("x+7", state().document.expression)
        assertTrue(state().dirty)
        assertFalse(state().closed)
    }

    private fun snapshot() = PocDocumentStore(context).use { it.snapshot() }

    private fun launch(major: Int = MathProtocol.MAJOR) {
        model?.storageClosed?.get(10, TimeUnit.SECONDS)
        scenario = ActivityScenario.launch(Intent(context, MathPluginPocActivity::class.java).putExtra("protocolMajor", major))
        scenario!!.onActivity { model = it.model }
    }
    private fun state(): PocHostState {
        var value: PocHostState? = null
        scenario!!.onActivity { value = it.model.state.value }
        return requireNotNull(value)
    }
    private fun formula(): UiObject2 {
        return requireNotNull(device.wait(Until.findObject(By.desc("formula-input")), 5_000)) {
            "Formula input missing; foreground=${device.currentPackageName}"
        }
    }
    private fun button(text: String): UiObject2 = requireNotNull(device.wait(Until.findObject(By.text(text)), 5_000))
    private fun pointX(): Double = Regex("点 \\(([-0-9.]+),")
        .find(device.findObject(By.desc("point-state"))?.text.orEmpty())!!.groupValues[1].toDouble()
    private fun waitUntil(timeout: Long = 15_000, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeout
        while (SystemClock.uptimeMillis() < end) {
            if (runCatching(condition).getOrDefault(false)) return
            SystemClock.sleep(100)
        }
        val root = File(context.getExternalFilesDir(null), "plugin-poc-test").apply { mkdirs() }
        device.takeScreenshot(File(root, "failure.png"))
        device.dumpWindowHierarchy(File(root, "failure.xml"))
        fail("Timed out waiting for PoC state; foreground=${device.currentPackageName}")
    }
    private fun stylusDrag(x: Float, y: Float, endX: Float, endY: Float) {
        val down = SystemClock.uptimeMillis()
        val properties = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        for (step in 0..12) {
            val fraction = step / 12f
            val coords = arrayOf(MotionEvent.PointerCoords().apply {
                this.x = x + (endX - x) * fraction; this.y = y + (endY - y) * fraction
                pressure = if (step == 12) 0f else .6f; size = 1f
            })
            val action = when (step) { 0 -> MotionEvent.ACTION_DOWN; 12 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, properties, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
            try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
            finally { event.recycle() }
            SystemClock.sleep(16)
        }
    }
}
