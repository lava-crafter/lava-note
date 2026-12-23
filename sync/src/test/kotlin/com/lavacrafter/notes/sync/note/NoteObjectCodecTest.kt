// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.note

import com.lavacrafter.notes.sync.model.ObjectKey
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class NoteObjectCodecTest {
    private val codec = NoteObjectCodec

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private fun columns(vararg points: FloatArray, times: LongArray = LongArray(points.size) { 10L * it }, tilt: Float = StrokeColumns.NONE) =
        StrokeColumns(
            FloatArray(points.size) { points[it][0] }, FloatArray(points.size) { points[it][1] }, FloatArray(points.size) { 0.5f },
            times, FloatArray(points.size) { tilt }, FloatArray(points.size) { StrokeColumns.NONE },
        )

    private val stroke = StrokePayload(
        StrokeStyle(
            color = 0xff000000.toInt(), width = 4f, toolType = 1, penMode = 2, epsilon = 0.1f, space = StrokeSpace.PAGE,
            maxPressure = 1f, minWidthRatio = 0.68f,
        ),
        columns(floatArrayOf(1f, 2f), floatArrayOf(3f, 4f), times = longArrayOf(5, 3)),
    )
    private val image = ImagePayload("images/a.png", 1f, 2f, 30f, 40f, 300, 400, cropRight = 1f, cropBottom = 1f)
    private val pdfBackground = PageBackground(
        BackgroundKind.PDF_PAGE, params = listOf(BackgroundParam("b", "2"), BackgroundParam("a", "1")),
        assetPath = "pdf/x.pdf", pdfPageIndex = 0, pdfWidth = 595f, pdfHeight = 842f, pdfMetricsVersion = 1,
    )
    private val page = PageObject(
        meta = PageMeta(PageKind.PDF, 595f, 842f, pdfBackground, createdAt = 1000),
        strokes = listOf(PageElement(7, codec.encode(stroke)), PageElement(3, byteArrayOf(1))),
        images = listOf(PageElement(2, codec.encode(image)), PageElement(1, byteArrayOf(2))),
        math = listOf(PageElement(9, byteArrayOf(3)), PageElement(8, byteArrayOf(4))),
    )
    private val pageList = PageListObject(pages = listOf(PageListEntry(5, 1000), PageListEntry(2, 900)))
    private val meta = NoteMetaObject(
        defaultWidth = 794f, defaultHeight = 1123f, defaultBackground = PageBackground(BackgroundKind.GRID, templateId = "t"),
        branches = listOf(BranchInfo("main", "Main", 1), BranchInfo("branch_x", "Other", 2, sourceBranchId = "main", icon = "", color = "red")),
    )

    /** A change here changes every hash of that object: it needs a new format version. */
    @Test
    fun encodingsAreFixed() {
        val small = PageObject(
            meta = page.meta, strokes = listOf(PageElement(7, byteArrayOf(1))),
            images = listOf(PageElement(2, byteArrayOf(2))), math = listOf(PageElement(9, byteArrayOf(3))),
        )
        val encodings = mapOf(
            "stroke" to codec.encode(stroke), "image" to codec.encode(image), "page" to codec.encode(small),
            "page-list" to codec.encode(pageList), "note-meta" to codec.encode(meta),
            "note-math" to codec.encode(NoteMathObject(payload = byteArrayOf(1, 2))),
        )
        assertEquals(
            """
            stroke 0a1f0d000000ff1500008040180120022dcdcccc3d38014d0000803f557b142e3f12080000803f000040401a08000000400000804022080000003f0000003f2a020a03
            image 0a0c696d616765732f612e706e67150000803f1d00000040250000f0412d0000204230ac023890035d0000803f650000803f
            page 0801123c08011500c014441d00805244222b08051a060a01611201311a060a016212013222097064662f782e70646628003500c014443d00805244400128e8071a050807120101220508021201022a050809120103
            page-list 08011205080510e80712050802108407
            note-meta 080115008046441d00608c44220508021201742a0e0a046d61696e12044d61696e18012a200a086272616e63685f7812054f74686572180222046d61696e2a003203726564
            note-math 080112020102
            """.trimIndent(),
            encodings.entries.joinToString("\n") { (name, bytes) -> "$name ${hex(bytes)}" },
        )
    }

    @Test
    fun decodingGivesTheNormalizedObject() {
        assertEquals(codec.normalized(page), codec.decodePage(codec.encode(page)))
        assertEquals(codec.normalized(pageList), codec.decodePageList(codec.encode(pageList)))
        assertEquals(codec.normalized(meta), codec.decodeNoteMeta(codec.encode(meta)))
        assertEquals(stroke, codec.decodeStroke(codec.encode(stroke)))
        assertEquals(image, codec.decodeImage(codec.encode(image)))
        assertArrayEquals(byteArrayOf(5), codec.decodeNoteMath(codec.encode(NoteMathObject(payload = byteArrayOf(5)))).payload)
    }

    @Test
    fun strokesAndMathKeepTheirOrderAndImagesAreSorted() {
        val read = codec.decodePage(codec.encode(page))
        assertEquals(listOf(7L, 3L), read.strokes.map { it.id })
        assertEquals(listOf(9L, 8L), read.math.map { it.id })
        assertEquals(listOf(1L, 2L), read.images.map { it.id })
        // Which stroke lies on top is content.
        assertFalse(codec.encode(page).contentEquals(codec.encode(page.copy(strokes = page.strokes.reversed()))))
        assertArrayEquals(codec.encode(page), codec.encode(page.copy(images = page.images.reversed())))
    }

    @Test
    fun equalContentGivesEqualBytes() {
        fun background(vararg params: Pair<String, String>) = PageMeta(background = PageBackground(params = params.map { BackgroundParam(it.first, it.second) }))
        // In UTF-8 the last one sorts after the middle one; in UTF-16 before it.
        val sorted = listOf("a" to "1", "\uFF5E" to "2", "\uD83D\uDE00" to "3")
        val expected = codec.encode(background(*sorted.toTypedArray()))
        for (order in listOf(sorted.reversed(), listOf(sorted[1], sorted[2], sorted[0]))) {
            assertArrayEquals(expected, codec.encode(background(*order.toTypedArray())))
        }
        assertEquals(sorted.map { it.first }, codec.normalized(PageObject(meta = background(*sorted.reversed().toTypedArray()))).meta.background.params.map { it.name })

        assertArrayEquals(codec.encode(image.copy(x = 0f)), codec.encode(image.copy(x = -0f)))
        val otherNaN = Float.fromBits(0x7fc00001)
        assertArrayEquals(codec.encode(image.copy(x = Float.NaN)), codec.encode(image.copy(x = otherNaN)))
        assertArrayEquals(
            codec.encode(stroke.copy(columns = columns(floatArrayOf(0f, Float.NaN)))),
            codec.encode(stroke.copy(columns = columns(floatArrayOf(-0f, otherNaN)))),
        )
        // Null and zero are different values.
        val background = page.meta.background
        assertFalse(codec.encode(page.meta).contentEquals(codec.encode(page.meta.copy(background = background.copy(pdfPageIndex = null)))))
    }

    @Test
    fun aColumnIsLeftOutOnlyWhenNoPointHasAValue() {
        val without = columns(floatArrayOf(1f, 2f), floatArrayOf(3f, 4f))
        val with = StrokeColumns(without.x, without.y, without.pressure, without.time, floatArrayOf(StrokeColumns.NONE, 0.5f), without.orientation)
        assertEquals(with, codec.decodeStroke(codec.encode(StrokePayload(stroke.style, with))).columns)
        assertEquals(without, codec.decodeStroke(codec.encode(StrokePayload(stroke.style, without))).columns)
        val empty = columns()
        assertEquals(empty, codec.decodeStroke(codec.encode(StrokePayload(stroke.style, empty))).columns)
    }

    @Test
    fun randomStrokesSurviveARoundTrip() {
        val random = Random(1)
        repeat(200) {
            val count = random.nextInt(0, 40)
            fun floats() = FloatArray(count) { if (random.nextInt(8) == 0) StrokeColumns.NONE else random.nextFloat() * 2000 - 1000 }
            val times = LongArray(count) { if (random.nextInt(10) == 0) random.nextLong() else random.nextLong(0, 5000) }
            val value = StrokePayload(stroke.style.copy(color = random.nextInt()), StrokeColumns(floats(), floats(), floats(), times, floats(), floats()))
            val bytes = codec.encode(value)
            assertEquals(value, codec.decodeStroke(bytes))
            assertArrayEquals(bytes, codec.encode(codec.decodeStroke(bytes)))
        }
    }

    @Test
    fun aNewerFormatIsToldApartFromDamage() {
        // Field 1 = 2, then a field this version does not know.
        val newer = byteArrayOf(0x08, 0x02, 0x7a, 0x01, 0x00)
        for (decode in listOf<(ByteArray) -> Any>(codec::decodePage, codec::decodePageList, codec::decodeNoteMeta, codec::decodeNoteMath)) {
            assertEquals(2, assertThrows(NewerNoteObjectFormatException::class.java) { decode(newer) }.format)
            for (damaged in listOf(ByteArray(0), byteArrayOf(0x08, 0x00), byteArrayOf(0x08), byteArrayOf(-1, -1))) {
                val refused = assertThrows(NoteObjectFormatException::class.java) { decode(damaged) }
                assertFalse(refused is NewerNoteObjectFormatException)
            }
        }
    }

    @Test
    fun anotherEncodingOfTheSameObjectIsRefused() {
        val bytes = codec.encode(pageList)
        // An unknown field, and a default value written out.
        for (extra in listOf(byteArrayOf(0x7a, 0x01, 0x00), byteArrayOf(0x12, 0x02, 0x08, 0x00))) {
            assertThrows(NoteObjectFormatException::class.java) { codec.decodePageList(bytes + extra) }
        }
        val strokeBytes = codec.encode(stroke)
        assertThrows(NoteObjectFormatException::class.java) { codec.decodeStroke(strokeBytes.copyOf(strokeBytes.size - 1)) }
        // A page whose images are not in ID order.
        val image1 = byteArrayOf(0x22, 0x05, 0x08, 0x01, 0x12, 0x01, 0x02)
        val image2 = byteArrayOf(0x22, 0x05, 0x08, 0x02, 0x12, 0x01, 0x02)
        val start = byteArrayOf(0x08, 0x01)
        assertEquals(2, codec.decodePage(start + image1 + image2).images.size)
        assertThrows(NoteObjectFormatException::class.java) { codec.decodePage(start + image2 + image1) }
        assertThrows(NoteObjectFormatException::class.java) { codec.decodePage(start + image1 + image1) }
    }

    /** Wherever it is cut: inside a string, the library itself does not notice. */
    @Test
    fun aCutObjectIsRefused() {
        val meta = codec.encode(NoteMetaObject(defaultWidth = 1f, defaultHeight = 1f, defaultBackground = PageBackground(templateId = "template"), branches = listOf(BranchInfo("main", "Main", 1))))
        val bytes = codec.encode(image)
        assertThrows(NoteObjectFormatException::class.java) { codec.decodeImage(bytes.copyOf(5)) }
        for (length in 1 until bytes.size) try { codec.decodeImage(bytes.copyOf(length)) } catch (_: NoteObjectFormatException) {}
        for (length in 1 until meta.size) try { codec.decodeNoteMeta(meta.copyOf(length)) } catch (_: NoteObjectFormatException) {}
    }

    @Test
    fun repeatedIdsAreRefused() {
        val twice = listOf(PageElement(1, byteArrayOf(1)), PageElement(1, byteArrayOf(2)))
        assertThrows(IllegalArgumentException::class.java) { codec.encode(PageObject(strokes = twice)) }
        assertThrows(IllegalArgumentException::class.java) { codec.encode(PageListObject(pages = listOf(PageListEntry(1, 1), PageListEntry(1, 2)))) }
    }

    @Test
    fun keysAreParsedBack() {
        val keys = listOf(
            NoteObjectKey.Page("uuid", "main", 12), NoteObjectKey.Page("uuid", "a/b", 1), NoteObjectKey.PageList("uuid", "branch_1"),
            NoteObjectKey.Meta("uuid"), NoteObjectKey.Math("uuid"),
        )
        for (key in keys) assertEquals(key, NoteObjectKey.parse(key.toObjectKey()))
        val invalid = listOf("page" to "uuid", "page" to "uuid/main", "page" to "uuid/main/x", "page" to "uuid/main/01", "page-list" to "uuid", "note-meta" to "uuid/x", "tasks" to "uuid")
        for ((type, id) in invalid) assertNull("$type $id", NoteObjectKey.parse(ObjectKey(type, id)))
    }
}
