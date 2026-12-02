// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.pdf.PdfDocument
import com.lavacrafter.notes.data.PageContentData
import com.lavacrafter.notes.data.PointData
import com.lavacrafter.notes.data.StrokeData
import com.lavacrafter.notes.model.PenMode
import com.lavacrafter.notes.model.StrokeCoordinateSpace
import java.io.File
import java.security.MessageDigest
import java.io.FileInputStream
import kotlin.math.cos
import kotlin.math.sin

/** Deterministic, database-free content used by the phase-one profile scenarios. */
internal object ProfileJointFixtureContent {
    const val VERSION = "joint-v1"

    private const val PDF_WIDTH = 595
    private const val PDF_HEIGHT = 842
    private val kinds = setOf("light", "fine", "vector", "scan", "mixed")

    fun createPdf(destination: File, pageCount: Int, kind: String, tileFactor: Int = 1): Map<String, Any> {
        require(tileFactor == 1 || tileFactor == 2) { "tileFactor must be 1 or 2" }
        val normalized = kind.lowercase()
        require(normalized in kinds) { "Unknown fixture kind: $kind" }
        require(pageCount > 0) { "pageCount must be positive" }
        destination.parentFile?.mkdirs()

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(25, 25, 25); textSize = 18f }
        val finePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(45, 80, 150); style = Paint.Style.STROKE; strokeWidth = 1.2f
        }
        val bitmap = if (normalized == "scan" || normalized == "mixed") scanBitmap() else null
        val document = PdfDocument()
        try {
            repeat(pageCount) { index ->
                val pageWidth = PDF_WIDTH * tileFactor
                val pageHeight = PDF_HEIGHT * tileFactor
                val page = document.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, index + 1).create())
                val canvas = page.canvas
                canvas.drawColor(Color.WHITE)
                repeat(tileFactor * tileFactor) { tile ->
                    val save = canvas.save()
                    canvas.translate((tile % tileFactor * PDF_WIDTH).toFloat(), (tile / tileFactor * PDF_HEIGHT).toFloat())
                    canvas.drawText("Joint fixture $VERSION / $normalized / page ${index + 1}", 28f, 44f, textPaint)
                    when (normalized) {
                        "light" -> Unit
                        "fine" -> drawFine(canvas, finePaint)
                        "vector" -> drawVectors(canvas, finePaint)
                        "scan" -> canvas.drawBitmap(bitmap!!, 0f, 0f, null)
                        "mixed" -> {
                            canvas.drawBitmap(bitmap!!, null, android.graphics.RectF(0f, 0f, PDF_WIDTH.toFloat(), PDF_HEIGHT.toFloat()), null)
                            drawFine(canvas, finePaint)
                            drawVectors(canvas, finePaint)
                        }
                    }
                    canvas.restoreToCount(save)
                }
                document.finishPage(page)
            }
            destination.outputStream().use(document::writeTo)
        } finally {
            document.close()
            bitmap?.let { if (!it.isRecycled) it.recycle() }
        }

        val digestor = MessageDigest.getInstance("SHA-256")
        FileInputStream(destination).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val read = input.read(buffer); if (read < 0) break; digestor.update(buffer, 0, read) }
        }
        val digest = digestor.digest().joinToString("") { "%02x".format(it) }
        val complexity = when (normalized) {
            "light" -> "text-control"
            "fine" -> "fine-lines-and-text"
            "vector" -> "multi-path-vector"
            "scan" -> "seeded-raster-text-detail"
            else -> "text-vector-raster"
        }
        val expectedMarksPerPage = when (normalized) { "fine", "mixed" -> 10_000; else -> 500 }
        return linkedMapOf(
            "version" to VERSION,
            "kind" to normalized,
            "file" to destination,
            "sha256" to digest,
            "bytes" to destination.length(),
            "pageCount" to pageCount,
            "pageWidth" to PDF_WIDTH * tileFactor,
            "pageHeight" to PDF_HEIGHT * tileFactor,
            "tileFactor" to tileFactor,
            "complexity" to complexity,
            "expectedMarksPerPage" to expectedMarksPerPage * tileFactor * tileFactor,
            "complexityCounts" to linkedMapOf(
                "textLinesPerPage" to tileFactor * tileFactor,
                "fineGridLinesPerPage" to (if (normalized == "fine" || normalized == "mixed") 10_800 else 0) * tileFactor * tileFactor,
                "vectorPathsPerPage" to (if (normalized == "vector" || normalized == "mixed") 600 else 0) * tileFactor * tileFactor,
                "rasterImagesPerPage" to (if (normalized == "scan" || normalized == "mixed") 1 else 0) * tileFactor * tileFactor,
            ),
        )
    }

    fun strokes(count: Int, pages: List<PageContentData>, kind: String): List<StrokeData> {
        val normalized = kind.lowercase()
        val strokeKinds = setOf("distributed", "dense", "long", "overlap", "large-delete", "dense-pages")
        require(normalized in strokeKinds) { "Unknown stroke fixture kind: $kind" }
        require(count >= 0 && pages.isNotEmpty()) { "count must be non-negative and pages non-empty" }
        return List(count) { index ->
            val pageIndex = when (normalized) {
                "dense", "large-delete" -> 0
                else -> (index * pages.size / count.coerceAtLeast(1)).coerceAtMost(pages.lastIndex)
            }
            val page = pages[pageIndex]
            val local = index - (count * pageIndex / pages.size)
            val points = when (normalized) {
                "distributed", "dense" -> shortPoints(local, page, 2)
                "dense-pages" -> gridPoints(local, page)
                "long" -> longPoints(local, page, 192)
                "overlap" -> overlapPoints(local, page)
                else -> if (index == 0) longPoints(local, page, 256) else shortPoints(local, page, 2)
            }
            StrokeData(
                id = index + 1,
                points = points,
                color = if (normalized == "overlap") Color.argb(128, 20, 60, 170) else Color.BLACK,
                width = if (normalized == "dense" || normalized == "dense-pages") 1.0f else 2.2f,
                toolType = 0,
                penMode = PenMode.FIXED.storageValue,
                epsilon = 0.01f,
                pageIndex = pageIndex,
                pageId = page.pageId,
                coordinateSpace = StrokeCoordinateSpace.PageLocal,
            )
        }
    }

    fun strokeMetadata(count: Int, pages: List<PageContentData>, kind: String): Map<String, Any> {
        val normalized = kind.lowercase()
        require(normalized in setOf("distributed", "dense", "long", "overlap", "large-delete", "dense-pages"))
        val perPage = when (normalized) {
            "dense", "large-delete" -> count
            else -> (count + pages.size - 1) / pages.size
        }
        return linkedMapOf(
            "version" to VERSION, "kind" to normalized, "strokeCount" to count,
            "pageCount" to pages.size, "expectedMarksPerPage" to perPage,
            "initialVisibleMarks" to if (normalized == "large-delete") (count - 1).coerceAtLeast(0) else perPage,
            "longPoints" to if (normalized == "long" || normalized == "large-delete") 192 else 2,
        )
    }

    /** Phase 7 §17.2 R2: every page densely written, each mark at its own spot (50 x 50 grid). */
    private fun gridPoints(index: Int, page: PageContentData): List<PointData> {
        val w = page.pageSize.width
        val h = page.pageSize.height
        val x = w * (0.04f + (index % 50) * 0.0185f)
        val y = h * (0.06f + ((index / 50) % 50) * 0.0175f)
        return List(2) { point -> PointData(x + point * 4.5f, y + point * 2f, 0.65f, point * 8L) }
    }

    private fun shortPoints(index: Int, page: PageContentData, size: Int): List<PointData> {
        val w = page.pageSize.width
        val h = page.pageSize.height
        val columns = 50
        val x = w * (0.04f + (index % columns) * 0.017f)
        val y = h * (0.10f + ((index / columns) % 30) * 0.018f)
        return List(size) { point -> PointData(x + point * 4.5f, y + point * 2f, 0.65f, point * 8L) }
    }

    private fun overlapPoints(index: Int, page: PageContentData): List<PointData> {
        val w = page.pageSize.width
        val h = page.pageSize.height
        val x = w * (0.12f + (index % 8) * 0.008f)
        val y = h * (0.18f + (index % 12) * 0.008f)
        return listOf(PointData(x, y, 0.55f, 0L), PointData(x + w * .42f, y + h * .018f, 0.75f, 12L))
    }

    private fun longPoints(index: Int, page: PageContentData, count: Int): List<PointData> {
        val w = page.pageSize.width
        val h = page.pageSize.height
        val phase = index * 0.17
        return List(count) { point ->
            val t = point.toFloat() / (count - 1)
            val x = w * (0.04f + 0.90f * t)
            val y = h * (0.10f + 0.58f * (0.5f + 0.42f * sin(t * 12.0 + phase)).toFloat())
            PointData(x, y, 0.45f + (point % 5) * .1f, point * 4L)
        }
    }

    private fun drawFine(canvas: Canvas, paint: Paint) {
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(55, 55, 55); textSize = 8f }
        for (row in 0 until 120) {
            val y = 80f + row * 6f
            canvas.drawText("fine text row ${row + 1}: deterministic content", 28f, y - 8f, textPaint)
            for (column in 0 until 90) {
                val x = 18f + column * 6f
                canvas.drawLine(x, y, x + 4f, y + ((row + column) % 3 - 1) * 1.5f, paint)
            }
        }
    }

    private fun drawVectors(canvas: Canvas, paint: Paint) {
        for (shape in 0 until 600) {
            val path = Path()
            val cx = 12f + (shape % 50) * 11.5f
            val cy = 105f + (shape / 50) * 58f
            for (point in 0..12) {
                val angle = point * (Math.PI * 2.0 / 20.0)
                val radius = 22f + (shape % 4) * 7f + point % 3
                val x = cx + cos(angle).toFloat() * radius
                val y = cy + sin(angle).toFloat() * radius
                if (point == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            canvas.drawPath(path, paint)
        }
    }

    private fun scanBitmap(): Bitmap {
        val bitmap = Bitmap.createBitmap(1190, 1684, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(Color.rgb(244, 240, 222))
        for (y in 0 until 1684 step 16) for (x in 0 until 1190 step 16) {
            val shade = ((x * 31 + y * 17 + 7) and 31) - 16
            paint.color = Color.rgb(150 + shade, 145 + shade, 125 + shade)
            canvas.drawRect(x.toFloat(), y.toFloat(), (x + 16).toFloat(), (y + 16).toFloat(), paint)
        }
        paint.color = Color.rgb(35, 35, 35)
        paint.textSize = 20f
        canvas.drawText("seeded scan / detail 113", 20f, 42f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        for (i in 0 until 24) canvas.drawCircle(595f, 842f, 20f + i * 24f, paint)
        return bitmap
    }
}
