// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
class NotePreviewCacheTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun anOlderPreviewIsKeptWithoutItsMarginsUntilTheFileChanges() {
        val file = folder.newFile("preview.png")
        write(file, width = 512, height = 512, pageLeft = 75f, pageRight = 437f, modifiedAt = 1_000_000L)
        assertNull(NotePreviewCache.get(file.path, 1L))

        val older = requireNotNull(NotePreviewCache.load(file.path, 1L))
        assertEquals(362 to 512, older.width to older.height)
        assertSame(older, NotePreviewCache.get(file.path, 1L))
        assertSame(older, NotePreviewCache.load(file.path, 1L))

        write(file, width = 724, height = 1024, pageLeft = 0f, pageRight = 724f, modifiedAt = 2_000_000L)
        val redrawn = requireNotNull(NotePreviewCache.load(file.path, 1L))
        assertEquals(724 to 1024, redrawn.width to redrawn.height)

        NotePreviewCache.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertSame(redrawn, NotePreviewCache.get(file.path, 1L))
        NotePreviewCache.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertNull(NotePreviewCache.get(file.path, 1L))
    }

    private fun write(file: File, width: Int, height: Int, pageLeft: Float, pageRight: Float, modifiedAt: Long) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawRect(pageLeft, 0f, pageRight, height.toFloat(), Paint().apply { color = Color.WHITE })
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        check(file.setLastModified(modifiedAt))
    }
}
