// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

@file:OptIn(ExperimentalSerializationApi::class)

package com.lavacrafter.notes.sync.note

import java.io.ByteArrayOutputStream
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.protobuf.ProtoBuf

/** Bytes that are not the canonical encoding of the object they should be. */
open class NoteObjectFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * An object that needs format version [format], above the one this app knows. It must be left alone:
 * writing back what this version understands of it would drop the rest.
 */
class NewerNoteObjectFormatException(val format: Int) :
    NoteObjectFormatException("object format $format is newer than ${NoteObjectCodec.FORMAT}")

/**
 * The canonical encoding of a note's content objects: the same content always gives the same bytes,
 * whichever device encodes it, because sync compares hashes. Encoding normalizes (see
 * docs/sync-objects.md). Decoding refuses anything it would not itself have encoded, so that
 * decoding and encoding again never changes an object: an accepted but different encoding would be
 * seen as a change and sent back.
 */
object NoteObjectCodec {
    /** The newest object format this version writes and reads. */
    const val FORMAT = 1

    private val proto = ProtoBuf

    /** The object as it is encoded: this is what decoding its bytes returns. */
    fun normalized(page: PageObject): PageObject = PageObject(
        meta = page.meta.normalized(),
        strokes = page.strokes.requireDistinct("stroke"),
        images = page.images.requireDistinct("image").sortedBy(PageElement::id),
        math = page.math.requireDistinct("math"),
        format = FORMAT,
    )

    fun normalized(list: PageListObject): PageListObject {
        require(list.pages.distinctBy(PageListEntry::pageId).size == list.pages.size) { "a page is listed twice" }
        return list.copy(format = FORMAT)
    }

    fun normalized(meta: NoteMetaObject): NoteMetaObject {
        require(meta.branches.distinctBy(BranchInfo::branchId).size == meta.branches.size) { "a branch is listed twice" }
        return NoteMetaObject(
            defaultWidth = meta.defaultWidth.canonical(),
            defaultHeight = meta.defaultHeight.canonical(),
            defaultBackground = meta.defaultBackground.normalized(),
            branches = meta.branches,
            format = FORMAT,
        )
    }

    fun encode(page: PageObject): ByteArray = encode(PageObject.serializer(), normalized(page))

    fun encode(list: PageListObject): ByteArray = encode(PageListObject.serializer(), normalized(list))

    fun encode(meta: NoteMetaObject): ByteArray = encode(NoteMetaObject.serializer(), normalized(meta))

    fun encode(math: NoteMathObject): ByteArray = encode(NoteMathObject.serializer(), NoteMathObject(FORMAT, math.payload))

    fun encode(stroke: StrokePayload): ByteArray = encode(StrokeMessage.serializer(), message(stroke))

    fun encode(image: ImagePayload): ByteArray = encode(ImagePayload.serializer(), image.normalized())

    /** The canonical bytes of page properties alone, to compare them without the page's content. */
    fun encode(meta: PageMeta): ByteArray = encode(PageMeta.serializer(), meta.normalized())

    fun decodePage(bytes: ByteArray): PageObject = decodeObject(bytes, PageObject.serializer(), ::encode)

    fun decodePageList(bytes: ByteArray): PageListObject = decodeObject(bytes, PageListObject.serializer(), ::encode)

    fun decodeNoteMeta(bytes: ByteArray): NoteMetaObject = decodeObject(bytes, NoteMetaObject.serializer(), ::encode)

    fun decodeNoteMath(bytes: ByteArray): NoteMathObject = decodeObject(bytes, NoteMathObject.serializer(), ::encode)

    fun decodeImage(payload: ByteArray): ImagePayload = decode(payload, { proto.decodeFromByteArray(ImagePayload.serializer(), it) }, ::encode)

    fun decodeStroke(payload: ByteArray): StrokePayload =
        decode(payload, { stroke(proto.decodeFromByteArray(StrokeMessage.serializer(), it)) }, ::encode)

    private fun <T> encode(serializer: KSerializer<T>, value: T): ByteArray = proto.encodeToByteArray(serializer, value)

    private fun <T> decodeObject(bytes: ByteArray, serializer: KSerializer<T>, encode: (T) -> ByteArray): T {
        val format = try {
            proto.decodeFromByteArray(ObjectFormat.serializer(), bytes).format
        } catch (e: IllegalArgumentException) {
            // SerializationException is one too.
            throw NoteObjectFormatException("not a note object", e)
        } catch (e: IndexOutOfBoundsException) {
            throw NoteObjectFormatException("not a note object", e)
        }
        if (format > FORMAT) throw NewerNoteObjectFormatException(format)
        if (format < 1) throw NoteObjectFormatException("object format $format")
        return decode(bytes, { proto.decodeFromByteArray(serializer, it) }, encode)
    }

    private fun <T> decode(bytes: ByteArray, read: (ByteArray) -> T, encode: (T) -> ByteArray): T {
        val (value, again) = try {
            val value = read(bytes)
            value to encode(value)
        } catch (e: BufferUnderflowException) {
            throw NoteObjectFormatException("a column is cut short", e)
        } catch (e: IndexOutOfBoundsException) {
            // The library does not check the length of a string.
            throw NoteObjectFormatException("a string is cut short", e)
        } catch (e: IllegalArgumentException) {
            // SerializationException is one too.
            throw NoteObjectFormatException("malformed note object: ${e.message}", e)
        }
        if (!again.contentEquals(bytes)) throw NoteObjectFormatException("not in the canonical encoding")
        return value
    }

