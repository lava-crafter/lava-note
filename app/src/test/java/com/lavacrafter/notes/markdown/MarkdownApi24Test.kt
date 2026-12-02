// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.markdown

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class MarkdownApi24Test {
    @Test fun parserGfmAndSafeUrlsRunWithMinSdkRuntime() = runBlocking {
        val doc = MarkdownEngine.parse("# Heading\n\n- [ ] Todo\n\n~~Gone~~ [link](https://example.com)")
        assertFalse(doc.plainFallback)
        assertEquals(false, doc.blocks.filterIsInstance<MarkdownBlock.ListBlock>().single().items.single().checked)
        assertTrue(doc.blocks.filterIsInstance<MarkdownBlock.Paragraph>().flatMap { it.content }.any { it.url == "https://example.com" })
        assertFalse(WebLinks.allowed("content://internal/note/1"))
    }
}
