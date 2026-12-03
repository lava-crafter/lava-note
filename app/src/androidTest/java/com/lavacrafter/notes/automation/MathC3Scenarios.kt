// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.test.onNodeWithTag
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.MathWorkspacePageData
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.math.MathCalculationStatus
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathMeasurementDisplayMode
import com.lavacrafter.notes.math.MathPoint
import com.lavacrafter.notes.math.MathScalarInput
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.PureGeometryOnly
import com.lavacrafter.notes.math.buildMathWidgetsFromRequest
import com.lavacrafter.notes.math.compute.MathInputClient
import com.lavacrafter.notes.math.exactDisplayText
import com.lavacrafter.notes.math.exactValue
import com.lavacrafter.notes.math.normalizeMathWorkspaceWidget
import kotlinx.coroutines.runBlocking

/** Shared set-up of the math production-entry tests: a note whose math page holds one point A. */
class SeededSource(val noteId: Long, val page: MathWorkspacePageData, val a: MathWidget)

fun GeoObject.exactText(key: String): String? =
    exactValue(key)?.takeIf { it.status == MathCalculationStatus.EXACT }?.exactDisplayText()

fun MathWidget.pointExact(key: String): String? = (geoObjects.singleOrNull() as? GeoObject.Point)?.exactText(key)

/**
 * A note with point A on its default math page. With [typed], the coordinates are stored as typed
 * input evaluated by the plugin (as the form stores them); without, as plain numbers (no plugin needed).
 */
fun MathE2eDriver.seedNoteWithPoint(
    fixture: DeviceTestFixture, testId: String, title: String, x: String, y: String, typed: Boolean = true,
): SeededSource {
    fixture.reset(TestRun.runId, testId)
    val noteId = fixture.seedNote(TestRun.runId, testId, title)
    val repository = NoteContentRepository(context, StrokeManager())
    val page = runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }!!
    val inputs = if (typed) {
        val calculations = runBlocking { MathInputClient(context).evaluate(listOf(x, y), 0) }
        listOf(x, y).zip(calculations).map { (raw, c) -> MathScalarInput(raw, c.approximation!!.toDouble(), c.json().toString()) }
    } else null
    val point = MathPoint(inputs?.get(0)?.projection ?: x.toDouble(), inputs?.get(1)?.projection ?: y.toDouble())
    val request = MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0), point = point, label = "A",
        scalarInputs = inputs?.let { mapOf("pointX" to it[0], "pointY" to it[1]) } ?: emptyMap())
    val a = normalizeMathWorkspaceWidget(buildMathWidgetsFromRequest(request, emptyList(), solver = PureGeometryOnly).single())
        .copy(id = 1, workspaceId = page.workspaceId, workspacePageId = page.workspacePageId,
            measurementDisplayMode = MathMeasurementDisplayMode.ALWAYS_ON)
    runBlocking { repository.saveMathWorkspaceContent(noteId, page.workspaceId, page.workspacePageId, listOf(a)) }
    return SeededSource(noteId, page, a)
}

fun MathE2eDriver.source(s: SeededSource, noteId: Long = s.noteId): MathWidget = runBlocking {
    NoteContentRepository(context, StrokeManager()).loadMathWorkspaceWidgets(noteId, s.page.workspaceId, s.page.workspacePageId)
}.single { it.id == s.a.id }

fun MathE2eDriver.waitSourceX(s: SeededSource, x: String, noteId: Long = s.noteId, timeoutMs: Long = 30_000) =
    composeRule.waitUntil(timeoutMs) { runCatching { source(s, noteId).pointExact("x") == x }.getOrDefault(false) }

/** From the canvas: math page (canvas menu), Embed selection around A, Confirm; returns the placed embed. */
fun MathE2eDriver.embedFromMathPage(fixture: DeviceTestFixture, s: SeededSource): MathWidget {
    val before = fixture.mathWidgets(s.noteId).map { it.id }.toSet()
    openMathWorkspaceFromCanvasMenu()
    val a = settledScreenOf(s.a)
    clickText(R.string.math_toolbar_embed)
    val span = screenOf(s.a, pointOf(s.a).x + 1.5, pointOf(s.a).y - 1.5) - a
    drag(listOf(a - span, a + span))
    waitEnabled(R.string.math_confirm)
    clickText(R.string.math_confirm)
    waitCanvas()
    composeRule.waitUntil(30_000) { runCatching { fixture.mathWidgets(s.noteId).any { it.id !in before } }.getOrDefault(false) }
    val placed = fixture.mathWidgets(s.noteId).single { it.id !in before }
    composeRule.waitUntil(15_000) { runCatching { canvasWidgetScreenBounds(placed.id).width() > 0f }.getOrDefault(false) }
    return placed
}

private fun pointOf(widget: MathWidget) = widget.geoObjects.single() as GeoObject.Point

/** Screen position of A on the math page once the page has stopped zooming/scrolling. */
fun MathE2eDriver.settledScreenOf(widget: MathWidget): Offset {
    val p = pointOf(widget)
    var last = screenOf(widget, p.x, p.y)
    repeat(30) {
        SystemClock.sleep(200)
        val now = screenOf(widget, p.x, p.y)
        if (now == last) return now
        last = now
    }
    return last
}

/** On the math page: tap A, type [value] into [field], Confirm changes, wait for the keyboard to close. */
fun MathE2eDriver.editPoint(widget: MathWidget, field: Int, value: String, confirm: Boolean = true) {
    tap(settledScreenOf(widget))
    waitText(R.string.math_confirm_changes)
    type(field, value)
    if (!confirm) return
    waitEnabled(R.string.math_confirm_changes)
    clickText(R.string.math_confirm_changes)
}

/** A finger held on a node (the library's context menu). */
fun MathE2eDriver.longPressTag(tag: String) {
    val node = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
    val topLeft = node.layoutInfo.coordinates.positionOnScreen()
    val at = Offset(topLeft.x + node.layoutInfo.coordinates.size.width / 2f, topLeft.y + node.layoutInfo.coordinates.size.height / 2f)
    hold(at, 900, MotionEvent.TOOL_TYPE_FINGER)
}
