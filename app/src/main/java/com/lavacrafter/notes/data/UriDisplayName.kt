// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns

/** The provider's display name for [uri], or null when it has none or cannot be asked. */
internal fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        cursor.takeIf { column >= 0 && it.moveToFirst() }?.getString(column)
    }
}.getOrNull()
