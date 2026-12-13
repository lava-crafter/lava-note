// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.util.Log
import com.lavacrafter.notes.BuildConfig
import java.io.File

internal fun File.isImmutableNoteAssetFile(): Boolean {
    val normalizedName = name.lowercase()
    return !normalizedName.endsWith(".tmp") &&
        !normalizedName.endsWith(".bak") &&
        !normalizedName.endsWith(".backup")
}

internal object AssetDiagnostics {
    private const val TAG = "NoteAssets"

    /** One line per note copy, debug builds only. */
    fun noteCopy(target: String, files: Int, millis: Long) {
        if (BuildConfig.DEBUG) Log.d(TAG, "noteCopy target=$target files=$files millis=$millis")
    }

    fun gcDeleted(file: File, reason: String) {
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "assetGc deleted=${file.absolutePath} reason=$reason")
        }
    }

    fun gcKept(file: File, references: Int) {
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "assetGc kept=${file.absolutePath} references=$references")
        }
    }

    fun gcFailed(file: File) {
        if (BuildConfig.DEBUG) {
            Log.w(TAG, "assetGc failed=${file.absolutePath} reason=delete_failed")
        }
    }

    /**
     * One line per branch whose two stores disagree on which assets they reference, in every
     * build: while the legacy files are still kept this is evidence about the page store, and the GC keeps both sides' assets.
     */
    fun gcSourceDivergence(noteId: Long, branchId: String, legacy: BranchReferences, pageStore: BranchReferences) {
        val legacyPaths = legacy.pdf.keys.map { "pdf/$it" } + legacy.images.keys.map { "images/$it" }
        val pagePaths = pageStore.pdf.keys.map { "pdf/$it" } + pageStore.images.keys.map { "images/$it" }
        val onlyLegacy = legacyPaths - pagePaths.toSet()
        val onlyPageStore = pagePaths - legacyPaths.toSet()
        if (onlyLegacy.isEmpty() && onlyPageStore.isEmpty()) return
        Log.w(
            TAG,
            "assetGc divergence noteId=$noteId branchId=$branchId onlyLegacy=${onlyLegacy.size} " +
                "onlyPageStore=${onlyPageStore.size} first=${(onlyLegacy + onlyPageStore).take(3)}",
        )
    }

    fun gcSkipped(noteId: Long, reason: String) {
        if (BuildConfig.DEBUG) {
            Log.w(TAG, "assetGc skipped noteId=$noteId reason=$reason")
        }
    }
}
