// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import android.content.Intent
import android.net.Uri

private const val PDF_MIME_TYPE = "application/pdf"

/** A validated request to import a PDF selected by another Android application. */
data class ExternalPdfOpenRequest(val uri: Uri)

fun Intent.externalPdfOpenRequestOrNull(): ExternalPdfOpenRequest? {
    if (action != Intent.ACTION_VIEW) return null
    if (type != PDF_MIME_TYPE) return null
    return data?.let(::ExternalPdfOpenRequest)
}
