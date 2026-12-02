// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.markdown

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MarkdownComposeUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun rendersTableCodeAndReadOnlyTasks() {
        val document = MarkdownDocument(listOf(
            MarkdownBlock.ListBlock(false, 1, listOf(MarkdownBlock.ListItem(emptyList(), true), MarkdownBlock.ListItem(emptyList(), false))),
            MarkdownBlock.Code("val longCode = 1"),
            MarkdownBlock.Table(listOf(listOf(MarkdownBlock.TableCell(listOf(MarkdownSpan("header")), true, null))))
        ))
        compose.setContent { MaterialTheme { MarkdownContent(document, {}) } }
        compose.onNodeWithText("☑").assertExists().assert(!hasClickAction())
        compose.onNodeWithText("☐").assertExists().assert(!hasClickAction())
        compose.onNodeWithText("val longCode = 1").assertExists()
        compose.onNodeWithText("header").assertExists()
    }

    @Test fun onlySafeLinkCallbackCanOpen() {
        var opened: String? = null
        val document = MarkdownDocument(listOf(
            MarkdownBlock.Paragraph(listOf(MarkdownSpan("safe", url = "https://example.com"))),
            MarkdownBlock.Paragraph(listOf(MarkdownSpan("unsafe", url = "javascript:alert(1)"))),
        ))
        compose.setContent { MaterialTheme { MarkdownContent(document, { opened = it }) } }
        compose.onNodeWithText("safe").performTouchInput { click(center) }
        compose.waitForIdle()
        assertEquals("https://example.com", opened)
        compose.onNodeWithText("unsafe").assert(!hasClickAction()).performTouchInput { click(center) }
        assertEquals("https://example.com", opened)
    }
}
