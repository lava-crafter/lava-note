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
import com.lavacrafter.notes.model.PressureResponse
import com.lavacrafter.notes.model.StrokeCoordinateSpace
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
    val pageIndex: Int,
    val pageId: Long = 0L,
    val coordinateSpace: StrokeCoordinateSpace = StrokeCoordinateSpace.DocumentGlobal,
    val pressureResponse: PressureResponse = PressureResponse(),
)

@Serializable
data class NoteOperation(
    val type: OpType,
    val stroke: StrokeData? = null,
    val targetIds: List<Int> = emptyList()
)

data class BranchNoteMutation(
    val branchId: String,
    val type: OpType,
    val stroke: com.lavacrafter.notes.manager.Stroke? = null,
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
    val version: Int = 5,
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
    val noteBranches: List<NoteBranchMeta> = listOf(defaultNoteBranch()),
    val activeNoteBranchId: String = DEFAULT_NOTE_BRANCH_ID,
    val pendingOperationCount: Int
)

data class NoteBranchContent(
    val branchId: String,
    val pageContents: List<PageContentData> = emptyList(),
    val strokes: List<com.lavacrafter.notes.manager.Stroke> = emptyList(),
    val mathWidgets: List<com.lavacrafter.notes.math.MathWidget> = emptyList(),
    val imageObjects: List<ImageObjectData> = emptyList(),
    val pendingOperationCount: Int = 0,
)

data class NoteBranchDeleteResult(
    val branches: List<NoteBranchMeta>,
    val deletedBranchId: String?,
    val activeBranchId: String,
)

const val DEFAULT_NOTE_BRANCH_ID = "main"

@Serializable
data class NoteBranchMeta(
    val branchId: String,
    val displayName: String,
    val createdAt: Long,
    val updatedAt: Long,
    val sourceBranchId: String? = null,
    val icon: String? = null,
    val color: String? = null,
    val isActive: Boolean = false,
)

@Serializable
data class NoteBranchSnapshot(
    val version: Int = 2,
    val activeBranchId: String = DEFAULT_NOTE_BRANCH_ID,
    val branches: List<NoteBranchMeta> = emptyList(),
)

fun defaultNoteBranch(now: Long = System.currentTimeMillis()): NoteBranchMeta {
    return NoteBranchMeta(
        branchId = DEFAULT_NOTE_BRANCH_ID,
        displayName = "Main",
        createdAt = now,
        updatedAt = now,
        isActive = true,
    )
}

@Serializable
enum class PageContentType {
    STANDARD,
    PDF
}

@Serializable
enum class NotePageKind {
    STANDARD,
    PDF,
}

@Serializable
enum class PageSizeUnit {
    CANVAS_PX,
}

@Serializable
data class PageSizeData(
    val width: Float = DEFAULT_PAGE_WIDTH_PX,
    val height: Float = DEFAULT_PAGE_HEIGHT_PX,
    val unit: PageSizeUnit = PageSizeUnit.CANVAS_PX,
) {
    init {
        require(width > 0f && width.isFinite())
        require(height > 0f && height.isFinite())
    }
}

@Serializable
enum class PageBackgroundKind {
    BLANK,
    LINED,
    GRID,
    DOT,
    CORNELL,
    CUSTOM_IMAGE,
    PDF_PAGE,
}

@Serializable
data class PageBackgroundData(
    val kind: PageBackgroundKind = PageBackgroundKind.BLANK,
    val templateId: String? = null,
    val params: Map<String, String> = emptyMap(),
    val assetPath: String? = null,
    val pdfSourcePageIndex: Int? = null,
    val pdfSourceWidth: Float? = null,
    val pdfSourceHeight: Float? = null,
    /** 1 means the dimensions were read from the referenced PDF. */
    val pdfSourceMetricsVersion: Int = 0,
)

/** Metadata is usable only when it came from the referenced PDF and matches its page geometry. */
fun PageBackgroundData.hasVerifiedPdfSourceMetrics(pageWidth: Float, pageHeight: Float): Boolean {
    val width = pdfSourceWidth
    val height = pdfSourceHeight
    if (pdfSourceMetricsVersion < 1 || width == null || height == null ||
        !width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f ||
        !pageWidth.isFinite() || !pageHeight.isFinite() || pageWidth <= 0f || pageHeight <= 0f) {
        return false
    }
    // A persisted page size is a rendering transform only after it has been verified against
    // the source dimensions.  Do not use legacy/fallback dimensions as an authority.
    return kotlin.math.abs(pageWidth - width) <= 0.5f && kotlin.math.abs(pageHeight - height) <= 0.5f
}

@Serializable
data class NotePageDefaults(
    val defaultPageSize: PageSizeData = PageSizeData(),
    val defaultBackground: PageBackgroundData = PageBackgroundData(),
) {
    init {
        require(defaultBackground.kind != PageBackgroundKind.PDF_PAGE) {
            "PDF backgrounds require a page-specific source"
        }
        require(defaultBackground.kind != PageBackgroundKind.CUSTOM_IMAGE) {
            "Asset-backed backgrounds cannot be used as page defaults"
        }
    }
}

