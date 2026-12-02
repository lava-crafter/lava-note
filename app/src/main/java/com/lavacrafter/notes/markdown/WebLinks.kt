// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.markdown

import java.net.URI

data class WebLinkRange(val start: Int, val end: Int, val url: String)

object WebLinks {
    private val detector = Regex("https?://[^\\s<>\"'\\u0000-\\u001f\\u007f]+", RegexOption.IGNORE_CASE)
    fun allowed(url: String): Boolean {
        if (url.isEmpty() || url.any { Character.isISOControl(it) || it.isWhitespace() }) return false
        return try {
            val uri = URI(url)
            uri.scheme?.lowercase() in setOf("http", "https") && uri.rawAuthority != null &&
                uri.host != null && uri.rawUserInfo == null
        } catch (_: Exception) { false }
    }
    fun find(text: String): List<WebLinkRange> = detector.findAll(text).mapNotNull { match ->
        var end = match.range.last + 1
        while (end > match.range.first) {
            val last = text[end - 1]
            if (last in ".,;:!?。，；：！？") { end--; continue }
            val opening = when (last) { ')' -> '('; ']' -> '['; '}' -> '{'; else -> null } ?: break
            val value = text.substring(match.range.first, end)
            if (value.count { it == last } <= value.count { it == opening }) break
            end--
        }
        val url = text.substring(match.range.first, end)
        if (allowed(url)) WebLinkRange(match.range.first, end, url) else null
    }.toList()
}
