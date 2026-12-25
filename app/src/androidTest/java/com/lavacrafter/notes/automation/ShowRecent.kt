// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick

/** Shows recent, a top-level destination of its own, where the workspaces are. */
internal fun ComposeTestRule.showRecent() {
    // The app shows its destinations once it has read the "default home" setting.
    waitUntil(timeoutMillis = 30_000L) { onAllNodesWithTag(AutomationTags.appNavRecent).fetchSemanticsNodes().isNotEmpty() }
    onNodeWithTag(AutomationTags.appNavRecent).performClick()
    waitUntil(timeoutMillis = 10_000L) {
        onAllNodesWithTag(AutomationTags.recentRoot).fetchSemanticsNodes().isNotEmpty() &&
            onAllNodesWithTag(AutomationTags.homeRoot).fetchSemanticsNodes().isEmpty()
    }
}
