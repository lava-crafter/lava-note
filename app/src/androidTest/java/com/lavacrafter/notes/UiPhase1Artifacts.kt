// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.File

internal fun captureUiPhase1Screenshot(name: String) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "ui-phase1")
    check(directory.isDirectory || directory.mkdirs())
    check(UiDevice.getInstance(instrumentation).takeScreenshot(File(directory, "$name.png")))
}
