// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.markdown

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp

@Composable
fun MarkdownContent(
    document: MarkdownDocument,
    onOpenWebLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    SelectionContainer {
        Column(modifier) {
            document.blocks.forEach { block -> BlockView(block, onOpenWebLink) }
        }
    }
}

@Composable
fun PlainTextContent(text: String, onOpenWebLink: (String) -> Unit, modifier: Modifier = Modifier) {
    SelectionContainer {
        Text(links(text, onOpenWebLink), modifier, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun BlockView(block: MarkdownBlock, onOpen: (String) -> Unit) {
    when (block) {
        is MarkdownBlock.Heading -> Text(inline(block.content, onOpen), style = when (block.level) {
            1 -> MaterialTheme.typography.headlineMedium; 2 -> MaterialTheme.typography.headlineSmall
            3 -> MaterialTheme.typography.titleLarge; 4 -> MaterialTheme.typography.titleMedium
            else -> MaterialTheme.typography.titleSmall
        }, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(vertical = 6.dp))
        is MarkdownBlock.Paragraph -> Text(inline(block.content, onOpen), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(vertical = 4.dp))
        is MarkdownBlock.Code -> Text(block.text, Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp), color = MaterialTheme.colorScheme.onSurface, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
        is MarkdownBlock.Rule -> HorizontalDivider(Modifier.padding(vertical = 8.dp))
        is MarkdownBlock.Quote -> Row(Modifier.padding(vertical = 4.dp)) {
            VerticalDivider(Modifier.heightIn(min = 24.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Column(Modifier.padding(start = 10.dp)) { block.content.forEach { BlockView(it, onOpen) } }
        }
        is MarkdownBlock.ListBlock -> Column {
            block.items.forEachIndexed { index, item ->
                Row(Modifier.padding(start = 12.dp, top = 2.dp, bottom = 2.dp)) {
                    val marker = item.checked?.let { if (it) "☑" else "☐" } ?: if (block.ordered) "${block.start + index}." else "•"
                    Text(marker, Modifier.padding(end = 8.dp), color = MaterialTheme.colorScheme.onSurface)
                    Column { item.content.forEach { BlockView(it, onOpen) } }
                }
            }
        }
        is MarkdownBlock.Table -> Column(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
            val columns = block.rows.maxOfOrNull { it.size } ?: 0
            block.rows.forEach { row ->
                Row {
                    repeat(columns) { index ->
                        val cell = row.getOrNull(index)
                        Text(inline(cell?.content.orEmpty(), onOpen), Modifier.width(160.dp).padding(horizontal = 8.dp, vertical = 6.dp),
                             color = MaterialTheme.colorScheme.onSurface,
                             textAlign = when (cell?.alignment) {
                                 "right" -> androidx.compose.ui.text.style.TextAlign.End
                                 "center" -> androidx.compose.ui.text.style.TextAlign.Center
                                 else -> androidx.compose.ui.text.style.TextAlign.Start
                             },
                             style = if (cell?.header == true) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium)
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun inline(spans: List<MarkdownSpan>, onOpen: (String) -> Unit): androidx.compose.ui.text.AnnotatedString {
    val linkColor = MaterialTheme.colorScheme.primary
    return buildAnnotatedString {
    spans.forEach { span ->
        val start = length
        append(span.text)
        val decoration = if (MarkdownStyle.STRIKETHROUGH in span.styles) TextDecoration.LineThrough else null
        addStyle(SpanStyle(
            fontWeight = if (MarkdownStyle.STRONG in span.styles) FontWeight.Bold else FontWeight.Normal,
            fontStyle = if (MarkdownStyle.EMPHASIS in span.styles) androidx.compose.ui.text.font.FontStyle.Italic else androidx.compose.ui.text.font.FontStyle.Normal,
            textDecoration = decoration,
            fontFamily = if (MarkdownStyle.INLINE_CODE in span.styles) FontFamily.Monospace else FontFamily.Default,
        ), start, length)
        span.url?.takeIf(WebLinks::allowed)?.let { url ->
            addLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))) { link ->
                (link as? LinkAnnotation.Url)?.url?.takeIf(WebLinks::allowed)?.let(onOpen)
            }, start, length)
        }
    }
    }
}

@Composable
private fun links(text: String, onOpen: (String) -> Unit): androidx.compose.ui.text.AnnotatedString {
    val linkColor = MaterialTheme.colorScheme.primary
    return buildAnnotatedString {
    var cursor = 0
    WebLinks.find(text).forEach { found ->
        append(text.substring(cursor, found.start))
        val start = length
        append(text.substring(found.start, found.end))
        val url = found.url
        addLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))) { link ->
            (link as? LinkAnnotation.Url)?.url?.takeIf(WebLinks::allowed)?.let(onOpen)
        }, start, length)
        cursor = found.end
    }
    append(text.substring(cursor))
    }
}
