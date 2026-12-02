// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.clipboard

import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClipboardOriginalRestartAssertTest {
    @Test fun startupRemovesOrphansFromPreviousProcessWithoutAnotherCopy() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("clipboardRestartAssert") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val marker = File(context.filesDir, "test-artifacts/clipboard-restart.json")
        assertTrue("prepare phase must have persisted its marker", marker.isFile)
        val prepared = JSONObject(marker.readText())
        assertNotEquals("verification must run in a different process", prepared.getInt("pid"), Process.myPid())
        assertFalse(File(prepared.getString("original")).exists())
        assertFalse(File(prepared.getString("legacy")).exists())
        assertTrue(File(context.noBackupFilesDir, "canvas_clipboard").listFiles().isNullOrEmpty())
        assertTrue(File(context.filesDir, "canvas_clipboard").listFiles().isNullOrEmpty())
        assertTrue("startup cleanup must leave the system clipboard snapshot intact",
            File(context.cacheDir, "canvas_clipboard").listFiles().orEmpty().any { it.length() > 0 })
        println("CLIPBOARD_RESTART_CLEANED pid=${Process.myPid()} previousPid=${prepared.getInt("pid")}")
    }
}
