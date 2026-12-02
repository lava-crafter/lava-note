// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.net.Uri
import java.io.File

internal fun resolveSourceFileName(uri: Uri): String {
    val candidate = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    return candidate ?: "imported"
}

internal fun String.sanitizeFileName(): String {
    return replace(Regex("[^A-Za-z0-9._-]"), "_")
}

internal fun File.uniqueFileName(preferredName: String): String {
    val safeName = preferredName.ifBlank { "imported" }
    val dotIndex = safeName.lastIndexOf('.').takeIf { it > 0 }
    val baseName = dotIndex?.let { safeName.substring(0, it) } ?: safeName
    val extension = dotIndex?.let { safeName.substring(it) }.orEmpty()
    var candidate = safeName
    var suffix = 1
    while (File(this, candidate).exists()) {
        candidate = "$baseName-$suffix$extension"
        suffix += 1
    }
    return candidate
}

internal fun normalizedSupportedImageExtension(extension: String?): String? {
    return when (extension?.lowercase()) {
        "jpg", "jpeg" -> "jpg"
        "png" -> "png"
        "webp" -> "webp"
        "bmp" -> "bmp"
        else -> null
    }
}
