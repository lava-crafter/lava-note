// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.*
import com.lavacrafter.notes.math.compute.MathInputClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * Math widgets placed directly on a note page (not embeds) get exact values on the real Canvas:
 * the page computes them in the plugin once loaded and saves them with the page.
 */
@LargeTest
class MainActivityMathExactCanvasE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun notePageWidgetsAreGivenExactValuesAndSaved() {
        val fixture = DeviceTestFixture()
        val testId = "MATH-EXACT-CANVAS-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math exact canvas note")
        val repository = NoteContentRepository(context, StrokeManager())
        val pageId = runBlocking { repository.loadNote(noteId, DEFAULT_NOTE_BRANCH_ID) }.pageContents.first().pageId

        val raws = listOf("1/3+1/6", "pi", "sqrt(8)", "0")
        val calculations = runBlocking { MathInputClient(context).evaluate(raws, 0) }
        val typed = raws.zip(calculations).associate { (raw, c) -> raw to MathScalarInput(raw, c.approximation!!.toDouble(), c.json().toString()) }
        fun onNotePage(widget: MathWidget, id: Long, top: Float) = widget.copy(id = id, storageRole = MathWidgetStorageRole.NOTE_PAGE,
            notePageId = pageId, pageIndex = notePageIndexToStoredMathPageIndex(0), bounds = RectF(80f, top, 480f, top + 400f),
            contentViewport = RectF(-4f, -4f, 4f, 4f), measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON)
        val point = onNotePage(buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0),
            point = MathPoint(typed.getValue("1/3+1/6").projection, typed.getValue("pi").projection), label = "A",
            scalarInputs = mapOf("pointX" to typed.getValue("1/3+1/6"), "pointY" to typed.getValue("pi"))), emptyList(),
            solver = PureGeometryOnly).single(), 7_001, 80f)
        val circle = onNotePage(buildMathWidgetsFromRequest(MathEditorRequest(MathEditorOperation.CIRCLE, MathPoint(0.0, 0.0),
            circleCenter = MathPoint(0.0, 0.0), circleRadius = typed.getValue("sqrt(8)").projection, label = "C",
            scalarInputs = mapOf("circleRadius" to typed.getValue("sqrt(8)"), "circleCenterX" to typed.getValue("0"),
                "circleCenterY" to typed.getValue("0"))), emptyList(), solver = PureGeometryOnly).single(), 7_002, 500f)
        runBlocking { repository.saveMathWidgetsForPages(noteId, DEFAULT_NOTE_BRANCH_ID, setOf(pageId), listOf(point, circle)) }
        fun stored() = runBlocking { NoteContentRepository(context, StrokeManager()).loadMathWidgets(noteId, DEFAULT_NOTE_BRANCH_ID) }
            .associateBy { it.id }
        assertNull(stored().getValue(7_002).geoObjects.single().exactValue("area"))

        openNote(noteId)
        composeRule.waitUntil(30_000L) {
            stored()[7_002]?.geoObjects?.single()?.exactValue("area")?.exactDisplayText() == "8π"
        }
        val saved = stored()
        val shownPoint = saved.getValue(7_001).geoObjects.single()
        assertEquals("1/2", shownPoint.fieldLabelText("x", 0.5, 4))
        assertEquals("π", shownPoint.fieldLabelText("y", Math.PI, 4))
        val shownCircle = saved.getValue(7_002).geoObjects.single()
        assertEquals("2√2", shownCircle.fieldLabelText("radius", Math.sqrt(8.0), 4))
        assertEquals("4√2", shownCircle.exactValue("diameter")!!.exactDisplayText())
        // Caches are not edits: the geometry and typed inputs are exactly what was stored.
        assertEquals(point.geoObjects.single().exactFieldValue("x"), shownPoint.exactFieldValue("x"))
        assertEquals(point.dependency, saved.getValue(7_001).dependency)

        composeRule.waitForIdle()
        Thread.sleep(500L)
        val out = File(context.getExternalFilesDir(null), "math-exact-canvas").apply { mkdirs() }
        val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()!!
        try { File(out, "canvas.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } } finally { image.recycle() }
    }

    private fun openNote(noteId: Long) {
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(context.getString(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }
    }
}
