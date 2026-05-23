package com.lavacrafter.notes.data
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


import androidx.ink.strokes.StrokeInput
import android.graphics.RectF
import com.lavacrafter.notes.model.PenMode
import kotlinx.serialization.Serializable

@Serializable
data class PointData(
    val x: Float,
    val y: Float,
    val p: Float,
    val t: Long,
    val tiltRadians: Float = StrokeInput.NO_TILT,
    val orientationRadians: Float = StrokeInput.NO_ORIENTATION
)

@Serializable
data class StrokeData(
    val id: Int,
    val points: List<PointData>,
    val color: Int,
    val width: Float,
    val toolType: Int,
    val penMode: Int = PenMode.FOUNTAIN_PEN.storageValue,
    val epsilon: Float = 0.1f,
    val strokeUnitLengthCm: Float = StrokeInput.NO_STROKE_UNIT_LENGTH,
    val pageIndex: Int
)

@Serializable
data class NoteOperation(
    val type: OpType,
    val stroke: StrokeData? = null,
    val targetIds: List<Int> = emptyList()
)

@Serializable
enum class OpType {
    ADD,
    REMOVE_MANY,
    CLEAR
}

@Serializable
data class NoteSnapshot(
    val version: Int = 4,
    val strokes: List<StrokeData>,
    val viewportX: Float = 0f,
    val viewportY: Float = 0f,
    val zoom: Float = 1f
)

data class NoteLoadResult(
    val strokes: List<com.lavacrafter.notes.manager.Stroke>,
    val mathWidgets: List<com.lavacrafter.notes.math.MathWidget> = emptyList(),
    val pageContents: List<PageContentData> = emptyList(),
    val imageObjects: List<ImageObjectData> = emptyList(),
    val pdfAnnotationSets: List<PdfAnnotationSetData> = listOf(defaultPdfAnnotationSet()),
    val activePdfAnnotationSetId: String = DEFAULT_PDF_ANNOTATION_SET_ID,
    val pendingOperationCount: Int
)

data class PdfAnnotationSetContent(
    val annotationSetId: String,
    val strokes: List<com.lavacrafter.notes.manager.Stroke> = emptyList(),
    val mathWidgets: List<com.lavacrafter.notes.math.MathWidget> = emptyList(),
    val imageObjects: List<ImageObjectData> = emptyList(),
    val pendingOperationCount: Int = 0,
)

const val DEFAULT_PDF_ANNOTATION_SET_ID = "default"

@Serializable
data class PdfAnnotationSetData(
    val annotationSetId: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    val visible: Boolean = true,
    val active: Boolean = false,
    val colorTag: Int? = null,
    val locked: Boolean = false,
)

@Serializable
data class PdfAnnotationSetSnapshot(
    val version: Int = 1,
    val sets: List<PdfAnnotationSetData> = emptyList(),
)

fun defaultPdfAnnotationSet(now: Long = System.currentTimeMillis()): PdfAnnotationSetData {
    return PdfAnnotationSetData(
        annotationSetId = DEFAULT_PDF_ANNOTATION_SET_ID,
        name = "Default",
        createdAt = now,
        updatedAt = now,
        visible = true,
        active = true,
    )
}

@Serializable
enum class PageContentType {
    STANDARD,
    PDF
}

@Serializable
data class PageContentData(
    val pageIndex: Int,
    val type: PageContentType = PageContentType.STANDARD,
    val sourcePath: String? = null,
    val sourcePageIndex: Int = 0,
    val sourcePageWidth: Float = 0f,
    val sourcePageHeight: Float = 0f
)

@Serializable
data class PageContentSnapshot(
    val version: Int = 1,
    val entries: List<PageContentData> = emptyList()
)

data class PdfImportResult(
    val insertedPageStart: Int,
    val insertedPageCount: Int,
    val sourcePath: String
)

data class ImageImportResult(
    val imageObject: ImageObjectData,
    val sourcePath: String
)

@Serializable
data class ImageObjectData(
    val id: Long,
    val pageIndex: Int,
    val sourcePath: String,
    val xOnPage: Float,
    val yOnPage: Float,
    val width: Float,
    val height: Float,
    val intrinsicWidth: Int = 0,
    val intrinsicHeight: Int = 0,
)

@Serializable
data class ImageObjectSnapshot(
    val version: Int = 1,
    val objects: List<ImageObjectData> = emptyList()
)

fun ImageObjectData.documentBounds(pageTopPx: Float): RectF {
    return RectF(
        xOnPage,
        pageTopPx + yOnPage,
        xOnPage + width,
        pageTopPx + yOnPage + height,
    )
}

@Serializable
data class PdfRectData(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

@Serializable
data class PdfTextSpanData(
    val text: String,
    val pageIndex: Int,
    val order: Int,
    val bounds: PdfRectData
)
