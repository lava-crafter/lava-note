// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.markdown

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MarkdownEngineTest {
    @Test fun parsesCommonMarkAndGfmSyntax() = runBlocking {
        val doc = MarkdownEngine.parse("""# H

*em* **strong** ~~gone~~ `code` [safe](https://example.com)

- [x] done
- [ ] todo

> quote

---

| A | B |
|---|---|
| c | d |

```kotlin
val x = 1
```
""")
        assertTrue(doc.blocks[0] is MarkdownBlock.Heading)
        val paragraph = doc.blocks.filterIsInstance<MarkdownBlock.Paragraph>().single()
        assertTrue(paragraph.content.any { MarkdownStyle.EMPHASIS in it.styles })
        assertTrue(paragraph.content.any { MarkdownStyle.STRONG in it.styles })
        assertTrue(paragraph.content.any { MarkdownStyle.STRIKETHROUGH in it.styles })
        assertTrue(paragraph.content.any { it.url == "https://example.com" })
        val list = doc.blocks.filterIsInstance<MarkdownBlock.ListBlock>().single()
        assertEquals(listOf(true, false), list.items.map { it.checked })
        assertTrue(doc.blocks.any { it is MarkdownBlock.Quote })
        assertTrue(doc.blocks.any { it is MarkdownBlock.Rule })
        assertTrue(doc.blocks.any { it is MarkdownBlock.Table })
        assertTrue(doc.blocks.any { it is MarkdownBlock.Code })
    }

    @Test fun htmlInertAndImageOnlyAltText() = runBlocking {
        val content = MarkdownEngine.parse("<script>alert(1)</script>\n\n![alt](https://bad/image.png)")
            .blocks.filterIsInstance<MarkdownBlock.Paragraph>().flatMap { it.content }
        assertTrue(content.any { it.text.contains("<script>") })
        assertTrue(content.any { it.text == "alt" })
        assertFalse(content.any { it.text.contains("image.png") })
    }

    @Test fun oversizedIsFullPlainFallbackAndLinksAreStrict() = runBlocking {
        val source = "x".repeat(200_001)
        val doc = MarkdownEngine.parse(source)
        assertTrue(doc.plainFallback)
        assertEquals(source, (doc.blocks.single() as MarkdownBlock.Paragraph).content.single().text)
        assertTrue(WebLinks.allowed("https://example.com/a"))
        listOf("javascript:alert(1)", "file:///tmp/a", "https://user@host/", "https://bad\nurl", "/relative").forEach { assertFalse(WebLinks.allowed(it)) }
        assertEquals("https://example.com", WebLinks.find("go https://example.com.").single().url)
        assertEquals("https://example.com/path_(one)", WebLinks.find("\"https://example.com/path_(one)\"。").single().url)
    }
    @Test fun deeplyNestedInputFallsBackWithoutDroppingSource() = runBlocking {
        val source = "> ".repeat(300) + "nested"
        val doc = MarkdownEngine.parse(source)
        assertTrue(doc.plainFallback)
        assertEquals(source, (doc.blocks.single() as MarkdownBlock.Paragraph).content.single().text)
    }
}
