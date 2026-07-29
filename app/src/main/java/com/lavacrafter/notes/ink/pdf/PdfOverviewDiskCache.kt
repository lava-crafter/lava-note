package com.lavacrafter.notes.ink.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import com.lavacrafter.notes.data.PdfSourcePageSize
import com.lavacrafter.notes.ink.pdf.internal.PdfiumBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.min

/** Reconstructible, source-revision keyed low-resolution safety net. */
internal class PdfOverviewDiskCache private constructor(context: Context) {
    private val applicationContext = context.applicationContext
    // Reconstructible cache only: changing the namespace invalidates old raster
    // output without migrating or touching source PDFs/workspace data.
    private val root = File(applicationContext.cacheDir, "pdf-overview-v$PDF_BITMAP_CACHE_VERSION")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val warmingSources = ConcurrentHashMap.newKeySet<PdfSourceRevision>()
    private val completedSources = ConcurrentHashMap.newKeySet<PdfSourceRevision>()

    fun read(request: PdfRenderRequest): PdfBitmapSnapshot? {
        if (request.quality != PdfRenderQuality.LOW || !request.isWholePage) return null
        val file = entryFile(request.identity.noteId, request.sourceRevision, request.identity.pageIndex)
        if (!file.isFile) return null
        val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: run {
            file.delete()
            return null
        }
        file.setLastModified(System.currentTimeMillis())
        val widthPoints = request.nativeWidthPoints.coerceAtLeast(1)
        val heightPoints = request.nativeHeightPoints.coerceAtLeast(1)
        val scale = min(bitmap.width.toFloat() / widthPoints, bitmap.height.toFloat() / heightPoints)
            .coerceAtLeast(0.001f)
        return PdfBitmapSnapshot(
            cacheKey = request.cacheKey().copy(
                widthPx = bitmap.width,
                heightPx = bitmap.height,
                scaleBucket = scale,
            ),
            bitmap = bitmap,
            renderWidthPx = bitmap.width,
            renderHeightPx = bitmap.height,
            createdAtUptimeMs = SystemClock.elapsedRealtime(),
        )
    }

    fun write(snapshot: PdfBitmapSnapshot) {
        val key = snapshot.cacheKey
        if (key.quality != PdfRenderQuality.LOW || !key.isWholePage || snapshot.bitmap.isRecycled) return
        writeBitmap(key.identity.noteId, key.sourceRevision, key.identity.pageIndex, snapshot.bitmap)
    }

    fun warmSource(
        noteId: Long,
        sourceFile: File,
        pageSizes: List<PdfSourcePageSize>,
        anchorPageIndex: Int = 0,
    ) {
        val revision = PdfSourceRevision.from(sourceFile)
        if (!sourceFile.isFile || pageSizes.isEmpty() || revision in completedSources || !warmingSources.add(revision)) return
        val plannedPageIndices = PdfOverviewWarmupPolicy.pageIndices(pageSizes.size, anchorPageIndex)
        scope.launch {
            try {
                // Foreground first-open work gets a head start.
                delay(WARMUP_HEAD_START_DELAY_MS)
                val backend = PdfiumBackend(applicationContext)
                val handle = backend.openDocument(sourceFile) ?: return@launch
                try {
                    plannedPageIndices.forEach { pageIndex ->
                        val size = pageSizes[pageIndex]
                        if (entryFile(noteId, revision, pageIndex).isFile) return@forEach
                        val scale = min(OVERVIEW_SCALE, MAX_LONG_EDGE_PX / maxOf(size.width, size.height).coerceAtLeast(1f))
                            .coerceAtLeast(0.1f)
                        val renderResult = backend.renderPage(
                            handle = handle,
                            pageIndex = pageIndex,
                            widthPx = ceil(size.width * scale).toInt().coerceAtLeast(1),
                            heightPx = ceil(size.height * scale).toInt().coerceAtLeast(1),
                            highQuality = false,
                            renderScale = scale,
                            nativeWidthPoints = size.width.toInt(),
                            nativeHeightPoints = size.height.toInt(),
                        )
                        val bitmap = (renderResult as? PdfBackendRenderResult.Success)?.bitmap ?: return@forEach
                        try {
                            writeBitmap(noteId, revision, pageIndex, bitmap)
                        } finally {
                            bitmap.recycle()
                        }
                    }
                } finally {
                    handle.close()
                }
                trimToBudget()
                if (plannedPageIndices.all { entryFile(noteId, revision, it).isFile }) {
                    completedSources += revision
                }
            } catch (error: Throwable) {
                Log.w(TAG, "overview warmup failed source=${sourceFile.name}", error)
            } finally {
                warmingSources.remove(revision)
            }
        }
    }

    fun clearNote(noteId: Long) {
        File(root, noteId.toString()).deleteRecursively()
    }

    private fun writeBitmap(
        noteId: Long,
        revision: PdfSourceRevision,
        pageIndex: Int,
        bitmap: Bitmap,
    ) {
        val target = entryFile(noteId, revision, pageIndex)
        if (target.isFile) return
        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, "${target.name}.tmp-${System.nanoTime()}")
        try {
            FileOutputStream(temporary).use { output ->
                @Suppress("DEPRECATION")
                check(bitmap.compress(Bitmap.CompressFormat.WEBP, 78, output))
            }
            if (!temporary.renameTo(target)) {
                temporary.copyTo(target, overwrite = false)
                temporary.delete()
            }
        } catch (error: Throwable) {
            temporary.delete()
            Log.w(TAG, "cannot persist overview page=$pageIndex", error)
        }
    }

    private fun entryFile(noteId: Long, revision: PdfSourceRevision, pageIndex: Int): File {
        val revisionToken = sha256("${revision.canonicalPath}|${revision.fileLength}|${revision.lastModified}")
        return File(File(File(root, noteId.toString()), revisionToken), "$pageIndex.webp")
    }

    private fun trimToBudget() {
        if (!root.isDirectory) return
        val files = root.walkTopDown().filter(File::isFile).filterNot { it.name.contains(".tmp-") }.toList()
        var size = files.sumOf(File::length)
        if (size <= MAX_DISK_BYTES) return
        files.sortedBy(File::lastModified).forEach { file ->
            if (size <= MAX_DISK_BYTES) return
            val bytes = file.length()
            if (file.delete()) size -= bytes
        }
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "PdfOverviewDiskCache"
        private const val OVERVIEW_SCALE = 0.6f
        private const val MAX_LONG_EDGE_PX = 1024f
        private const val MAX_DISK_BYTES = 256L * 1024L * 1024L
        private const val WARMUP_HEAD_START_DELAY_MS = 225L

        @Volatile private var instance: PdfOverviewDiskCache? = null

        fun shared(context: Context): PdfOverviewDiskCache = instance ?: synchronized(this) {
            instance ?: PdfOverviewDiskCache(context).also { instance = it }
        }
    }
}
