package com.lavacrafter.notes.canvas.clipboard

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.lavacrafter.notes.data.ImageCropRect
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal fun writeCroppedPng(source: File, snapshot: File, crop: ImageCropRect) {
    @Suppress("DEPRECATION")
    val decoder = BitmapRegionDecoder.newInstance(source.absolutePath, false)
    try {
        val sourceLeft = crop.left * decoder.width
        val sourceTop = crop.top * decoder.height
        val width = (crop.width * decoder.width).roundToInt().coerceAtLeast(1)
        val height = (crop.height * decoder.height).roundToInt().coerceAtLeast(1)
        val scaleX = width / (crop.width * decoder.width)
        val scaleY = height / (crop.height * decoder.height)
        val stripHeight = minOf(256, (2 * 1024 * 1024 / width).coerceAtLeast(1), height)
        val strip = Bitmap.createBitmap(width, stripHeight, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(strip)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            val pixels = IntArray(width)
            val row = ByteArray(1 + width * 4)
            snapshot.outputStream().buffered().use { output ->
                PngRows(output, width, height).use { png ->
                    for (y in 0 until height step stripHeight) {
                        val rows = minOf(stripHeight, height - y)
                        strip.eraseColor(Color.TRANSPARENT)
                        val region = Rect(
                            (floor(sourceLeft).toInt() - 1).coerceIn(0, decoder.width - 1),
                            (floor(sourceTop + y / scaleY).toInt() - 1).coerceIn(0, decoder.height - 1),
                            (ceil(sourceLeft + width / scaleX).toInt() + 1).coerceIn(1, decoder.width),
                            (ceil(sourceTop + (y + rows) / scaleY).toInt() + 1).coerceIn(1, decoder.height),
                        )
                        val tile = decoder.decodeRegion(region, BitmapFactory.Options().apply {
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                        }) ?: throw IOException("Unable to decode crop tile")
                        try {
                            val left = (region.left - sourceLeft) * scaleX
                            val top = (region.top - sourceTop) * scaleY - y
                            canvas.drawBitmap(tile, null, RectF(left, top,
                                left + tile.width * scaleX, top + tile.height * scaleY), paint)
                        } finally { tile.recycle() }
                        for (line in 0 until rows) {
                            strip.getPixels(pixels, 0, width, 0, line, width, 1)
                            var index = 1
                            for (pixel in pixels) {
                                row[index++] = (pixel ushr 16).toByte()
                                row[index++] = (pixel ushr 8).toByte()
                                row[index++] = pixel.toByte()
                                row[index++] = (pixel ushr 24).toByte()
                            }
                            png.write(row)
                        }
                    }
                }
            }
        } finally { strip.recycle() }
    } finally { decoder.recycle() }
}

/** PNG RGBA scanlines with filter 0 and bounded IDAT chunks. */
private class PngRows(output: OutputStream, width: Int, height: Int) : AutoCloseable {
    private val output = DataOutputStream(output)
    private val compressed = ByteArray(32 * 1024)
    private var buffered = 0
    private val deflater = Deflater()
    private val stream: DeflaterOutputStream

    init {
        this.output.writeLong(0x89504e470d0a1a0aUL.toLong())
        chunk("IHDR", ByteBuffer.allocate(13).putInt(width).putInt(height)
            .put(8).put(6).put(0).put(0).put(0).array())
        stream = DeflaterOutputStream(object : OutputStream() {
            override fun write(value: Int) { write(byteArrayOf(value.toByte()), 0, 1) }
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                var position = offset
                var remaining = length
                while (remaining > 0) {
                    val count = minOf(remaining, compressed.size - buffered)
                    bytes.copyInto(compressed, buffered, position, position + count)
                    buffered += count
                    position += count
                    remaining -= count
                    if (buffered == compressed.size) flushChunk()
                }
            }
        }, deflater)
    }

    fun write(row: ByteArray) = stream.write(row)

    override fun close() {
        try {
            stream.finish()
            flushChunk()
            chunk("IEND", ByteArray(0))
        } finally { deflater.end() }
    }

    private fun flushChunk() {
        if (buffered == 0) return
        chunk("IDAT", compressed, buffered)
        buffered = 0
    }

    private fun chunk(name: String, bytes: ByteArray, count: Int = bytes.size) {
        val type = name.toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply { update(type); update(bytes, 0, count) }
        output.writeInt(count)
        output.write(type)
        output.write(bytes, 0, count)
        output.writeInt(crc.value.toInt())
    }
}
