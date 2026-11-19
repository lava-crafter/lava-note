package com.lavacrafter.notes.canvas.clipboard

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

import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.ImageImportAssetPolicy
import java.io.File
import androidx.compose.ui.geometry.Offset

internal sealed interface PasteCandidate {
    val copiedAtMillis: Long

    sealed interface Image : PasteCandidate {
        val uri: Uri
        val placement: ImageObjectData?
        val assetPolicy: ImageImportAssetPolicy
    }

    data class SystemImage(
        override val uri: Uri,
        override val copiedAtMillis: Long,
    ) : Image {
        override val placement: ImageObjectData? get() = null
        override val assetPolicy get() = ImageImportAssetPolicy.CLIPBOARD_LOSSLESS_WEBP
    }

    data class AppElements(override val copiedAtMillis: Long) : PasteCandidate

    data class AppImage(
        val image: ImageObjectData,
        override val copiedAtMillis: Long,
    ) : Image {
        override val uri get() = Uri.fromFile(File(image.sourcePath))
        override val placement get() = image
        override val assetPolicy get() = ImageImportAssetPolicy.PRESERVE_SOURCE
    }
}

internal fun newestPasteCandidate(candidates: Iterable<PasteCandidate>): PasteCandidate? =
    candidates.maxByOrNull(PasteCandidate::copiedAtMillis)

/**
 * #157: a system clipboard image that is our own published snapshot is pasted as the app image
 * behind it (crop and source asset kept), with the publication time instead of the clip time.
 */
internal fun choosePasteCandidate(
    system: PasteCandidate.SystemImage?,
    app: PasteCandidate?,
    ownSnapshot: (Uri) -> PasteCandidate.AppImage?,
): PasteCandidate? = newestPasteCandidate(listOfNotNull(system?.let { ownSnapshot(it.uri) ?: it }, app))

internal data class CanvasPasteMenuState(
    val anchorScreen: Offset,
    val anchorDocument: Offset,
    val pageIndex: Int,
    val pageId: Long,
    val pageWidthPx: Float,
    val pageHeightPx: Float,
    val centerXOnPage: Float,
    val centerYOnPage: Float,
)

internal class CanvasClipboardReader(
    context: Context,
    private val onChanged: () -> Unit = {},
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : ClipboardManager.OnPrimaryClipChangedListener {
    private val applicationContext = context.applicationContext
    private val clipboard = applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private var observedAtMillis = nowMillis()
    private var started = false

    fun start() {
        if (started) return
        observedAtMillis = nowMillis()
        clipboard.addPrimaryClipChangedListener(this)
        started = true
    }

    fun stop() {
        if (!started) return
        clipboard.removePrimaryClipChangedListener(this)
        started = false
    }

    override fun onPrimaryClipChanged() {
        observedAtMillis = nowMillis()
        onChanged()
    }

    /**
     * The first readable image on the system clipboard. A URI for which [isOwnSnapshot] holds is
     * taken without opening it: it is a file this app just wrote (#157).
     */
    fun currentSystemImage(isOwnSnapshot: (Uri) -> Boolean = { false }): PasteCandidate.SystemImage? {
        val clip = runCatching { clipboard.primaryClip }.getOrNull() ?: return null
        val copiedAt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            clip.description.timestamp.takeIf { it > 0L } ?: observedAtMillis
        } else {
            observedAtMillis
        }
        for (index in 0 until clip.itemCount) {
            val uri = clip.getItemAt(index).uri ?: continue
            if (isOwnSnapshot(uri) || isReadableImage(uri)) return PasteCandidate.SystemImage(uri, copiedAt)
        }
        return null
    }

    private fun isReadableImage(uri: Uri): Boolean {
        val resolver = applicationContext.contentResolver
        val mimeType = runCatching { resolver.getType(uri) }.getOrNull()
        if (mimeType?.startsWith("image/", ignoreCase = true) == true) {
            return runCatching { resolver.openInputStream(uri)?.use { true } ?: false }.getOrDefault(false)
        }
        return runCatching {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            options.outWidth > 0 && options.outHeight > 0
        }.getOrDefault(false)
    }
}
