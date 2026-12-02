// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import com.lavacrafter.notes.data.ImageCropRect
import androidx.core.content.FileProvider
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import java.io.File
import java.io.Closeable
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class CanvasClipboardWriter(context: Context) : Closeable, ClipboardManager.OnPrimaryClipChangedListener {
    private val appContext = context.applicationContext
    private val clipboard by lazy { appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }
    private var original: ClipboardOriginal? = null
    // Volatile so [isOwnSnapshot] can skip the content resolver without taking the lock (#157).
    @Volatile private var snapshot: PublishedSnapshot? = null
    private var listening = false
    private var closed = false

    /** A lease on [image]'s original while this writer still holds it; each canvas pane keeps its own (#157). */
    @Synchronized
    fun acquireOriginal(image: ImageObjectData): ClipboardOriginal.Lease? =
        original?.takeIf { it.file.path == image.sourcePath }?.acquire()

    /**
     * Drops the writer's own hold on the original at [sourcePath], if it is the current one. Called
     * when the pane that copied it clears its app clipboard (Delete, `0ea117dc`); a pane can only
     * retire the original it held itself, and other panes' leases keep it on disk (#157).
     */
    @Synchronized
    fun retireOriginal(sourcePath: String) {
        if (original?.file?.path == sourcePath) releaseOriginal()
    }

    /** Cheap check, used before the clipboard reader opens a URI through the content resolver. */
    fun isOwnSnapshot(uri: Uri): Boolean = snapshot?.uri == uri

    /**
     * #157: the image behind [uri] when it is the snapshot this writer published and its original
     * is still held, so a paste of our own snapshot keeps the crop and the source asset. Locked
     * because a publish sets the snapshot and the original one after the other.
     */
    @Synchronized
    fun ownSnapshotImage(uri: Uri): PasteCandidate.AppImage? {
        val published = snapshot?.takeIf { it.uri == uri } ?: return null
        // A held original is never deleted, so no disk check is needed here.
        if (original?.file?.path != published.image.sourcePath) return null
        return PasteCandidate.AppImage(published.image, published.atMillis)
    }

    @Synchronized
    override fun onPrimaryClipChanged() {
        val uri = snapshot?.uri ?: return
        val clip = runCatching { clipboard.primaryClip }.getOrElse { return }
        if (clip == null || (0 until clip.itemCount).none { clip.getItemAt(it).uri == uri }) {
            releaseOriginal()
        }
    }

    /** Tests only: the canvas writer from [shared] lives as long as the process (see there). */
    @Synchronized
    override fun close() {
        closed = true
        releaseOriginal()
    }

    /** Lets go of the original and stops watching the clipboard until the next publish. */
    private fun releaseOriginal() {
        original?.close()
        original = null
        if (listening) clipboard.removePrimaryClipChangedListener(this)
        listening = false
    }

    suspend fun writeImage(
        noteId: Long,
        image: ImageObjectData,
        fileStore: NoteContentFileStore?,
        request: CanvasClipboardCopyRequest? = null,
    ): Result<ImageObjectData> = withContext(Dispatchers.IO) {
        copyMutex.withLock {
            runCatching {
                request?.ensureCurrent()
                CanvasClipboardTestHooks.snapshotDelayMillis.takeIf { it > 0L }?.let { delay(it) }
                val source = fileStore?.let { resolveSource(noteId, image.sourcePath, it) }
                    ?: File(image.sourcePath).takeIf { it.isAbsolute && it.isFile }
                    ?: throw IOException("Image asset is unavailable")
                val directory = File(appContext.cacheDir, "canvas_clipboard").apply { mkdirs() }
                val cropped = image.crop != ImageCropRect()
                val extension = if (cropped) "png" else source.extension.takeIf { it.isNotBlank() } ?: "webp"
                val copiedOriginal = ClipboardOriginal.copy(appContext, source)
                var snapshotFile: File? = null
                try {
                    snapshotFile = File.createTempFile(SNAPSHOT_PREFIX, ".$extension", directory)
                    writeSnapshot(source, snapshotFile, image)
                    if (snapshotFile.length() <= 0L) throw IOException("Clipboard snapshot is empty")
                    val uri = FileProvider.getUriForFile(
                        appContext,
                        "${appContext.packageName}.clipboard-files",
                        snapshotFile,
                    )
                    val clip = ClipData.newUri(appContext.contentResolver, "Lava Note image", uri)
                    val copiedImage = image.copy(sourcePath = copiedOriginal.file.absolutePath)
                    synchronized(this@CanvasClipboardWriter) {
                        check(!closed) { "Clipboard writer is closed" }
                        val publish = {
                            val previous = snapshot
                            snapshot = PublishedSnapshot(uri, copiedImage, System.currentTimeMillis())
                            try {
                                clipboard.setPrimaryClip(clip)
                            } catch (error: Throwable) {
                                snapshot = previous
                                throw error
                            }
                            original?.close()
                            original = copiedOriginal
                            if (!listening) {
                                clipboard.addPrimaryClipChangedListener(this@CanvasClipboardWriter)
                                listening = true
                            }
                        }
                        if (request == null) publish() else request.publish(publish)
                    }
                    directory.listFiles()?.filter { it != snapshotFile && it.isFile }?.forEach { it.delete() }
                    copiedImage
                } catch (error: Throwable) {
                    copiedOriginal.close()
                    snapshotFile?.delete()
                    throw error
                }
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

    private class PublishedSnapshot(val uri: Uri, val image: ImageObjectData, val atMillis: Long)

    companion object {
        private val copyMutex = Mutex()
        private const val SNAPSHOT_PREFIX = "clipboard-"
        @Volatile private var shared: CanvasClipboardWriter? = null

        /**
         * #157: the canvas uses one process-wide writer, so the link from our published snapshot to
         * its original survives switching notes and activity recreation. It is never closed: it stops
         * listening once its original is released, and an original left at process death is deleted
         * by [ClipboardOriginal.deleteOrphansOnApplicationStart].
         */
        fun shared(context: Context): CanvasClipboardWriter =
            shared ?: synchronized(this) { shared ?: CanvasClipboardWriter(context).also { shared = it } }
    }
}

/** Device tests only: widens the window between tapping Copy and the clipboard publication (#157). */
internal object CanvasClipboardTestHooks {
    @Volatile var snapshotDelayMillis = 0L
}
