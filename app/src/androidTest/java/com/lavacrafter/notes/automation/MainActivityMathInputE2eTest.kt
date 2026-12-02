// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.view.inputmethod.EditorInfo
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.filters.LargeTest
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * C4-2: on the production math page a coordinate field asks the keyboard for plain ASCII (a
 * Chinese-mode keyboard would otherwise give pinyin and full-width brackets) — since P7-D2 the field
 * uses the math keypad and only its LaTeX mode opens the system keyboard — and full-width input
 * that still arrives (pasted, or a keyboard that ignores the request) is read as its ASCII form and
 * saved exactly, with the raw input kept as typed.
 */
@LargeTest
class MainActivityMathInputE2eTest {
    @get:Rule(order = 0) val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val driver = MathE2eDriver(compose, "math-c4-input")

    @Test fun mathFieldsAskForAsciiAndFullWidthInputIsComputedExactly() = with(driver) {
        val fixture = DeviceTestFixture()
        val s = seedNoteWithPoint(fixture, "MATH-C4-INPUT-01", "Math full-width input", "1/3", "1/2")
        openNote(s.noteId)
        openMathWorkspaceFromCanvasMenu()
        waitSourceX(s, "1/3")
        val raw = "（１／５）＋１／１０"
        editPoint(s.a, R.string.math_x, raw, confirm = false)

        // P7-D2: the field is typed with the math keypad; the system keyboard does not open for it.
        compose.waitUntil(5_000) { keypadVisible() }
        org.junit.Assert.assertFalse("the system keyboard opened for a math field", imeVisible())
        // Its LaTeX mode is a text field with the system keyboard, which is asked for ASCII.
        tapSemantics(compose.onNodeWithTag("math_key_raw").fetchSemanticsNode())
        compose.waitUntil(5_000) { !keypadVisible() && imeVisible() }
        var editor = EditorInfo()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val view = compose.activity.window.decorView.findFocus() ?: error("no focused field")
            editor = EditorInfo().also { view.onCreateInputConnection(it) }
        }
        assertTrue("IME_FLAG_FORCE_ASCII is requested", editor.imeOptions and EditorInfo.IME_FLAG_FORCE_ASCII != 0)
        assertEquals("autocorrect is off", 0, editor.inputType and EditorInfo.TYPE_TEXT_FLAG_AUTO_CORRECT)
        assertEquals("the keyboard is asked for an English layout", "en", editor.hintLocales?.get(0)?.language)
        screenshot("1-full-width.png")

        waitEnabled(R.string.math_confirm_changes)
        clickText(R.string.math_confirm_changes)
        // 1/5 + 1/10 = 3/10
        waitSourceX(s, "3/10")
        val point = source(s).geoObjects.single() as com.lavacrafter.notes.math.GeoObject.Point
        assertEquals(raw, point.metadata?.scalarInputs?.get("x")?.raw ?: source(s).dependency?.scalarInputs?.get("pointX")?.raw)
        assertEquals(0.3, point.x, 1e-12)
        screenshot("2-saved.png")
    }
}
