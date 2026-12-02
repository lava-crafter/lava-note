// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.pluginpoc

import android.content.Intent
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.lavacrafter.notes.math.compute.MathComputeConfig
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * P8-2: the installed math plugin's own screen states its license (GPL-3.0, Symja LGPL-3.0), the
 * source repositories and the exact commits the build came from, and opens the third-party notices
 * it ships.
 */
@RunWith(AndroidJUnit4::class)
class MathPluginLicenseScreenDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val out by lazy { File(context.getExternalFilesDir(null), "e2e/math-plugin-license").apply { mkdirs() } }

    private fun screenshot(name: String) {
        val image = instrumentation.uiAutomation.takeScreenshot() ?: return
        try { File(out, name).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } } finally { image.recycle() }
    }

    @Test fun licenseSourceAndNoticesAreShown() {
        val launch = context.packageManager.getLaunchIntentForPackage(MathComputeConfig.PLUGIN_PACKAGE)
        assertNotNull("the math plugin is not installed", launch)
        context.startActivity(launch!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val pkg = MathComputeConfig.PLUGIN_PACKAGE
        val statement = device.wait(Until.findObject(By.pkg(pkg).textContains("GPL-3.0-only")), 10_000)
        assertNotNull("license statement", statement)
        val text = statement.text
        listOf("LGPL-3.0", "https://github.com/Eric-1029/lava_math_plugin", "https://github.com/Eric-1029/lava_plugin_api").forEach {
            assert(it in text) { "missing $it in: $text" }
        }
        // Both commits are real hashes, not "unknown".
        assertFalse(text, "unknown" in text)
        assert(Regex("提交 [0-9a-f]{12}").findAll(text).count() == 2) { text }
        screenshot("1-plugin-screen.png")

        device.wait(Until.findObject(By.pkg(pkg).text("第三方声明")), 5_000)!!.click()
        assertNotNull("notices", device.wait(Until.findObject(By.pkg(pkg).textContains("Lava Math plugin — third-party notices")), 10_000))
        device.waitForIdle(); android.os.SystemClock.sleep(800)
        screenshot("2-notices.png")
        device.wait(Until.findObject(By.pkg(pkg).text("返回")), 10_000)!!.click()
        device.wait(Until.findObject(By.pkg(pkg).text("GPL-3.0")), 5_000)!!.click()
        assertNotNull("GPL text", device.wait(Until.findObject(By.pkg(pkg).textContains("GNU GENERAL PUBLIC LICENSE")), 10_000))
        device.pressBack()
    }
}
