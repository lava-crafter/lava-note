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
    private var snapshotUri: Uri? = null
    private var snapshotImage: ImageObjectData? = null
    private var snapshotPublishedAtMillis = 0L
    private var listening = false
    private var closed = false

    @Synchronized
    fun acquireOriginal(image: ImageObjectData): Closeable? =
        original?.takeIf { it.file.path == image.sourcePath }?.acquire()

    @Synchronized
    fun releaseOriginalUnless(sourcePath: String?) {
        if (original?.file?.path == sourcePath) return
        original?.close()
        original = null
    }

    @Synchronized
    fun releaseOriginal(image: ImageObjectData) {
        if (original?.file?.path == image.sourcePath) releaseOriginalUnless(null)
    }

    /**
     * #157: the image behind [uri] when it is the snapshot this writer published and its original
     * is still held, so a paste of our own snapshot keeps the crop and the source asset.
     */
    @Synchronized
    fun ownSnapshotImage(uri: Uri): PasteCandidate.AppImage? {
        if (uri != snapshotUri) return null
        val image = snapshotImage ?: return null
        if (original?.file?.path != image.sourcePath || !File(image.sourcePath).isFile) return null
        return PasteCandidate.AppImage(image, snapshotPublishedAtMillis)
    }

    @Synchronized
    override fun onPrimaryClipChanged() {
        val uri = snapshotUri ?: return
        val clip = runCatching { clipboard.primaryClip }.getOrElse { return }
        if (clip == null || (0 until clip.itemCount).none { clip.getItemAt(it).uri == uri }) {
            releaseOriginalUnless(null)
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        if (listening) clipboard.removePrimaryClipChangedListener(this)
        listening = false
        releaseOriginalUnless(null)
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
                var snapshot: File? = null
                try {
                    snapshot = File.createTempFile(SNAPSHOT_PREFIX, ".$extension", directory)
                    writeSnapshot(source, snapshot, image)
                    if (snapshot.length() <= 0L) throw IOException("Clipboard snapshot is empty")
                    val uri = FileProvider.getUriForFile(
                        appContext,
                        "${appContext.packageName}.clipboard-files",
                        snapshot,
                    )
                    val clip = ClipData.newUri(appContext.contentResolver, "Lava Note image", uri)
                    val copiedImage = image.copy(sourcePath = copiedOriginal.file.absolutePath)
                    synchronized(this@CanvasClipboardWriter) {
                        check(!closed) { "Clipboard writer is closed" }
                        val publish = {
                            val previousUri = snapshotUri
                            val previousImage = snapshotImage
                            val previousPublishedAt = snapshotPublishedAtMillis
                            snapshotUri = uri
                            snapshotImage = copiedImage
                            snapshotPublishedAtMillis = System.currentTimeMillis()
                            try {
                                clipboard.setPrimaryClip(clip)
                            } catch (error: Throwable) {
                                snapshotUri = previousUri
                                snapshotImage = previousImage
                                snapshotPublishedAtMillis = previousPublishedAt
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
                    // Only our own older snapshots: other files here may still be on the clipboard (#157).
                    directory.listFiles()
                        ?.filter { it != snapshot && it.isFile && it.name.startsWith(SNAPSHOT_PREFIX) }
                        ?.forEach { it.delete() }
                    copiedImage
                } catch (error: Throwable) {
                    copiedOriginal.close()
                    snapshot?.delete()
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

    private companion object {
        val copyMutex = Mutex()
        const val SNAPSHOT_PREFIX = "clipboard-"
    }
}

/** Device tests only: widens the window between tapping Copy and the clipboard publication (#157). */
internal object CanvasClipboardTestHooks {
    @Volatile var snapshotDelayMillis = 0L
}
