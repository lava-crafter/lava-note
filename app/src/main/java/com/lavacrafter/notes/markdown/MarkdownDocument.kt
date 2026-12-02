// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.markdown

data class MarkdownDocument(val blocks: List<MarkdownBlock>, val plainFallback: Boolean = false)
data class MarkdownSpan(val text: String, val styles: Set<MarkdownStyle> = emptySet(), val url: String? = null)
enum class MarkdownStyle { EMPHASIS, STRONG, STRIKETHROUGH, INLINE_CODE }
sealed interface MarkdownBlock {
    data class Heading(val level: Int, val content: List<MarkdownSpan>) : MarkdownBlock
    data class Paragraph(val content: List<MarkdownSpan>) : MarkdownBlock
    data class ListBlock(val ordered: Boolean, val start: Int, val items: List<ListItem>) : MarkdownBlock
    data class ListItem(val content: List<MarkdownBlock>, val checked: Boolean? = null)
    data class Quote(val content: List<MarkdownBlock>) : MarkdownBlock
    data object Rule : MarkdownBlock
    data class Code(val text: String, val language: String? = null) : MarkdownBlock
    data class Table(val rows: List<List<TableCell>>) : MarkdownBlock
    data class TableCell(val content: List<MarkdownSpan>, val header: Boolean, val alignment: String?)
}
