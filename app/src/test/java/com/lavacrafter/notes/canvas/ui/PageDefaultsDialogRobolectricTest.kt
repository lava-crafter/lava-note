// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import com.lavacrafter.notes.automation.AutomationTags
import com.lavacrafter.notes.data.NotePageDefaults
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.PageSizeData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h1200dp")
class PageDefaultsDialogRobolectricTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val offeredKinds = listOf(
        PageBackgroundKind.BLANK,
        PageBackgroundKind.LINED,
        PageBackgroundKind.GRID,
        PageBackgroundKind.DOT,
    )

    @Test
    fun blankDefaultsOpenWithBlankSelected() {
        setDialog(defaults(PageBackgroundData(kind = PageBackgroundKind.BLANK)))

        assertOnlySelected(PageBackgroundKind.BLANK)
    }

    @Test
    fun applyingWithoutChangingTheTemplateKeepsBlank() {
        val confirmed = setDialog(defaults(PageBackgroundData(kind = PageBackgroundKind.BLANK)))

        apply()

        composeRule.runOnIdle {
            assertEquals(PageBackgroundKind.BLANK, confirmed.single().defaultBackground.kind)
        }
    }

    @Test
    fun blankCanBeChosenInsteadOfDots() {
        val confirmed = setDialog(defaults(PageBackgroundData(kind = PageBackgroundKind.DOT)))

        template(PageBackgroundKind.BLANK).performScrollTo().performClick()
        assertOnlySelected(PageBackgroundKind.BLANK)
        apply()

        composeRule.runOnIdle {
            assertEquals(PageBackgroundKind.BLANK, confirmed.single().defaultBackground.kind)
        }
    }

    @Test
    fun applyingWithoutChangingTheTemplateKeepsTheWholeBackground() {
        val background = PageBackgroundData(
            kind = PageBackgroundKind.LINED,
            templateId = "template",
            params = mapOf("spacingPx" to "48"),
        )
        val confirmed = setDialog(defaults(background))

        apply()

        composeRule.runOnIdle {
            assertEquals(background, confirmed.single().defaultBackground)
        }
    }

    @Test
    fun changingTheTemplateKeepsItsParameters() {
        val confirmed = setDialog(
            defaults(PageBackgroundData(kind = PageBackgroundKind.LINED, params = mapOf("spacingPx" to "48"))),
        )

        template(PageBackgroundKind.GRID).performScrollTo().performClick()
        apply()

        composeRule.runOnIdle {
            val background = confirmed.single().defaultBackground
            assertEquals(PageBackgroundKind.GRID, background.kind)
            assertEquals(mapOf("spacingPx" to "48"), background.params)
        }
    }

    @Test
    fun templatesAreSpokenAsRadioButtonsWithoutTheCheckMark() {
        setDialog(defaults(PageBackgroundData(kind = PageBackgroundKind.BLANK)))

        offeredKinds.forEach { kind ->
            val node = template(kind).fetchSemanticsNode()
            assertEquals(Role.RadioButton, node.config.getOrNull(SemanticsProperties.Role))
            val description = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            assertEquals(1, description.size)
            assertFalse("The check mark is only drawn, not spoken", "✓" in description.single())
        }
    }

    private fun defaults(background: PageBackgroundData) = NotePageDefaults(
        defaultPageSize = PageSizeData(width = 794f, height = 1123f),
        defaultBackground = background,
    )

    private fun setDialog(defaults: NotePageDefaults): MutableList<NotePageDefaults> {
        val confirmed = mutableListOf<NotePageDefaults>()
        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                PageDefaultsDialog(
                    visible = true,
                    defaults = defaults,
                    enabled = true,
                    onConfirm = { confirmed += it },
                    onDismiss = {},
                )
            }
        }
        return confirmed
    }

    private fun template(kind: PageBackgroundKind) =
        composeRule.onNodeWithTag(AutomationTags.canvasPageDefaultsTemplate(kind.name.lowercase()))

    private fun assertOnlySelected(kind: PageBackgroundKind) {
        offeredKinds.forEach {
            if (it == kind) {
                template(it).performScrollTo().assertIsSelected()
            } else {
                template(it).assertIsNotSelected()
            }
        }
    }

    private fun apply() {
        composeRule.onNodeWithTag(AutomationTags.canvasActionApplyPageDefaults).performClick()
    }
}
