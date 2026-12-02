// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.File

internal fun prepareUiPhase2Orientation() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val device = UiDevice.getInstance(instrumentation)
    when (InstrumentationRegistry.getArguments().getString("uiPhase2Orientation")) {
        "landscape" -> device.setOrientationLeft()
        "portrait" -> device.setOrientationNatural()
        else -> return
    }
    instrumentation.waitForIdleSync()
}

internal fun assertUiPhase2Orientation() {
    val expected = when (InstrumentationRegistry.getArguments().getString("uiPhase2Orientation")) {
        "landscape" -> android.content.res.Configuration.ORIENTATION_LANDSCAPE
        "portrait" -> android.content.res.Configuration.ORIENTATION_PORTRAIT
        else -> return
    }
    org.junit.Assert.assertEquals("Test orientation", expected,
        InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.orientation)
}

internal fun captureUiPhase2Screenshot(name: String) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "ui-phase2")
    check(directory.isDirectory || directory.mkdirs())
    check(UiDevice.getInstance(instrumentation).takeScreenshot(File(directory, "$name.png")))
}
