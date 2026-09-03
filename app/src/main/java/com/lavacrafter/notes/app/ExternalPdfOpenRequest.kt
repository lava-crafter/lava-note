package com.lavacrafter.notes.app

import android.content.Intent
import android.net.Uri

/** A validated request to import a PDF selected by another Android application. */
data class ExternalPdfOpenRequest(val uri: Uri)

fun Intent.externalPdfOpenRequestOrNull(): ExternalPdfOpenRequest? {
    if (action != Intent.ACTION_VIEW) return null
    return data?.let(::ExternalPdfOpenRequest)
}
