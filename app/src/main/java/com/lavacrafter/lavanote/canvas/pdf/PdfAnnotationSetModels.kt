package com.lavacrafter.notes.canvas.pdf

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

import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.StrokeData

internal data class ShapeObjectData(
    val id: Long,
    val pageIndex: Int,
)

internal data class TextBoxData(
    val id: Long,
    val pageIndex: Int,
    val text: String,
)

internal data class PdfAnnotationSet(
    val annotationSetId: Long,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    val visible: Boolean,
    val active: Boolean,
    val pages: List<PdfAnnotationPage>,
)

internal data class PdfAnnotationPage(
    val pageIndex: Int,
    val strokes: List<StrokeData>,
    val shapes: List<ShapeObjectData>,
    val textBoxes: List<TextBoxData>,
    val imageObjects: List<ImageObjectData>,
)
