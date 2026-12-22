// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotePreviewFileTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun anOlderPortraitPreviewLosesItsSideMargins() {
        // A4 in the old square: 362 px wide, both edges inside a pixel.
        val bitmap = requireNotNull(decodeNotePreview(preview(512, 512, RectF(74.99f, 0f, 437.01f, 512f))))
        assertEquals(362 to 512, bitmap.width to bitmap.height)
        assertEquals(Color.WHITE, bitmap.getPixel(0, 0))
        assertEquals(Color.WHITE, bitmap.getPixel(361, 511))
    }

    @Test
    fun anOlderLandscapePreviewLosesItsTopAndBottomMargins() {
        val bitmap = requireNotNull(decodeNotePreview(preview(512, 512, RectF(0f, 128f, 512f, 384f))))
        assertEquals(512 to 256, bitmap.width to bitmap.height)
    }

    @Test
    fun squareAndNewPreviewsAreReadAsTheyAre() {
        assertEquals(512, requireNotNull(decodeNotePreview(preview(512, 512, RectF(0f, 0f, 512f, 512f)))).width)
        val current = requireNotNull(decodeNotePreview(preview(724, 1024, RectF(0f, 0f, 724f, 1024f))))
        assertEquals(724 to 1024, current.width to current.height)
    }

    @Test
    fun anEmptyPictureAndADamagedFileDoNotFail() {
        assertEquals(512, requireNotNull(decodeNotePreview(preview(512, 512, RectF()))).width)
        assertNull(decodeNotePreview(File(folder.root, "missing.png").path))
        assertNull(decodeNotePreview(folder.newFile().apply { writeText("not a picture") }.path))
    }

    @Test
    fun atHalfSizeOnlyTodaysPreviewsGetSmaller() {
        val current = requireNotNull(decodeNotePreview(preview(724, 1024, RectF(0f, 0f, 724f, 1024f)), halfSize = true))
        assertEquals(362 to 512, current.width to current.height)
        // Half of a square one is as large as an older one, but has no margins to lose.
        val square = requireNotNull(decodeNotePreview(preview(1024, 1024, RectF(200f, 0f, 800f, 1024f)), halfSize = true))
        assertEquals(512 to 512, square.width to square.height)
        val older = requireNotNull(decodeNotePreview(preview(512, 512, RectF(75f, 0f, 437f, 512f)), halfSize = true))
        assertEquals(362 to 512, older.width to older.height)
    }

    @Test
    fun aPreviewThereIsNoMemoryForIsMissing() {
        val path = preview(724, 1024, RectF(0f, 0f, 724f, 1024f))
        assertNull(decodeNotePreview(path, decodeFile = { _, _ -> throw OutOfMemoryError("test") }))
    }

    @Test
    fun onlyAnOlderPreviewCountsAsLegacy() {
        assertTrue(isLegacyNotePreview(File(preview(512, 512, RectF(75f, 0f, 437f, 512f)))))
        assertFalse(isLegacyNotePreview(File(preview(724, 1024, RectF(0f, 0f, 724f, 1024f)))))
        assertFalse(isLegacyNotePreview(File(folder.root, "missing.png")))
        assertFalse(isLegacyNotePreview(folder.newFile().apply { writeText("not a picture") }))
    }

    private fun preview(width: Int, height: Int, page: RectF): String {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawRect(page, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        return folder.newFile().apply {
            outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }.path
    }
}
