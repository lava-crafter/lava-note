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
import kotlinx.serialization.Serializable

internal enum class PdfRenderQuality {
    LOW,
    MEDIUM,
    NEAR_HIGH,
    HIGH,
    ;

    val usesHighQualityRaster: Boolean
        get() = this == NEAR_HIGH || this == HIGH
}

/** Increment when reconstructible bitmap semantics or raster output changes. */
internal const val PDF_BITMAP_CACHE_VERSION: Int = 2

internal enum class PdfRenderRequestClass {
    VISIBLE_FOREGROUND,
    VISIBLE_FALLBACK,
    MOTION_REFINEMENT,
    IDLE_GUARD_BAND,
    NEARBY_PREFETCH,
}

internal val PdfRenderRequestClass.isSpeculative: Boolean
    get() = this == PdfRenderRequestClass.IDLE_GUARD_BAND ||
        this == PdfRenderRequestClass.NEARBY_PREFETCH

@Serializable
internal data class PdfSourceRevision(
    val canonicalPath: String,
    val fileLength: Long,
    val lastModified: Long,
) {
    companion object {
        fun from(file: File): PdfSourceRevision {
            return PdfSourceRevision(
                canonicalPath = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath),
                fileLength = file.length(),
                lastModified = file.lastModified(),
            )
        }

        fun unversioned(sourcePath: String): PdfSourceRevision {
            return PdfSourceRevision(sourcePath, -1L, -1L)
        }
    }
}

internal enum class PdfSnapshotRequestStatus {
    CACHE_HIT,
    ENQUEUED,
    IN_FLIGHT,
    COOLDOWN,
    REJECTED,
}

/** Why a request could not be admitted. Transient values must not be cached by callers. */
internal enum class PdfSnapshotRejectionReason {
    BACKEND_DISABLED,
    SOURCE_MISSING,
    SOURCE_REVISION_CHANGED,
    STALE_GENERATION,
    QUEUE_PRUNED,
    CACHE_BUDGET,
    HARD_CEILING,
    BITMAP_TOO_LARGE,
    SOURCE_INVALID,
}

internal data class PdfSnapshotRequestResult(
    val status: PdfSnapshotRequestStatus,
    val snapshot: PdfBitmapSnapshot? = null,
    val retryAtUptimeMs: Long? = null,
    val rejectionReason: PdfSnapshotRejectionReason? = null,
)

/** Result of one native raster attempt. Failures remain classifiable across the backend boundary. */
internal sealed interface PdfBackendRenderResult {
    data class Success(val bitmap: Bitmap) : PdfBackendRenderResult
    data object OutOfMemory : PdfBackendRenderResult
    data class RenderError(val cause: Throwable? = null) : PdfBackendRenderResult
    data object InvalidSourceOrPage : PdfBackendRenderResult
    data object StaleOrCanceled : PdfBackendRenderResult
}

internal enum class PdfCacheAdmissionResult {
    ADMITTED,
    TOO_LARGE,
    PROTECTED_BUDGET,
    SPECULATIVE_NO_SPACE,
    HARD_CEILING,
    NO_SPACE,
    STALE_OR_CANCELED,
}

internal enum class PdfRenderFailureReason {
    OUT_OF_MEMORY,
    RENDER_ERROR,
    INVALID_SOURCE_OR_PAGE,
    STALE_OR_CANCELED,
    CACHE_TOO_LARGE,
    CACHE_PROTECTED_BUDGET,
    CACHE_SPECULATIVE_NO_SPACE,
    CACHE_HARD_CEILING,
    CACHE_NO_SPACE,
}

internal data class PdfRenderRetryEvent(
    val identity: PdfPageIdentity,
    val viewportId: Long,
    val generation: Long,
    val delayMs: Long,
    val reason: PdfRenderFailureReason,
)

internal data class PdfSnapshotCachedEvent(
    val cacheKey: PdfBitmapCacheKey,
    val viewportId: Long,
    val generation: Long,
    val requestClass: PdfRenderRequestClass,
    val visible: Boolean,
    val canvasPageIndex: Int,
)

internal enum class PdfSourceValidationStatus {
    PENDING,
    VALID,
    INVALID,
}

internal data class PdfSourceValidationKey(
    val identity: PdfPageIdentity,
    val sourceRevision: PdfSourceRevision,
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
    /** Conservative ARGB_8888 reservation until Pdfium returns its actual allocation. */
    val estimatedBytes: Long = request.reservedBitmapBytes(),
)

@Serializable
internal data class PdfPageIdentity(
    val noteId: Long,
    val sourcePath: String,
    val pageIndex: Int,
)

internal data class PdfBitmapCacheKey(
    val identity: PdfPageIdentity,
    val sourceRevision: PdfSourceRevision = PdfSourceRevision.unversioned(identity.sourcePath),
    val widthPx: Int,
    val heightPx: Int,
    val quality: PdfRenderQuality,
    /** Actual raster scale represented by the bitmap. Never treat this as final demand. */
    val scaleBucket: Float,
    val isWholePage: Boolean,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val cacheVersion: Int = PDF_BITMAP_CACHE_VERSION,
) {
    val actualScaleBucket: Float get() = scaleBucket
}

internal data class PdfRenderRequest(
    val identity: PdfPageIdentity,
    val sourceFile: File,
    val sourceRevision: PdfSourceRevision = PdfSourceRevision.from(sourceFile),
    val canvasPageIndex: Int = identity.pageIndex,
    val widthPx: Int,
    val heightPx: Int,
    val quality: PdfRenderQuality,
    /** Actual scale passed to Pdfium for this request. */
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
    val requestClass: PdfRenderRequestClass = PdfRenderRequestClass.VISIBLE_FOREGROUND,
    /** Final physical-pixel scale required by the current Canvas viewport. */
    val requiredScaleBucket: Float = scaleBucket,
) {
    val actualScaleBucket: Float get() = scaleBucket

    fun reservedBitmapBytes(): Long {
        val width = widthPx.toLong().coerceAtLeast(1L)
        val height = heightPx.toLong().coerceAtLeast(1L)
        if (width > Long.MAX_VALUE / height / 4L) return Long.MAX_VALUE
        val argbBytes = width * height * 4L
        // Pdfium uses ARGB_8888, but reserve alignment/headroom so in-flight work
        // remains below the process ceiling even if allocation is padded.
        return if (argbBytes > Long.MAX_VALUE - 64L * 1024L) Long.MAX_VALUE else argbBytes + 64L * 1024L
    }

    fun cacheKey(): PdfBitmapCacheKey {
        return PdfBitmapCacheKey(
            identity = identity,
            sourceRevision = sourceRevision,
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
