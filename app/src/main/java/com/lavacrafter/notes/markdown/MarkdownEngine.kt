// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.markdown

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.commonmark.Extension
import org.commonmark.parser.Parser
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.*
import org.commonmark.ext.task.list.items.TaskListItemMarker
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.node.*
import java.util.LinkedHashMap

object MarkdownEngine {
    private const val MAX_CACHE_ENTRIES = 32
    private const val MAX_CACHE_CHARS = 1_000_000
    private const val MAX_PARSED_CHARS = 200_000
    private val cache = object : LinkedHashMap<String, MarkdownDocument>(16, .75f, true) {}
    private var cachedChars = 0
    private val parser: Parser by lazy {
        val extensions: List<Extension> = listOf(TablesExtension.create(), StrikethroughExtension.create(), TaskListItemsExtension.create())
        Parser.builder().extensions(extensions).build()
    }

    suspend fun parse(text: String): MarkdownDocument = withContext(Dispatchers.Default) {
        synchronized(cache) { cache[text]?.let { return@withContext it } }
        val result = if (text.length > MAX_PARSED_CHARS) {
            MarkdownDocument(listOf(MarkdownBlock.Paragraph(listOf(MarkdownSpan(text)))), plainFallback = true)
        } else try { convert(parser.parse(text)) } catch (_: MarkdownComplexityLimit) {
            MarkdownDocument(listOf(MarkdownBlock.Paragraph(listOf(MarkdownSpan(text)))), plainFallback = true)
        }
        if (text.length <= MAX_CACHE_CHARS) synchronized(cache) {
            cache.put(text, result)?.let { cachedChars -= text.length }
            cachedChars += text.length
            while (cache.size > MAX_CACHE_ENTRIES || cachedChars > MAX_CACHE_CHARS) {
                val eldest = cache.entries.iterator().next(); cachedChars -= eldest.key.length; cache.remove(eldest.key)
            }
        }
        result
    }

    private fun children(n: Node) = generateSequence(n.firstChild) { it.next }
    private class MarkdownComplexityLimit : RuntimeException()
    private fun depth(value: Int) { if (value > 128) throw MarkdownComplexityLimit() }
    private fun convert(root: Node) = MarkdownDocument(children(root).mapNotNull { block(it) }.toList())
    private fun block(n: Node, level: Int = 0): MarkdownBlock? {
        depth(level)
        return when(n) {
        is Heading -> MarkdownBlock.Heading(n.level, inline(n))
        is Paragraph -> MarkdownBlock.Paragraph(inline(n))
        is FencedCodeBlock -> MarkdownBlock.Code(n.literal ?: "", n.info?.trim()?.takeIf(String::isNotEmpty))
        is IndentedCodeBlock -> MarkdownBlock.Code(n.literal ?: "")
        is ThematicBreak -> MarkdownBlock.Rule
        is BlockQuote -> MarkdownBlock.Quote(children(n).mapNotNull { block(it, level + 1) }.toList())
        is BulletList -> listBlock(n, false, 1, level)
        is OrderedList -> listBlock(n, true, n.startNumber, level)
        is TableBlock -> MarkdownBlock.Table(children(n).flatMap { section -> children(section).filterIsInstance<TableRow>().map { row ->
            children(row).filterIsInstance<TableCell>().map { cell ->
                MarkdownBlock.TableCell(inline(cell), cell.isHeader, cell.alignment?.name?.lowercase())
            }.toList()
        } }.toList())
        is HtmlBlock -> MarkdownBlock.Paragraph(listOf(MarkdownSpan(n.literal ?: "")))
        else -> null
        }
    }
    private fun listBlock(n: ListBlock, ordered: Boolean, start: Int, level: Int) = MarkdownBlock.ListBlock(ordered, start,
        children(n).filterIsInstance<ListItem>().map { item ->
            val marker = children(item).filterIsInstance<TaskListItemMarker>().firstOrNull()
            MarkdownBlock.ListItem(children(item).filterNot { it is TaskListItemMarker }.mapNotNull { block(it, level + 1) }.toList(), marker?.isChecked)
        }.toList())
    private fun inline(n: Node, styles: Set<MarkdownStyle> = emptySet(), url: String? = null, level: Int = 0): List<MarkdownSpan> {
        depth(level)
        return when(n) {
        is Text -> listOf(MarkdownSpan(n.literal ?: "", styles, url))
        is Code -> listOf(MarkdownSpan(n.literal ?: "", styles + MarkdownStyle.INLINE_CODE, url))
        is HtmlInline -> listOf(MarkdownSpan(n.literal ?: "", styles, url))
        is SoftLineBreak, is HardLineBreak -> listOf(MarkdownSpan("\n", styles, url))
        is Image -> listOf(MarkdownSpan(children(n).joinToString("") { flatten(it) }, styles))
        is Link -> children(n).flatMap { inline(it, styles, n.destination?.takeIf(WebLinks::allowed), level + 1) }.toList()
        else -> {
            val next = when(n) {
                is Emphasis -> styles + MarkdownStyle.EMPHASIS
                is StrongEmphasis -> styles + MarkdownStyle.STRONG
                is Strikethrough -> styles + MarkdownStyle.STRIKETHROUGH
                else -> styles
            }
            children(n).flatMap { inline(it, next, url, level + 1) }.toList()
        }
        }
    }
    private fun flatten(n: Node, level: Int = 0): String {
        depth(level)
        return when(n) { is Text -> n.literal ?: ""; is Code -> n.literal ?: ""; is HtmlInline -> n.literal ?: ""; else -> children(n).joinToString("") { flatten(it, level + 1) } }
    }
}
