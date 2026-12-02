// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.pdf

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun defaultPdfExportFileName(noteTitle: String?): String {
    val safeTitle = noteTitle
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
        ?.replace(Regex("\\s+"), "_")
        ?.trim('_', '.', ' ')
        ?.takeIf { it.isNotBlank() }
        ?: "note"
    val date = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
    return "${safeTitle}_$date.pdf"
}