internal fun PageBackgroundData.withLegacyCornellAsBlank(): PageBackgroundData =
    if (kind == PageBackgroundKind.CORNELL) PageBackgroundData(kind = PageBackgroundKind.BLANK) else this

internal fun NotePageDefaults.withLegacyCornellAsBlank(): NotePageDefaults =
    copy(defaultBackground = defaultBackground.withLegacyCornellAsBlank())

internal fun PageContentData.withLegacyCornellAsBlank(): PageContentData =
    copy(background = background.withLegacyCornellAsBlank())

@Serializable
data class PageIdAllocatorState(
    val nextPageId: Long = 1L,
    /**
     * The note's next image object ID (#141 I4, I7); zero until the first allocation after this
     * field was added, which recovers it from every branch. Never reused, so undo cannot restore an
     * image whose ID a newer image took.
     */
    val nextImageObjectId: Long = 0L,
)

@Serializable
data class PageContentData(
    val pageId: Long = 0L,
    val pageIndex: Int = 0,
    val pageKind: NotePageKind = NotePageKind.STANDARD,
    val pageSize: PageSizeData = PageSizeData(),
    val background: PageBackgroundData = PageBackgroundData(),
    val createdAt: Long = 0L,
    val updatedAt: Long = createdAt,
) {
    constructor(
        pageIndex: Int,
        type: PageContentType,
        sourcePath: String? = null,
        sourcePageIndex: Int = 0,
        sourcePageWidth: Float = 0f,
        sourcePageHeight: Float = 0f,
    ) : this(
        pageIndex = pageIndex,
        pageKind = if (type == PageContentType.PDF) NotePageKind.PDF else NotePageKind.STANDARD,
        pageSize = PageSizeData(
            width = sourcePageWidth.takeIf { it > 0f } ?: DEFAULT_PAGE_WIDTH_PX,
            height = sourcePageHeight.takeIf { it > 0f } ?: DEFAULT_PAGE_HEIGHT_PX,
        ),
        background = if (type == PageContentType.PDF) {
            PageBackgroundData(
                kind = PageBackgroundKind.PDF_PAGE,
                assetPath = sourcePath,
                pdfSourcePageIndex = sourcePageIndex,
                pdfSourceWidth = sourcePageWidth.takeIf { it > 0f },
                pdfSourceHeight = sourcePageHeight.takeIf { it > 0f },
            )
        } else {
            PageBackgroundData()
        },
    )

    val type: PageContentType
        get() = if (pageKind == NotePageKind.PDF || background.kind == PageBackgroundKind.PDF_PAGE) {
            PageContentType.PDF
        } else {
            PageContentType.STANDARD
        }

    val sourcePath: String?
        get() = background.assetPath

    val sourcePageIndex: Int
        get() = background.pdfSourcePageIndex ?: 0

    val sourcePageWidth: Float
        get() = background.pdfSourceWidth ?: 0f

    val sourcePageHeight: Float
        get() = background.pdfSourceHeight ?: 0f
}

@Serializable
data class PageContentSnapshot(
    val version: Int = 2,
    val entries: List<PageContentData> = emptyList()
)

@Serializable
data class NotePageDefaultsSnapshot(
    val version: Int = 1,
    val defaults: NotePageDefaults = NotePageDefaults(),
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
    val pageId: Long = 0L,
    val sourcePath: String,
    val xOnPage: Float,
    val yOnPage: Float,
    val width: Float,
    val height: Float,
    val intrinsicWidth: Int = 0,
    val intrinsicHeight: Int = 0,
    val rotationDegrees: Float = 0f,
    val crop: ImageCropRect = ImageCropRect(),
) {
    val fullSourceWidth: Float get() = width / crop.width
    val fullSourceHeight: Float get() = height / crop.height
}

@Serializable
data class ImageCropRect(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    fun isValid(): Boolean = left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() &&
        left >= 0f && top >= 0f && right <= 1f && bottom <= 1f && width > 0f && height > 0f
}

data class PageOperationResult(
    val pageContents: List<PageContentData>,
    val affectedPageId: Long,
)

const val DEFAULT_PAGE_WIDTH_PX = 794f
const val DEFAULT_PAGE_HEIGHT_PX = 1123f

@Serializable
data class ImageObjectSnapshot(
    val version: Int = 2,
    val objects: List<ImageObjectData> = emptyList()
)

fun ImageObjectData.documentBounds(pageTopPx: Float, pageLeftPx: Float = 0f): RectF {
    return RectF(
        pageLeftPx + xOnPage,
        pageTopPx + yOnPage,
        pageLeftPx + xOnPage + width,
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
