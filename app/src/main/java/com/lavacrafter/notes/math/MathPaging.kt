package com.lavacrafter.notes.math
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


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