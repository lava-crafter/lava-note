package com.lavacrafter.notes.canvas.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.lavacrafter.notes.data.ImageCropRect
import androidx.core.content.FileProvider
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class CanvasClipboardWriter(private val context: Context) {
    private val appContext = context.applicationContext

    suspend fun writeImage(
        noteId: Long,
        image: ImageObjectData,
        fileStore: NoteContentFileStore?,
    ): Result<ImageObjectData> = withContext(Dispatchers.IO) {
        runCatching {
            val source = fileStore?.let { resolveSource(noteId, image.sourcePath, it) }
                ?: File(image.sourcePath).takeIf { it.isAbsolute && it.isFile }
                ?: throw IOException("Image asset is unavailable")
            val directory = File(appContext.cacheDir, "canvas_clipboard").apply { mkdirs() }
            val cropped = image.crop != ImageCropRect()
            val extension = if (cropped) "png" else source.extension.takeIf { it.isNotBlank() } ?: "webp"
            val originals = File(appContext.filesDir, "canvas_clipboard").apply { mkdirs() }
            val original = File.createTempFile("original-", ".${source.extension.ifBlank { "webp" }}", originals)
            val snapshot = File.createTempFile("clipboard-", ".$extension", directory)
            try {
                source.copyTo(original, overwrite = true)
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
                directory.listFiles()?.filter { it != snapshot && it.isFile }?.forEach { it.delete() }
                originals.listFiles()?.filter { it != original && it.isFile }?.forEach { it.delete() }
                image.copy(sourcePath = original.absolutePath)
            } catch (error: Throwable) {
                original.delete()
                snapshot.delete()
                throw error
            }
        }
    }

    internal fun writeSnapshot(source: File, snapshot: File, image: ImageObjectData) {
        if (image.crop == ImageCropRect()) {
            source.inputStream().use { input -> snapshot.outputStream().use { input.copyTo(it) } }
            return
        }
        writeCroppedPng(source, snapshot, image.crop)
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
