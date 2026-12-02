// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.pluginpoc

import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.runBlocking
import com.lavacrafter.notes.math.compute.MathInputClient

@RunWith(AndroidJUnit4::class)
class MathPluginAbsentDeviceTest {
    @Test fun uninstalledPluginDoesNotPreventHostSaveReopenOrLayoutPersistence() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        assertThrows(PackageManager.NameNotFoundException::class.java) {
            context.packageManager.getPackageInfo(MathPluginConfig.PLUGIN_PACKAGE, 0)
        }
        runBlocking {
            try {
                MathInputClient(context).evaluate(listOf("1/2"), 7)
                fail("Main compute client must report the missing peer")
            } catch (_: SecurityException) { }
        }
        assertTrue(File(context.cacheDir, "math-compute").listFiles().orEmpty().none { it.name.endsWith(".pending") })
        File(context.filesDir, "plugin-poc").deleteRecursively()
        var doc: com.lavacrafter.notes.data.math.MathDocument? = null
        repeat(2) { index ->
            lateinit var model: MathPluginPocViewModel
            ActivityScenario.launch<MathPluginPocActivity>(Intent(context, MathPluginPocActivity::class.java)).use { scenario ->
                scenario.onActivity { model = it.model }
                val end = SystemClock.uptimeMillis() + 10_000
                while (!model.state.value.hasDocument && SystemClock.uptimeMillis() < end) SystemClock.sleep(50)
                assertTrue(model.state.value.hasDocument)
                assertFalse(model.state.value.ready)
                if (index == 0) {
                    device.wait(Until.findObject(By.desc("formula-input")), 5_000)!!.text = "1/3 + 1/6"
                    scenario.onActivity { it.model.movePoint(2.5, -3.0, "offline"); it.model.toggleWidth(); it.model.toggleGraph() }
                } else assertEquals(doc, model.state.value.document)
                val base = model.state.value.revision
                scenario.onActivity { it.model.save() }
                val saved = SystemClock.uptimeMillis() + 10_000
                while ((model.state.value.revision <= base || model.state.value.saving) && SystemClock.uptimeMillis() < saved) SystemClock.sleep(50)
                assertEquals(base + 1, model.state.value.revision)
                assertFalse(model.state.value.saving)
                doc = model.state.value.document
                assertTrue(doc!!.narrow); assertFalse(doc!!.graphVisible)
                assertEquals(2.5, doc!!.pointX, 0.0)
                assertEquals(-3.0, doc!!.pointY, 0.0)
            }
            model.storageClosed.get(10, TimeUnit.SECONDS)
        }
    }
}
