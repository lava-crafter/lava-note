// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.net.Uri
import kotlinx.coroutines.runBlocking

/** Device tests seed notes from plain test methods; [PdfImportService.import] is suspend since #141 PR7. */
internal fun PdfImportService.importBlocking(
    noteId: Long,
    branchId: String,
    sourceUri: Uri,
    insertAtPageIndex: Int?,
): PdfImportResult? = runBlocking { import(noteId, branchId, sourceUri, insertAtPageIndex) }
