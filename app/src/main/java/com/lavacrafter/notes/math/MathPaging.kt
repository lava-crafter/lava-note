// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

fun List<MathWidget>.widgetsOnPage(pageIndex: Int): List<MathWidget> {
    return filter { it.pageIndex == pageIndex }
}

fun List<MathWidget>.pageWidgetIndices(pageIndex: Int): List<Int> {
    return indices.filter { index -> this[index].pageIndex == pageIndex }
}

fun List<MathWidget>.pageWidgetAt(pageIndex: Int, pageLocalIndex: Int): MathWidget? {
    return widgetsOnPage(pageIndex).getOrNull(pageLocalIndex)
}

fun List<MathWidget>.pageGlobalIndex(pageIndex: Int, pageLocalIndex: Int): Int? {
    return pageWidgetIndices(pageIndex).getOrNull(pageLocalIndex)
}

fun MathWidget.withPageIndex(pageIndex: Int): MathWidget {
    return if (this.pageIndex == pageIndex) this else copy(pageIndex = pageIndex)
}