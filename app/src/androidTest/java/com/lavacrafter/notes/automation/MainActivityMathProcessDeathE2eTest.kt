// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.GeoObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

private const val TITLE = "Math process death"

/**
 * C3-3: the host process dies while the math page is saving an edit, and a new process recovers.
 * Run as `!…#killWhileSaving`, then `…#reopenAfterProcessDeath` (tools/device-test/run_e2e.py
 * group :recovery): the first saves A = 1/5, confirms A = 1/9 and kills its own process without
 * waiting for that save; the second, in a new process, finds A as one complete state (1/5 or 1/9,
 * typed input and exact value agreeing), reopens it through the library and edits it again.
 */
@LargeTest
class MainActivityMathProcessDeathE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-c3-process-death")

    /** Survives the step boundary (the runner clears files/e2e before each step). */
    private fun MathE2eDriver.marker() = File(context.filesDir, "math-c3-process-death.txt")

    @Test fun killWhileSaving() = with(driver) {
        val fixture = DeviceTestFixture()
        val s = seedNoteWithPoint(fixture, "MATH-C3-DEATH-01", TITLE, "1/3", "1/2")
        marker().writeText("${s.noteId} ${s.page.workspaceId} ${s.page.workspacePageId}")
        openNote(s.noteId)
        openMathWorkspaceFromCanvasMenu()
        editPoint(s.a, R.string.math_x, "1/5")
        waitSourceX(s, "1/5")
        waitKeyboardClosed()
        editPoint(source(s), R.string.math_x, "1/9")
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    @Test fun reopenAfterProcessDeath() = with(driver) {
        val (noteId, workspaceId, pageId) = marker().readText().trim().split(" ").map(String::toLong)
        fun a() = runBlocking { NoteContentRepository(context, StrokeManager()).loadMathWorkspaceWidgets(noteId, workspaceId, pageId) }.single()
        val recovered = a()
        val x = recovered.pointExact("x")
        val raw = (recovered.geoObjects.single() as GeoObject.Point).metadata?.scalarInputs?.get("x")?.raw
            ?: recovered.dependency?.scalarInputs?.get("pointX")?.raw
        File(out, "recovered.txt").writeText("x=$x raw=$raw")
        assertTrue("A is one complete saved state: x=$x raw=$raw", x in setOf("1/5", "1/9"))
        assertEquals(x, raw)
        assertEquals("1/2", recovered.pointExact("y"))

        val s = SeededSource(noteId, runBlocking { NoteContentRepository(context, StrokeManager()).ensureDefaultMathWorkspacePage(noteId) }!!, recovered)
        openNote(noteId)
        openMathWorkspaceFromCanvasMenu()
        editPoint(recovered, R.string.math_x, "1/11")
        waitSourceX(s, "1/11")
        screenshot("recovered-and-edited.png")
    }
}
