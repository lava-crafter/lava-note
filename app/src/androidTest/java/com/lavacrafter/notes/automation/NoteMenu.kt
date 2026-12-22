// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.lavacrafter.notes.R

/** Whether the canvas shows its controls: the sidebar button is there on every toolbar position. */
internal fun ComposeTestRule.canvasControlsShown(): Boolean =
    onAllNodesWithTag(AutomationTags.canvasActionToggleSidebar).fetchSemanticsNodes().isNotEmpty()

/** Opens the note's menu in the sidebar's header, and the sidebar first when it is closed. */
internal fun ComposeTestRule.openNoteMenu() {
    waitUntil(30_000L) { canvasControlsShown() }
    if (onAllNodesWithTag(AutomationTags.canvasActionMore).fetchSemanticsNodes().isEmpty()) {
        onNodeWithTag(AutomationTags.canvasActionToggleSidebar).performClick()
        waitUntil(10_000L) { onAllNodesWithTag(AutomationTags.canvasActionMore).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
    }
    onNodeWithTag(AutomationTags.canvasActionMore).performClick()
    waitUntil(10_000L) { onAllNodesWithTag("lava-menu-item:rename").fetchSemanticsNodes().isNotEmpty() }
    waitForIdle()
}

/** Opens the math workspace from the note's menu, for tests without a Compose rule. */
internal fun UiDevice.openMathWorkspaceFromNoteMenu(context: android.content.Context) {
    fun waitFor(selector: androidx.test.uiautomator.BySelector, timeoutMs: Long) =
        checkNotNull(wait(Until.findObject(selector), timeoutMs)) { "not shown: $selector" }
    waitFor(By.desc(context.getString(R.string.canvas_toggle_sidebar)), 30_000).click()
    waitFor(By.desc(context.getString(R.string.canvas_more_options)), 10_000)
    // The sidebar slides in: tap where the button comes to rest.
    waitForIdle()
    waitFor(By.desc(context.getString(R.string.canvas_more_options)), 10_000).click()
    waitFor(By.text(context.getString(R.string.canvas_menu_math_workspace)), 10_000).click()
}
