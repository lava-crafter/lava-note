package com.lavacrafter.notes.canvas.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.lavacrafter.notes.data.ImageCropRect
import androidx.core.content.FileProvider
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal class CanvasClipboardWriter(private val context: Context) {
    private val appContext = context.applicationContext

    suspend fun writeImage(
        noteId: Long,
        image: ImageObjectData,
        fileStore: NoteContentFileStore?,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val source = fileStore?.let { resolveSource(noteId, image.sourcePath, it) }
                ?: File(image.sourcePath).takeIf { it.isAbsolute && it.isFile }
                ?: throw IOException("Image asset is unavailable")
            val directory = File(appContext.cacheDir, "canvas_clipboard").apply { mkdirs() }
            directory.listFiles()?.forEach { old -> if (old.isFile) old.delete() }
            val cropped = image.crop != ImageCropRect()
            val extension = if (cropped) "png" else source.extension.takeIf { it.isNotBlank() } ?: "webp"
            val snapshot = File(directory, "clipboard-${System.currentTimeMillis()}.$extension")
            writeSnapshot(source, snapshot, image)
            if (snapshot.length() <= 0L) throw IOException("Clipboard snapshot is empty")
            val uri = FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}.clipboard-files",
                snapshot,
            )
            val clip = ClipData.newUri(appContext.contentResolver, "Lava Note image", uri)
            val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(clip)
        }
    }

    internal fun writeSnapshot(source: File, snapshot: File, image: ImageObjectData) {
        if (image.crop == ImageCropRect()) {
            source.inputStream().use { input -> snapshot.outputStream().use { input.copyTo(it) } }
            return
        }
        @Suppress("DEPRECATION")
        val decoder = BitmapRegionDecoder.newInstance(source.absolutePath, false)
        try {
            val crop = image.crop
            val rect = Rect(
                floor(crop.left * decoder.width).toInt().coerceIn(0, decoder.width - 1),
                floor(crop.top * decoder.height).toInt().coerceIn(0, decoder.height - 1),
                ceil(crop.right * decoder.width).toInt().coerceIn(1, decoder.width),
                ceil(crop.bottom * decoder.height).toInt().coerceIn(1, decoder.height),
            )
            val bitmap = decoder.decodeRegion(rect, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
                ?: throw IOException("Unable to decode crop")
            try {
                val width = crop.width * decoder.width
                val height = crop.height * decoder.height
                val cropped = Bitmap.createBitmap(width.roundToInt().coerceAtLeast(1), height.roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                try {
                    val scaleX = cropped.width / width
                    val scaleY = cropped.height / height
                    val left = (rect.left - crop.left * decoder.width) * scaleX
                    val top = (rect.top - crop.top * decoder.height) * scaleY
                    Canvas(cropped).drawBitmap(bitmap, null, RectF(left, top, left + bitmap.width * scaleX, top + bitmap.height * scaleY), Paint(Paint.FILTER_BITMAP_FLAG))
                    snapshot.outputStream().use { output ->
                        if (!cropped.compress(Bitmap.CompressFormat.PNG, 100, output)) throw IOException("Unable to encode crop")
                    }
                } finally {
                    cropped.recycle()
                }
            } finally {
                bitmap.recycle()
            }
        } finally {
            decoder.recycle()
        }
    }

    private fun resolveSource(noteId: Long, sourcePath: String, fileStore: NoteContentFileStore): File? {
        val normalized = sourcePath.removePrefix("./")
        val noteRelative = File(fileStore.noteDir(noteId), normalized)
        if (noteRelative.isFile) return noteRelative
        val imageRelative = File(fileStore.imageAssetsDir(noteId), normalized.removePrefix("images/"))
        if (imageRelative.isFile) return imageRelative
        return File(normalized).takeIf { it.isAbsolute && it.isFile }
    }
}
