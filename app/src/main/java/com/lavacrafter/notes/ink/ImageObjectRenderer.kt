package com.lavacrafter.notes.ink

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.documentBounds
import java.io.File
import java.util.LinkedHashMap

class ImageObjectRenderer {
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val bitmapCache = object : LinkedHashMap<String, Bitmap>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean {
            val shouldRemove = size > 12
            if (shouldRemove) {
                eldest?.value?.recycle()
            }
            return shouldRemove
        }
    }

    fun renderPageImages(
        canvas: Canvas,
        pageIndex: Int,
        pageTopPx: Float,
        pageLeftPx: Float? = null,
        viewportRect: RectF?,
        state: InkHistoryRenderState,
    ) {
        val noteId = state.noteId ?: return
        val pageLayout = state.pageLayout
        val resolvedPageLeftPx = pageLeftPx ?: pageLayout?.pageSpec(pageIndex)?.let { pageLayout.pageLeft(it) } ?: 0f
        state.imageObjects
            .asSequence()
            .filter { it.pageIndex == pageIndex }
            .forEach { imageObject ->
                val bounds = imageObject.documentBounds(pageTopPx, resolvedPageLeftPx)
                if (viewportRect == null || RectF.intersects(bounds, viewportRect)) {
                    renderImage(
                        canvas = canvas,
                        imageObject = imageObject,
                        noteId = noteId,
                        fileStore = state.noteContentFileStore,
                        pageTopPx = pageTopPx,
                        pageLeftPx = resolvedPageLeftPx,
                        scale = state.viewportTransform.scale,
                    )
                }
            }
    }

    fun renderImage(
        canvas: Canvas,
        imageObject: ImageObjectData,
        noteId: Long,
        fileStore: NoteContentFileStore?,
        pageTopPx: Float,
        pageLeftPx: Float = 0f,
        scale: Float,
    ) {
        val bitmap = loadBitmap(noteId, imageObject.sourcePath, fileStore) ?: return
        val destination = imageObject.documentBounds(pageTopPx, pageLeftPx)
        if (destination.width() <= 0f || destination.height() <= 0f) {
            return
        }
        canvas.drawBitmap(bitmap, null, destination, bitmapPaint)
    }

    fun clearCache() {
        bitmapCache.values.forEach { it.recycle() }
        bitmapCache.clear()
    }

    fun trimToHalf() {
        val targetSize = (bitmapCache.size / 2).coerceAtLeast(0)
        while (bitmapCache.size > targetSize) {
            val eldestKey = bitmapCache.entries.firstOrNull()?.key ?: break
            bitmapCache.remove(eldestKey)?.let { bitmap ->
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        }
    }

    private fun loadBitmap(noteId: Long, sourcePath: String, fileStore: NoteContentFileStore?): Bitmap? {
        val file = resolveImageFile(noteId, sourcePath, fileStore) ?: return null
        val key = file.absolutePath
        bitmapCache[key]?.takeIf { !it.isRecycled }?.let { return it }
        val decoded = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        bitmapCache[key] = decoded
        return decoded
    }

    private fun resolveImageFile(noteId: Long, sourcePath: String, fileStore: NoteContentFileStore?): File? {
        val normalizedPath = sourcePath.removePrefix("./")
        if (fileStore != null) {
            val noteRelative = File(fileStore.noteDir(noteId), normalizedPath)
            if (noteRelative.exists()) {
                return noteRelative
            }

            val imageRelativePath = normalizedPath.removePrefix("images/")
            val imageAsset = File(fileStore.imageAssetsDir(noteId), imageRelativePath)
            if (imageAsset.exists()) {
                return imageAsset
            }
        }

        return if (normalizedPath.startsWith("/")) {
            File(normalizedPath).takeIf { it.exists() }
        } else {
            null
        }
    }
}
