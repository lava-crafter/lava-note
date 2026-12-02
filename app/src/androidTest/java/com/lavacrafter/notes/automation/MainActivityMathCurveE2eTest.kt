// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_ID
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathCurveKind
import com.lavacrafter.notes.math.MathWidget
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sqrt

/**
 * P7-B4: parametric, polar and implicit curves typed in the math workspace's function field. The plugin
 * recognizes the kind; a parametric or polar curve gets t/θ range fields. Curves are drawn, open their
 * settings on a tap, are saved with the page, survive a recreation and are drawn in an embed on the note.
 */
@LargeTest
class MainActivityMathCurveE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-p7-curves-ui")

    /** The curves' black stroke; grid lines are mid grey. The axes are black too, so probes stay off them. */
    private fun dark(pixel: Int) = Color.red(pixel) < 110 && Color.green(pixel) < 110 && Color.blue(pixel) < 110
    private fun darkNear(screen: Bitmap, at: Offset) = (-3..3).any { dx -> (-3..3).any { dy ->
        dark(screen.getPixel(at.x.toInt() + dx, at.y.toInt() + dy)) } }

    @Test fun curvesAreTypedSavedEditedReopenedAndEmbedded() = with(driver) {
        val fixture = DeviceTestFixture()
        val testId = "MATH-P7-CURVES-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math curves")
        val repository = NoteContentRepository(context, StrokeManager())
        openNote(noteId)
        openMathWorkspaceFromCanvasMenu()
        val pageId = runBlocking { repository.loadMathWorkspacePages(noteId, DEFAULT_MATH_WORKSPACE_ID) }.first().workspacePageId
        fun saved() = runBlocking { repository.loadMathWorkspaceWidgets(noteId, DEFAULT_MATH_WORKSPACE_ID, pageId) }
        fun curve(raw: String): Pair<MathWidget, GeoObject.Curve>? = runCatching {
            saved().firstNotNullOfOrNull { widget -> (widget.geoObjects.singleOrNull() as? GeoObject.Curve)?.takeIf { it.rawInput == raw }?.let { widget to it } }
        }.getOrNull()
        fun add(raw: String, kind: Int, rangeEnd: String? = null, shot: String) {
            clickText(R.string.math_toolbar_function)
            waitText(R.string.math_latex_equation)
            type(R.string.math_latex_equation, raw)
            waitText(kind, 30_000)
            rangeEnd?.let { type(context.getString(R.string.math_curve_range_end, if (kind == R.string.math_curve_validated_polar) "θ" else "t"), it) }
            hideKeyboard()
            waitEnabled(R.string.math_add_to_page)
            screenshot(shot)
            clickText(R.string.math_add_to_page)
            compose.waitUntil(30_000) { curve(raw) != null }
            waitKeyboardClosed()
        }

        // Parametric: the upper half of the circle of radius 2 (t from 0 to π).
        val circleRaw = "(2\\cos(t), 2\\sin(t))"
        add(circleRaw, R.string.math_curve_validated_parametric, "\\pi", "1-parametric-field.png")
        var (circleWidget, circle) = curve(circleRaw)!!
        assertEquals(MathCurveKind.PARAMETRIC, circle.kind)
        assertEquals("\\pi", circle.parameterEnd.raw)
        assertEquals(PI, circle.parameterEnd.projection, 1e-12)
        val upper = Offset(-sqrt(2.0).toFloat(), sqrt(2.0).toFloat())
        val lower = Offset(-sqrt(2.0).toFloat(), -sqrt(2.0).toFloat())
        compose.waitUntil(30_000) { darkNear(screenBitmap(), screenOf(circleWidget, upper.x.toDouble(), upper.y.toDouble())) }
        assertTrue("no lower half for t in [0, π]", !darkNear(screenBitmap(), screenOf(circleWidget, lower.x.toDouble(), lower.y.toDouble())))

        // Polar: a three-petal rose; the petal at θ = 2π/3 has its tip at (−1, √3).
        add("r=2\\cos(3\\theta)", R.string.math_curve_validated_polar, shot = "2-polar-field.png")
        val (roseWidget, rose) = curve("r=2\\cos(3\\theta)")!!
        assertEquals(MathCurveKind.POLAR, rose.kind)
        compose.waitUntil(30_000) { darkNear(screenBitmap(), screenOf(roseWidget, -1.0, sqrt(3.0))) }

        // Implicit: the hyperbola xy = 1, both branches, nothing between them.
        add("xy=1", R.string.math_curve_validated_implicit, shot = "3-implicit-field.png")
        val (hyperbolaWidget, hyperbola) = curve("xy=1")!!
        assertEquals(MathCurveKind.IMPLICIT, hyperbola.kind)
        compose.waitUntil(30_000) { darkNear(screenBitmap(), screenOf(hyperbolaWidget, 1.6, .625)) }
        var screen = screenBitmap()
        assertTrue(darkNear(screen, screenOf(hyperbolaWidget, -1.6, -.625)))
        assertTrue("nothing across the pole", !darkNear(screen, screenOf(hyperbolaWidget, .3, .3)))
        android.os.SystemClock.sleep(500)
        screenshot("4-three-curves.png")

        // A tap on the half circle (at t = 5π/6, away from the rose and the hyperbola) opens the curve's
        // settings; the range now runs to 2π.
        val circleTap = screenOf(circleWidget, -sqrt(3.0), 1.0)
        val live = mathPageWidgets()
        assertEquals("page widgets $live, saved ${saved().map { it.id }}", live.size, live.map { it.first }.distinct().size)
        assertEquals("only the half circle is under the tap", listOf(circleWidget.id), plottedHitsAt(circleTap))
        tap(circleTap)
        waitText(R.string.math_curve_settings)
        type(context.getString(R.string.math_curve_range_end, "t"), "2\\pi")
        waitEnabled(R.string.math_confirm_changes)
        screenshot("5-settings.png")
        clickText(R.string.math_confirm_changes)
        compose.waitUntil(30_000) { curve(circleRaw)?.second?.parameterEnd?.raw == "2\\pi" }
        circleWidget = curve(circleRaw)!!.first
        compose.waitUntil(30_000) { darkNear(screenBitmap(), screenOf(circleWidget, lower.x.toDouble(), lower.y.toDouble())) }

        // All three are still on the page and saved.
        assertEquals("saved ${saved().map { it.id to it.geoObjects }}", 3, saved().count { it.geoObjects.singleOrNull() is GeoObject.Curve })
        assertEquals(3, mathPageWidgets().size)
        assertTrue(darkNear(screenBitmap(), screenOf(roseWidget, -1.0, sqrt(3.0))))

        // Saved with the page: drawn again after the activity is recreated.
        compose.activityRule.scenario.recreate()
        waitText(R.string.math_toolbar_function)
        compose.waitUntil(30_000) { mathPageWidgets().size == 3 }
        compose.waitUntil(30_000) {
            val shot = screenBitmap()
            darkNear(shot, screenOf(roseWidget, -1.0, sqrt(3.0))) && darkNear(shot, screenOf(hyperbolaWidget, 1.6, .625)) &&
                darkNear(shot, screenOf(circleWidget, lower.x.toDouble(), lower.y.toDouble()))
        }
        screenshot("6-recreated.png")
        assertEquals(3, saved().count { it.geoObjects.singleOrNull() is GeoObject.Curve })

        // An embed of the page draws its curves on the note.
        clickText(R.string.math_toolbar_embed)
        drag(listOf(screenOfDocument(-3f, 3f), screenOfDocument(3f, -3f)))
        waitEnabled(R.string.math_confirm)
        clickText(R.string.math_confirm)
        waitCanvas()
        compose.waitUntil(30_000) { runCatching { fixture.mathWidgets(noteId).size == 1 }.getOrDefault(false) }
        compose.waitUntil(30_000) { canvasPreparedFunctionCounts().any { (it ?: 0) >= 3 } }
        val embed = runBlocking { repository.loadMathWidgets(noteId) }.single { it.isEmbedWidget() }
        assertEquals(3, embed.embedDisplaySources.flatMap { it.geoObjects }.count { it is GeoObject.Curve })
        android.os.SystemClock.sleep(800)
        screenshot("7-embed.png")
    }
}
