// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import android.graphics.Bitmap
import java.io.File
import kotlinx.serialization.Serializable

@Serializable
internal data class PdfSourceRevision(
    val canonicalPath: String,
    val fileLength: Long,
    val lastModified: Long,
) {
    companion object {
        fun from(file: File): PdfSourceRevision = PdfSourceRevision(
            canonicalPath = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath),
            fileLength = file.length(),
            lastModified = file.lastModified(),
        )

        fun unversioned(sourcePath: String): PdfSourceRevision = PdfSourceRevision(sourcePath, -1L, -1L)
    }
}

/** Result of one native raster attempt. Failures remain classifiable across the backend boundary. */
internal sealed interface PdfBackendRenderResult {
    data class Success(val bitmap: Bitmap) : PdfBackendRenderResult
    data object OutOfMemory : PdfBackendRenderResult
    data class RenderError(val cause: Throwable? = null) : PdfBackendRenderResult
    data object InvalidSource : PdfBackendRenderResult
    data object InvalidPage : PdfBackendRenderResult
    data object StaleOrCanceled : PdfBackendRenderResult
}

@Serializable
internal data class PdfPageIdentity(
    val noteId: Long,
    val sourcePath: String,
    val pageIndex: Int,
)
