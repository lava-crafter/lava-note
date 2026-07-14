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
