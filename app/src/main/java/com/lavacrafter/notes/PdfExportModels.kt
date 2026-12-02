// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes

data class NotePdfExportOptions(
    val pageIndices: List<Int>,
    val dpi: Int = PdfExportDpiPreset.DPI_300.dpi,
    val colorMode: PdfExportColorMode = PdfExportColorMode.COLOR,
)

enum class PdfExportDpiPreset(val dpi: Int) {
    DPI_150(150),
    DPI_300(300),
    DPI_600(600),
}

enum class PdfExportColorMode {
    COLOR,
    GRAYSCALE,
}

data class PdfPageSelectionResult(
    val pageIndices: List<Int>,
    val normalizedText: String,
)

fun parsePdfPageSelection(input: String, pageCount: Int): Result<PdfPageSelectionResult> {
    if (pageCount <= 0) {
        return Result.failure(IllegalArgumentException("No pages to export."))
    }

    val trimmed = input.trim()
    if (trimmed.isBlank()) {
        return Result.failure(IllegalArgumentException("Page selection is empty."))
    }

    val selected = LinkedHashSet<Int>()
    val fragments = trimmed.split(',')
    fragments.forEach { rawFragment ->
        val fragment = rawFragment.trim()
        if (fragment.isBlank()) {
            return Result.failure(IllegalArgumentException("Empty page selection fragment."))
        }
        when (fragment.lowercase()) {
            "all" -> selected.addAll(0 until pageCount)
            "only odds", "odds", "odd" -> selected.addAll((0 until pageCount).filter { (it + 1) % 2 == 1 })
            "only even", "evens", "even" -> selected.addAll((0 until pageCount).filter { (it + 1) % 2 == 0 })
            else -> {
                val rangeMatch = Regex("^(\\d+)\\s*-\\s*(\\d+)$").matchEntire(fragment)
                if (rangeMatch != null) {
                    val start = rangeMatch.groupValues[1].toIntOrNull()
                    val end = rangeMatch.groupValues[2].toIntOrNull()
                    if (start == null || end == null || start <= 0 || end <= 0 || start > end || end > pageCount) {
                        return Result.failure(IllegalArgumentException("Invalid page range: $fragment"))
                    }
                    selected.addAll((start - 1)..(end - 1))
                    return@forEach
                }

                val pageNumber = fragment.toIntOrNull()
                if (pageNumber == null || pageNumber <= 0 || pageNumber > pageCount) {
                    return Result.failure(IllegalArgumentException("Invalid page selection fragment: $fragment"))
                }
                selected += pageNumber - 1
            }
        }
    }

    val ordered = selected.sorted()
    if (ordered.isEmpty()) {
        return Result.failure(IllegalArgumentException("No pages selected."))
    }

    return Result.success(
        PdfPageSelectionResult(
            pageIndices = ordered,
            normalizedText = canonicalPdfPageSelection(ordered),
        )
    )
}

private fun canonicalPdfPageSelection(pageIndices: List<Int>): String {
    if (pageIndices.isEmpty()) return ""
    val ranges = mutableListOf<String>()
    var start = pageIndices.first()
    var previous = start
    for (index in pageIndices.drop(1)) {
        if (index == previous + 1) {
            previous = index
        } else {
            ranges += formatPageRange(start, previous)
            start = index
            previous = index
        }
    }
    ranges += formatPageRange(start, previous)
    return ranges.joinToString(",")
}

private fun formatPageRange(startIndex: Int, endIndex: Int): String {
    val startPage = startIndex + 1
    val endPage = endIndex + 1
    return if (startPage == endPage) startPage.toString() else "$startPage-$endPage"
}
