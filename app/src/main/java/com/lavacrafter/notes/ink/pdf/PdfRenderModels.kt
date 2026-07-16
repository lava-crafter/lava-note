package com.lavacrafter.notes.ink.pdf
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


import android.graphics.Bitmap
import java.io.File

internal enum class PdfRenderQuality {
    LOW,
    MEDIUM,
    HIGH,
}

internal enum class PdfSnapshotRequestStatus {
    CACHE_HIT,
    ENQUEUED,
    IN_FLIGHT,
    COOLDOWN,
    REJECTED,
}

internal data class PdfSnapshotRequestResult(
    val status: PdfSnapshotRequestStatus,
    val snapshot: PdfBitmapSnapshot? = null,
    val retryAtUptimeMs: Long? = null,
)

internal enum class PdfSourceValidationStatus {
    PENDING,
    VALID,
    INVALID,
}

internal data class PdfSourceValidationKey(
    val identity: PdfPageIdentity,
    val canonicalPath: String,
    val fileLength: Long,
    val lastModified: Long,
    val expectedWidthBits: Int,
    val expectedHeightBits: Int,
)

internal data class PdfRenderJob(
    val request: PdfRenderRequest,
    val priority: Int,
    val generation: Long,
    val distanceToViewport: Float,
    val directionBias: Int,
    val enqueuedAtUptimeMs: Long,
)

internal data class PdfPageIdentity(
    val noteId: Long,
    val sourcePath: String,
    val pageIndex: Int,
)

internal data class PdfBitmapCacheKey(
    val identity: PdfPageIdentity,
    val widthPx: Int,
    val heightPx: Int,
    val quality: PdfRenderQuality,
    val scaleBucket: Float,
    val isWholePage: Boolean,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
)

internal data class PdfRenderRequest(
    val identity: PdfPageIdentity,
    val sourceFile: File,
    val canvasPageIndex: Int = identity.pageIndex,
    val widthPx: Int,
    val heightPx: Int,
    val quality: PdfRenderQuality,
    val scaleBucket: Float,
    val visible: Boolean,
    val nearVisible: Boolean,
    val isWholePage: Boolean = false,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val pageLocalLeft: Float = 0f,
    val pageLocalTop: Float = 0f,
    val nativeWidthPoints: Int = 0,
    val nativeHeightPoints: Int = 0,
    val fullWidthPx: Int = widthPx,
    val fullHeightPx: Int = heightPx,
    val viewportId: Long = 0L,
) {
    fun cacheKey(): PdfBitmapCacheKey {
        return PdfBitmapCacheKey(
            identity = identity,
            widthPx = widthPx,
            heightPx = heightPx,
            quality = quality,
            scaleBucket = scaleBucket,
            isWholePage = isWholePage,
            offsetX = offsetX,
            offsetY = offsetY,
        )
    }
}

internal data class PdfBitmapSnapshot(
    val cacheKey: PdfBitmapCacheKey,
    val bitmap: Bitmap,
    val renderWidthPx: Int,
    val renderHeightPx: Int,
    val createdAtUptimeMs: Long,
)

internal data class PdfResolvedSnapshotCoverage(
    val snapshot: PdfBitmapSnapshot,
    val region: PdfPageTileRect,
)

internal data class PdfResolvedHighQualityCoverage(
    val coveredRegions: List<PdfResolvedSnapshotCoverage>,
    val uncoveredRegions: List<PdfPageTileRect>,
) {
    val isComplete: Boolean get() = uncoveredRegions.isEmpty()
}
