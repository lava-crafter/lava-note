package com.lavacrafter.notes.data

import android.system.Os
import android.util.Log
import com.lavacrafter.notes.BuildConfig
import java.io.File
import java.io.IOException

/** Copy behavior used when duplicating immutable, app-private note assets. */
enum class AssetCopyMode {
    HARD_LINK,
    COPY,
}

fun linkOrCopyImmutableAsset(source: File, target: File): AssetCopyMode {
    return linkOrCopyImmutableAsset(source, target) { sourcePath, targetPath ->
        Os.link(sourcePath, targetPath)
    }
}

internal fun linkOrCopyImmutableAsset(
    source: File,
    target: File,
    hardLink: (sourcePath: String, targetPath: String) -> Unit,
): AssetCopyMode {
    require(source.isFile) { "Immutable asset source is not a file: ${source.absolutePath}" }
    if (target.exists()) {
        throw IOException("Refusing to overwrite immutable asset: ${target.absolutePath}")
    }
    target.parentFile?.mkdirs()

    return try {
        hardLink(source.absolutePath, target.absolutePath)
        // A link call that reports success must have produced the file (Robolectric's does not).
        if (!target.isFile) throw IOException("Hard link left no target: ${target.absolutePath}")
        AssetDiagnostics.copy(
            mode = AssetCopyMode.HARD_LINK,
            target = target,
            fallback = null,
        )
        AssetCopyMode.HARD_LINK
    } catch (linkError: Exception) {
        if (target.exists()) {
            throw IOException(
                "Hard-link attempt left an existing immutable asset target: ${target.absolutePath}",
                linkError,
            )
        }
        try {
            source.copyTo(target, overwrite = false)
        } catch (copyError: Exception) {
            target.delete()
            copyError.addSuppressed(linkError)
            throw copyError
        }
        AssetDiagnostics.copy(
            mode = AssetCopyMode.COPY,
            target = target,
            fallback = linkError,
        )
        AssetCopyMode.COPY
    }
}

internal fun File.isImmutableNoteAssetFile(): Boolean {
    val normalizedName = name.lowercase()
    return !normalizedName.endsWith(".tmp") &&
        !normalizedName.endsWith(".bak") &&
        !normalizedName.endsWith(".backup")
}

internal object AssetDiagnostics {
    private const val TAG = "NoteAssets"

    /**
     * Per file, debug builds only: a large copy would flood the log. Every build records the
     * fallbacks of a whole operation through [linkSummary] (D6).
     */
    fun copy(mode: AssetCopyMode, target: File, fallback: Throwable?) {
        if (!BuildConfig.DEBUG) return
        when (mode) {
            AssetCopyMode.HARD_LINK -> Log.d(
                TAG,
                "assetCopy mode=hardlink path=${target.absolutePath}",
            )
            AssetCopyMode.COPY -> Log.d(
                TAG,
                "assetCopy mode=copy fallback=${fallback?.javaClass?.simpleName ?: "unknown"} path=${target.absolutePath}",
            )
        }
    }

    /**
     * One line per note copy or capture. A hard link that fell back to a copy (another file
     * system, a link limit) costs space and time without failing, so it is logged in release
     * builds too (D6); [firstFallback] is the first such path below the note directory.
     */
    fun linkSummary(
        operation: String,
        noteId: Long,
        linked: Int,
        copied: Int,
        fallbacks: Int,
        firstFallback: String?,
        millis: Long? = null,
    ) {
        val timing = millis?.let { " millis=$it" }.orEmpty()
        if (fallbacks > 0) {
            Log.w(
                TAG,
                "$operation noteId=$noteId linked=$linked copied=$copied linkFallbacks=$fallbacks first=$firstFallback$timing",
            )
        } else if (BuildConfig.DEBUG) {
            Log.d(TAG, "$operation noteId=$noteId linked=$linked copied=$copied$timing")
        }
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

    fun gcSkipped(noteId: Long, reason: String) {
        if (BuildConfig.DEBUG) {
            Log.w(TAG, "assetGc skipped noteId=$noteId reason=$reason")
        }
    }
}
