// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.math.DEFAULT_MATH_WORKSPACE_ID
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathStepKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/**
 * P7-D2: math fields on the production math page are typed with the in-app math keypad: the system
 * keyboard stays closed, keys and templates build the formula, the panel stays usable above the
 * keypad, the LaTeX key switches to text with the system keyboard and back, and a dialog (coordinate
 * settings) has its own keypad.
 */
@LargeTest
class MainActivityMathKeypadE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-p7-keypad")

    private fun MathE2eDriver.key(id: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("math_key_$id").fetchSemanticsNodes().isNotEmpty() }
        tapSemantics(compose.onNodeWithTag("math_key_$id").fetchSemanticsNode())
        compose.waitForIdle()
    }
    /**
     * Switches the keypad page. The tab is tapped near its right end: the S Pen's floating Air command
     * button (a system overlay that takes the taps under it) can sit over the left of the first tab.
     */
    private fun MathE2eDriver.page(name: String) {
        val node = compose.onNodeWithTag("math_keypad_page_$name").fetchSemanticsNode()
        val box = node.layoutInfo.coordinates
        val at = box.positionOnScreen()
        tap(androidx.compose.ui.geometry.Offset(at.x + box.size.width * .85f, at.y + box.size.height / 2f), android.view.MotionEvent.TOOL_TYPE_FINGER)
        compose.waitForIdle()
        compose.waitUntil(5_000) { compose.onNodeWithTag("math_keypad_page_$name").fetchSemanticsNode().config
            .getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Selected) { null } == true }
    }
    /** The equation field's own text (its value: the raw dialect text). */
    private fun MathE2eDriver.fieldText(field: Int = R.string.math_latex_equation) = runCatching {
        compose.onNodeWithText(label(field)).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
    }.getOrNull()
    private fun MathE2eDriver.waitFieldText(text: String, field: Int = R.string.math_latex_equation) =
        compose.waitUntil(5_000) { fieldText(field) == text }
    /** The function editor starts with \sin(x): backspace enters the call, deletes x, then the empty call. */
    private fun MathE2eDriver.clearDefaultFunction() {
        waitFieldText("\\sin(x)")
        repeat(3) { key("backspace") }
        waitFieldText("")
    }

    private fun MathE2eDriver.openPage(title: String): Pair<Long, NoteContentRepository> {
        val fixture = DeviceTestFixture()
        val testId = "MATH-P7-KEYPAD-$title"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Math keypad $title")
        openNote(noteId)
        openMathWorkspaceFromCanvasMenu()
        return noteId to NoteContentRepository(context, StrokeManager())
    }

    @Test fun aFunctionIsTypedWithTheKeypad() = with(driver) {
        val (noteId, repository) = openPage("01")
        val pageId = runBlocking { repository.loadMathWorkspacePages(noteId, DEFAULT_MATH_WORKSPACE_ID) }.first().workspacePageId
        fun saved() = runBlocking { repository.loadMathWorkspaceWidgets(noteId, DEFAULT_MATH_WORKSPACE_ID, pageId) }

        clickText(R.string.math_toolbar_function)
        waitText(R.string.math_latex_equation)
        tapNode(compose.onNodeWithText(label(R.string.math_latex_equation)))
        compose.waitUntil(5_000) { keypadVisible() }
        android.os.SystemClock.sleep(500)
        assertFalse("the system keyboard opened for a math field", imeVisible())
        clearDefaultFunction()

        // x² + 1/x + sin(x): x² (P8-4: squares and leaves the caret after it), a fraction with an empty
        // numerator, down into the denominator.
        listOf("x", "square", "plus", "fraction", "1", "down", "x", "right", "plus").forEach { key(it) }
        page("functions"); key("sin")
        page("numbers"); key("x")
        val expected = "x^{2}+\\frac{1}{x}+\\sin(x)"
        waitFieldText(expected)
        // Backspace removes the x, then retype it.
        key("backspace"); waitFieldText("x^{2}+\\frac{1}{x}+\\sin()"); key("x"); waitFieldText(expected)
        waitEnabled(R.string.math_add_to_page)
        screenshot("1-keypad.png")
        // The editor panel stays above the keypad: Add is reached without closing it.
        clickTextWithKeyboardShown(R.string.math_add_to_page)
        compose.waitUntil(30_000) { runCatching { saved().any { (it.geoObjects.singleOrNull() as? GeoObject.FunctionGraph)?.rawInput == expected } }.getOrDefault(false) }
        waitKeyboardClosed()
        // P7-D3: the new (selected) function's equation label is typeset, not raw text.
        compose.waitUntil(10_000) { equationLabels().contains("y=$expected" to true) }
        screenshot("2-added.png")
    }

    @Test fun templatesPiecewiseAndTheLatexSwitch() = with(driver) {
        openPage("02")
        clickText(R.string.math_toolbar_function)
        waitText(R.string.math_latex_equation)
        tapNode(compose.onNodeWithText(label(R.string.math_latex_equation)))
        compose.waitUntil(5_000) { keypadVisible() }
        clearDefaultFunction()

        // y = { x if x < 0, then a new row x² if 0 ≤ x < 1, otherwise 1 }.
        page("letters"); key("y"); key("equals")
        page("templates"); key("cases")
        page("numbers"); key("x"); key("right"); key("x"); key("lt"); key("0")
        key("enter")
        key("x"); key("power"); key("2"); key("right"); key("right"); key("0"); key("le"); key("x"); key("lt"); key("1")
        key("right"); key("1")
        val piecewise = "y=\\begin{cases} x & x<0 \\\\ x^{2} & 0\\le x<1 \\\\ 1 & \\text{otherwise} \\end{cases}"
        waitFieldText(piecewise)
        waitEnabled(R.string.math_add_to_page)
        screenshot("1-piecewise.png")

        // LaTeX: the same text in a text field with the system keyboard; the formula button returns.
        key("raw")
        compose.waitUntil(5_000) { !keypadVisible() && imeVisible() }
        screenshot("2-latex.png")
        compose.onNodeWithContentDescription(label(R.string.math_keypad_formula)).let { tapNode(it) }
        compose.waitUntil(5_000) { keypadVisible() && !imeVisible() }
        waitFieldText(piecewise)
        key("hide")
        compose.waitUntil(5_000) { !keypadVisible() }
        assertEquals(piecewise, fieldText())
    }

    /**
     * P8-4 (user feedback): log is the common logarithm, x² squares, up enters an exponent, `)` brackets
     * what is before it, and deep in a formula the caret and the slot being edited stay visible.
     */
    @Test fun feedbackKeysAndADeepFormula() = with(driver) {
        openPage("04")
        clickText(R.string.math_toolbar_function)
        waitText(R.string.math_latex_equation)
        tapNode(compose.onNodeWithText(label(R.string.math_latex_equation)))
        compose.waitUntil(5_000) { keypadVisible() }
        clearDefaultFunction()

        page("functions"); key("log")
        page("numbers"); key("x"); key("right")
        waitFieldText("\\log_{10}(x)")
        key("plus"); key("x"); key("square")
        waitFieldText("\\log_{10}(x)+x^{2}")
        // Up from after the power goes into its exponent.
        key("up"); key("1")
        waitFieldText("\\log_{10}(x)+x^{21}")
        key("down"); key("minus"); key("1"); key("close")
        waitFieldText("(\\log_{10}(x)+x^{21}-1)")
        screenshot("3-feedback-keys.png")

        // A deep formula: a fraction in a square root in a fraction's numerator, typed into its innermost slot.
        repeat(20) { key("backspace") }
        waitFieldText("")
        key("fraction"); key("sqrt"); key("fraction")
        screenshot("4-deep-empty.png")
        key("x"); key("square"); key("down"); key("2")
        screenshot("5-deep-filled.png")
        waitFieldText("\\frac{\\sqrt{\\frac{x^{2}}{2}}}{}")
        key("hide")
    }

    /** User feedback: nested fractions grew out of the field's border; the field grows with them. */
    @Test fun nestedFractionsStayInsideTheField() = with(driver) {
        openPage("05")
        clickText(R.string.math_toolbar_function)
        waitText(R.string.math_latex_equation)
        tapNode(compose.onNodeWithText(label(R.string.math_latex_equation)))
        compose.waitUntil(5_000) { keypadVisible() }
        clearDefaultFunction()
        repeat(5) { key("1"); key("fraction") }
        key("x")
        waitFieldText("\\frac{1}{\\frac{1}{\\frac{1}{\\frac{1}{\\frac{1}{x}}}}}")
        screenshot("6-nested-fractions.png")
        // Nested in numerators: the formula grows upward.
        repeat(20) { key("backspace") }
        waitFieldText("")
        repeat(4) { key("fraction") }
        key("x")
        screenshot("7-nested-numerators.png")
        key("hide")
    }

    /** User feedback: a function that cannot be added says why, and a tap on Add marks empty boxes red. */
    @Test fun aFunctionThatCannotBeAddedSaysWhy() = with(driver) {
        openPage("06")
        clickText(R.string.math_toolbar_function)
        waitText(R.string.math_latex_equation)
        tapNode(compose.onNodeWithText(label(R.string.math_latex_equation)))
        compose.waitUntil(5_000) { keypadVisible() }
        clearDefaultFunction()
        key("fraction")
        waitFieldText("\\frac{}{}")
        // The keypad covers the dialog's buttons: closed first, as a user would.
        key("hide")
        compose.waitUntil(5_000) { !keypadVisible() }
        compose.onNodeWithTag("math_create").performScrollTo()
        tapSemantics(compose.onNodeWithTag("math_create").fetchSemanticsNode())
        compose.waitUntil(10_000) { compose.onAllNodesWithText(label(R.string.math_reason_missing)).fetchSemanticsNodes().isNotEmpty() }
        screenshot("8-missing-marked.png")
        // An exponent left empty: only its box turns red (the field itself is not marked as an error).
        tapNode(compose.onNodeWithText(label(R.string.math_latex_equation)))
        compose.waitUntil(5_000) { keypadVisible() }
        repeat(6) { key("backspace") }
        waitFieldText("")
        key("x"); key("power")
        waitFieldText("x^{}")
        key("hide")
        compose.waitUntil(5_000) { !keypadVisible() }
        screenshot("8b-empty-exponent-marked.png")
        // An implicit equation with a letter other than x and y.
        tapNode(compose.onNodeWithText(label(R.string.math_latex_equation)))
        compose.waitUntil(5_000) { keypadVisible() }
        repeat(6) { key("backspace") }
        waitFieldText("")
        key("x"); key("square"); key("plus"); page("letters"); key("a"); page("numbers"); key("equals"); key("1")
        waitFieldText("x^{2}+a=1")
        val reason = context.getString(R.string.math_reason_implicit_xy, "a")
        compose.waitUntil(20_000) { compose.onAllNodesWithText(reason).fetchSemanticsNodes().isNotEmpty() }
        screenshot("9-implicit-reason.png")
        key("hide")
    }

    @Test fun theCoordinateDialogHasItsOwnKeypad() = with(driver) {
        val (noteId, repository) = openPage("03")
        fun page() = runBlocking { repository.loadMathWorkspacePages(noteId, DEFAULT_MATH_WORKSPACE_ID) }.first()
        clickText(R.string.math_toolbar_coordinates)
        waitText(R.string.math_coordinates_title)
        tapNode(compose.onNodeWithText(label(R.string.math_coordinates_x_step)))
        compose.waitUntil(5_000) { keypadVisible() }
        assertFalse(imeVisible())
        key("pi"); key("fraction"); key("2")
        waitFieldText("\\frac{\\pi}{2}", R.string.math_coordinates_x_step)
        waitEnabled(R.string.math_coordinates_apply)
        screenshot("1-dialog-keypad.png")
        clickText(R.string.math_coordinates_apply)
        compose.waitUntil(15_000) { runCatching { page().coordinates?.xStep?.kind == MathStepKind.PI }.getOrDefault(false) }
        assertEquals("\\frac{\\pi}{2}", page().coordinates!!.xStep!!.raw)
    }
}
