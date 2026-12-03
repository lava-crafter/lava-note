// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathEditorOperation
import com.lavacrafter.notes.math.MathEditorRequest
import com.lavacrafter.notes.math.MathLineDefinitionMode
import com.lavacrafter.notes.math.MathPoint
import com.lavacrafter.notes.math.MathUndefinedReason
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.PureGeometryOnly
import com.lavacrafter.notes.math.buildMathWidgetsFromRequest
import com.lavacrafter.notes.math.normalizeMathWorkspaceWidget
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Undefined constructions on the math page: E(-3, 0) and F(3, 0) define line L, C is the circle of radius 2 at the
 * origin, X = L ∩ C at (2, 0) and M the midpoint of X and E. Moving F up makes L miss C: X and M are
 * kept as undefined (not drawn; the top bar lists them) and come back when F moves back. The state is
 * saved; deleting X from the list leaves M undefined (its source is gone).
 */
@LargeTest
class MainActivityMathUndefinedE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-p7-undefined")

    /** The intersection point's orange (construction colour). */
    private fun orange(pixel: Int) = Color.red(pixel) > 200 && Color.green(pixel) in 80..170 && Color.blue(pixel) < 90

    @Test fun aLostIntersectionIsListedNotDrawnAndComesBack() = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-P7-UNDEFINED-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math undefined")
        val repository = NoteContentRepository(context, StrokeManager())
        val page = runBlocking { repository.ensureDefaultMathWorkspacePage(noteId) }!!
        fun build(request: MathEditorRequest, from: List<MathWidget>, id: Long) =
            normalizeMathWorkspaceWidget(buildMathWidgetsFromRequest(request, from, solver = PureGeometryOnly).single())
                .copy(id = id, workspaceId = page.workspaceId, workspacePageId = page.workspacePageId)
        val e = build(MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0), point = MathPoint(-3.0, 0.0), label = "E"), emptyList(), 1)
        val f = build(MathEditorRequest(MathEditorOperation.POINT, MathPoint(0.0, 0.0), point = MathPoint(3.0, 0.0), label = "F"), emptyList(), 2)
        val line = build(MathEditorRequest(MathEditorOperation.LINE, MathPoint(0.0, 0.0), lineMode = MathLineDefinitionMode.LINE,
            selectedWidgetIds = listOf(1L, 2L)), listOf(e, f), 3)
        val circle = build(MathEditorRequest(MathEditorOperation.CIRCLE, MathPoint(0.0, 0.0), circleCenter = MathPoint(0.0, 0.0), circleRadius = 2.0), emptyList(), 4)
        val x = build(MathEditorRequest(MathEditorOperation.INTERSECTION, MathPoint(0.0, 0.0), guess = MathPoint(2.0, 0.0),
            selectedWidgetIds = listOf(3L, 4L), label = "X"), listOf(e, f, line, circle), 5)
        val m = build(MathEditorRequest(MathEditorOperation.MIDPOINT, MathPoint(0.0, 0.0), guess = MathPoint(-.5, 0.0),
            selectedWidgetIds = listOf(5L, 1L), label = "M"), listOf(e, f, line, circle, x), 6)
        // X in orange, so its dot can be told from the line and circle it lies on.
        val orangeX = x.copy(geoObjects = listOf((x.geoObjects.single() as GeoObject.Point).copy(color = Color.rgb(245, 124, 0))))
        runBlocking { repository.saveMathWorkspaceContent(noteId, page.workspaceId, page.workspacePageId, listOf(e, f, line, circle, orangeX, m)) }
        fun saved() = runBlocking { repository.loadMathWorkspaceWidgets(noteId, page.workspaceId, page.workspacePageId) }
        fun reasons() = saved().associate { it.id to it.undefinedReason }
        fun chipShown() = compose.onAllNodesWithTag("math_undefined_chip").fetchSemanticsNodes().isNotEmpty()
        fun orangeAtX(): Boolean { val at = screenOf(x, 2.0, 0.0); val shot = screenBitmap()
            return (-6..6).any { dx -> (-6..6).any { dy -> orange(shot.getPixel(at.x.toInt() + dx, at.y.toInt() + dy)) } } }
        fun moveF(y: String) {
            val current = saved().single { it.id == 2L }
            editPoint(current, R.string.math_y, y)
            waitKeyboardClosed()
        }

        openNote(noteId)
        openMathWorkspaceFromCanvasMenu()
        compose.waitUntil(30_000) { orangeAtX() }
        assertTrue(!chipShown())
        screenshot("1-defined.png")

        // F up to (3, 6): L misses C. X and M are kept, undefined, not drawn, and listed.
        moveF("6")
        compose.waitUntil(30_000) { reasons()[5L] == MathUndefinedReason.NO_RESULT }
        assertEquals(MathUndefinedReason.SOURCE_UNDEFINED, reasons()[6L])
        assertEquals(6, saved().size)
        compose.waitUntil(15_000) { chipShown() && !orangeAtX() }
        assertTrue(compose.onAllNodesWithText(context.getString(R.string.math_undefined_chip, 2)).fetchSemanticsNodes().isNotEmpty())
        screenshot("2-undefined.png")
        tapNode(compose.onNodeWithTag("math_undefined_chip"))
        waitText(R.string.math_undefined_title)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(context.getString(R.string.math_undefined_no_result)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodesWithText(context.getString(R.string.math_undefined_source_undefined)).fetchSemanticsNodes().isNotEmpty())
        screenshot("3-list.png")
        clickText(R.string.math_close)

        // F back to (3, 0): the same X and M are defined and drawn again.
        moveF("0")
        compose.waitUntil(30_000) { reasons().values.all { it == null } }
        compose.waitUntil(15_000) { !chipShown() && orangeAtX() }
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), saved().map { it.id })
        screenshot("4-restored.png")

        // Undefined again, then the activity is recreated: the state was saved.
        moveF("6")
        compose.waitUntil(30_000) { reasons()[5L] == MathUndefinedReason.NO_RESULT }
        compose.activityRule.scenario.recreate()
        waitText(R.string.math_toolbar_coordinates)
        compose.waitUntil(15_000) { chipShown() }
        assertTrue(!orangeAtX())
        screenshot("5-recreated.png")

        // Deleting X from the list: M's source is gone, M stays undefined.
        tapNode(compose.onNodeWithTag("math_undefined_chip"))
        waitText(R.string.math_undefined_title)
        tapNode(compose.onNodeWithTag("math_undefined_delete_5"))
        compose.waitUntil(30_000) { saved().none { it.id == 5L } }
        compose.waitUntil(15_000) { reasons()[6L] == MathUndefinedReason.SOURCE_MISSING }
        compose.waitUntil(5_000) { compose.onAllNodesWithText(context.getString(R.string.math_undefined_source_missing)).fetchSemanticsNodes().isNotEmpty() }
        screenshot("6-deleted.png")
        clickText(R.string.math_close)
        assertTrue(saved().single { it.id == 6L }.geoObjects.single() is GeoObject.Point)
    }
}
