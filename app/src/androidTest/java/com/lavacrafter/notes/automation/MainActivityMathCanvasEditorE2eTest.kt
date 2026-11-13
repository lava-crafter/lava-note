package com.lavacrafter.notes.automation

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** The function placed by the canvas math editor (its only kind of object). */
fun MathWidget.function() = geoObjects.filterIsInstance<GeoObject.FunctionGraph>().single()

/**
 * The canvas function plane's unit is one page pixel, its origin the page's top-left corner and y
 * points down the page (existing canvas behaviour), so this line crosses the visible page.
 */
const val CANVAS_FUNCTION = "y=\\frac{x}{2}+\\frac{2000}{7}"

/** The curve of [CANVAS_FUNCTION] is on screen (page area below the toolbar, away from the page edges). */
fun MathE2eDriver.waitCanvasCurveShown(shown: Boolean = true) = composeRule.waitUntil(20_000) {
    (darkPixels(60, 700, 1380, 1700) > 300) == shown
}

/**
 * C3-1: the canvas toolbar's math editor (the function form; the toolbar action always opens it
 * for functions) places a function directly on the note page. "Add to page" waits for the plugin
 * to validate the typed equation; the typed source is kept exactly, the curve is drawn from Core
 * samples, and both survive an activity recreation.
 */
@LargeTest
class MainActivityMathCanvasEditorE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-c3-canvas-editor")

    @Test fun canvasMathEditorPlacesAPageFunctionFromTheTypedSource() = with(driver) {
        val fixture = DeviceTestFixture()
        fixture.reset(TestRun.runId, "MATH-C3-CANVAS-EDITOR-01")
        val noteId = fixture.seedNote(TestRun.runId, "MATH-C3-CANVAS-EDITOR-01", "Math canvas editor")
        val toolbar = showMathEditorOnToolbar()
        try {
            openNote(noteId)
            waitCanvasCurveShown(false)
            addFunctionWithCanvasEditor(CANVAS_FUNCTION)
            compose.waitUntil(30_000) { runCatching { savedCanvasMath(noteId).size == 1 }.getOrDefault(false) }
            val placed = savedCanvasMath(noteId).single()
            assertEquals(MathWidgetStorageRole.NOTE_PAGE, placed.storageRole)
            assertEquals(CANVAS_FUNCTION, placed.function().rawInput)
            compose.waitUntil(20_000) { canvasPreparedFunctionCounts().any { (it ?: 0) > 0 } }
            waitCanvasCurveShown()
            screenshot("1-placed.png")

            compose.activityRule.scenario.recreate()
            waitCanvas()
            waitCanvasCurveShown()
            val restored = savedCanvasMath(noteId).single()
            assertEquals(placed.id, restored.id)
            assertEquals(placed.function().rawInput, restored.function().rawInput)
            assertEquals(placed.function().expression, restored.function().expression)
            screenshot("2-restored.png")
        } finally {
            restoreToolbar(toolbar)
        }
    }
}