    private fun List<PageElement>.requireDistinct(what: String): List<PageElement> = also {
        val seen = HashSet<Long>(size * 2)
        forEach { require(seen.add(it.id)) { "$what ${it.id} is on the page twice" } }
    }

    private fun PageMeta.normalized() =
        copy(width = width.canonical(), height = height.canonical(), background = background.normalized())

    private fun PageBackground.normalized(): PageBackground {
        require(params.distinctBy(BackgroundParam::name).size == params.size) { "a background parameter is there twice" }
        return copy(
            params = params.sortedWith { a, b -> compareUtf8(a.name, b.name) },
            pdfWidth = pdfWidth?.canonical(),
            pdfHeight = pdfHeight?.canonical(),
        )
    }

    private fun ImagePayload.normalized() = copy(
        x = x.canonical(), y = y.canonical(), width = width.canonical(), height = height.canonical(),
        rotationDegrees = rotationDegrees.canonical(),
        cropLeft = cropLeft.canonical(), cropTop = cropTop.canonical(),
        cropRight = cropRight.canonical(), cropBottom = cropBottom.canonical(),
    )

    private fun message(stroke: StrokePayload): StrokeMessage {
        val style = stroke.style
        val columns = stroke.columns
        return StrokeMessage(
            style = style.copy(
                width = style.width.canonical(), epsilon = style.epsilon.canonical(), unitLengthCm = style.unitLengthCm.canonical(),
                minPressure = style.minPressure.canonical(), maxPressure = style.maxPressure.canonical(),
                minWidthRatio = style.minWidthRatio.canonical(),
            ),
            x = floats(columns.x),
            y = floats(columns.y),
            pressure = floats(columns.pressure),
            time = times(columns.time),
            tilt = if (columns.tilt.all { it == StrokeColumns.NONE }) null else floats(columns.tilt),
            orientation = if (columns.orientation.all { it == StrokeColumns.NONE }) null else floats(columns.orientation),
        )
    }

    private fun stroke(message: StrokeMessage): StrokePayload {
        val x = floats(message.x)
        fun optional(column: ByteArray?) = if (column == null) FloatArray(x.size) { StrokeColumns.NONE } else floats(column)
        return StrokePayload(
            message.style,
            StrokeColumns(x, floats(message.y), floats(message.pressure), times(message.time, x.size), optional(message.tilt), optional(message.orientation)),
        )
    }

    private fun floats(values: FloatArray): ByteArray? {
        if (values.isEmpty()) return null
        val buffer = ByteBuffer.allocate(values.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        for (value in values) buffer.putFloat(value.canonical())
        return buffer.array()
    }

    private fun floats(column: ByteArray?): FloatArray {
        if (column == null) return FloatArray(0)
        require(column.size % Float.SIZE_BYTES == 0) { "a column of ${column.size} bytes" }
        val buffer = ByteBuffer.wrap(column).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(column.size / Float.SIZE_BYTES) { buffer.getFloat() }
    }

    private fun times(values: LongArray): ByteArray? {
        if (values.isEmpty()) return null
        val out = ByteArrayOutputStream(values.size + 8)
        var previous = 0L
        for (value in values) {
            // Wraps around on overflow, and back when read.
            val delta = value - previous
            previous = value
            var rest = (delta shl 1) xor (delta shr 63)
            while (rest and 0x7fL.inv() != 0L) {
                out.write((rest.toInt() and 0x7f) or 0x80)
                rest = rest ushr 7
            }
            out.write(rest.toInt())
        }
        return out.toByteArray()
    }

    private fun times(column: ByteArray?, count: Int): LongArray {
        val buffer = ByteBuffer.wrap(column ?: ByteArray(0))
        var previous = 0L
        val values = LongArray(count) {
            var rest = 0L
            var shift = 0
            while (true) {
                require(shift < 64) { "a time longer than 64 bits" }
                val next = buffer.get().toInt()
                rest = rest or ((next and 0x7f).toLong() shl shift)
                shift += 7
                if (next and 0x80 == 0) break
            }
            previous += (rest ushr 1) xor -(rest and 1L)
            previous
        }
        require(!buffer.hasRemaining()) { "more times than points" }
        return values
    }

    /** One bit pattern for zero and one for NaN; every other value as it is. */
    private fun Float.canonical(): Float = if (this == 0f) 0f else if (isNaN()) Float.NaN else this

    /** The order of the names' UTF-8 bytes, unsigned, which every platform can reproduce. */
    fun compareUtf8(a: String, b: String): Int {
        val first = a.toByteArray()
        val second = b.toByteArray()
        for (i in 0 until minOf(first.size, second.size)) {
            // Not Arrays.compareUnsigned: Android has it only from API 33.
            if (first[i] != second[i]) return (first[i].toInt() and 0xff).compareTo(second[i].toInt() and 0xff)
        }
        return first.size.compareTo(second.size)
    }
}
