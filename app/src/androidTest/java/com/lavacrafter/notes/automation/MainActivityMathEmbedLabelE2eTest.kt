// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.RectF
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.GraphOrientation
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathMeasurementDisplayMode
import com.lavacrafter.notes.math.MathPoint
import com.lavacrafter.notes.math.ParsedGraphInput
import com.lavacrafter.notes.math.PreparedGraphInput
import com.lavacrafter.notes.math.PureGeometryOnly
import com.lavacrafter.notes.math.buildMathWidgetsFromRequest
import com.lavacrafter.notes.math.normalizeMathWorkspaceWidget
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * P8-4 (user feedback): a function embedded in a note through the math page's Embed selection keeps
 * its equation label inside the embed; the label used to be placed against the whole canvas and
 * spilled over the note.
 */
@LargeTest
class MainActivityMathEmbedLabelE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-embed-label")

    @Test fun anEmbeddedFunctionsLabelStaysInsideTheEmbed() = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-EMBED-LABEL-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math embed label")
        val repository = NoteContentRepository(context, StrokeManager())
        val page = runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }!!
        // A long equation: its label is wider than the small embed made below.
        val input = "y=\\frac{x^2}{4}+\\sin(3x)-\\frac{1}{2}"
        val request = MathEditorRequest(MathEditorOperation.FUNCTION, MathPoint(0.0, 0.0), expression = input,
            preparedGraph = PreparedGraphInput(input, "x", ParsedGraphInput(input.substringAfter("="), "x", GraphOrientation.Y_OF_X)))
        val function = normalizeMathWorkspaceWidget(buildMathWidgetsFromRequest(request, emptyList(), solver = PureGeometryOnly).single())
            .copy(id = 1L, workspaceId = page.workspaceId, workspacePageId = page.workspacePageId, measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON)
        runBlocking { repository.saveMathWorkspaceContent(noteId, page.workspaceId, page.workspacePageId, listOf(function)) }

        openNote(noteId)
        openMathWorkspaceFromCanvasMenu()
        compose.waitUntil(30_000) { runCatching { equationLabels().isNotEmpty() }.getOrDefault(false) }
        screenshot("1-page.png")
        clickText(R.string.math_toolbar_embed)
        drag(listOf(screenOf(function, -1.0, 1.0), screenOf(function, 1.0, -1.0)))
        waitEnabled(R.string.math_confirm)
        clickText(R.string.math_confirm)
        waitCanvas()
        compose.waitUntil(30_000) { runCatching { fixture.mathWidgets(noteId).size == 1 }.getOrDefault(false) }
        val embed = fixture.mathWidgets(noteId).single()
        compose.waitUntil(30_000) { runCatching { canvasWidgetScreenBounds(embed.id).width() > 0f && drawnLabelBoxesOnScreen().isNotEmpty() }.getOrDefault(false) }
        android.os.SystemClock.sleep(1_000)
        screenshot("2-embed.png")
        val bounds = canvasWidgetScreenBounds(embed.id)
        val labels = drawnLabelBoxesOnScreen()
        java.io.File(out, "labels.txt").writeText("embed ${bounds.toShortString()}\n" + labels.joinToString("\n") { "${it.first} ${it.second.toShortString()}" })
        val outside = labels.filterNot { (_, box) -> RectF(bounds).apply { inset(-1f, -1f) }.contains(box) }
        assertTrue("labels outside the embed ${bounds.toShortString()}: ${outside.map { "${it.first} ${it.second.toShortString()}" }}", outside.isEmpty())
    }
}
