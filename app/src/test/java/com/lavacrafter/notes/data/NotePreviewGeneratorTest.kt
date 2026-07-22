package com.lavacrafter.notes.data

import android.graphics.Color
import android.graphics.RectF
import com.lavacrafter.notes.math.GeoObject
import com.lavacrafter.notes.math.MathWidget
import com.lavacrafter.notes.math.MathWidgetStorageRole
import com.lavacrafter.notes.math.notePageIndexToStoredMathPageIndex
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotePreviewGeneratorTest {
    private lateinit var notesRoot: File
    private lateinit var fileStore: NoteContentFileStore
    private lateinit var generator: NotePreviewGenerator

    @Before
    fun setUp() {
        notesRoot = Files.createTempDirectory("note-preview-generator").toFile()
        fileStore = NoteContentFileStore(RuntimeEnvironment.getApplication(), notesRoot)
        generator = NotePreviewGenerator(fileStore)
    }

    @After
    fun tearDown() {
        notesRoot.deleteRecursively()
    }

    @Test
    fun emptyContentDoesNotCreatePreview() {
        val noteId = 101L

        val result = generator.generate(noteId, strokes = emptyList())

        assertEquals(null, result)
        assertFalse(fileStore.previewFile(noteId).exists())
    }

    @Test
    fun mathOnlyContentCreatesPngPreview() {
        val noteId = 102L
        val widget = MathWidget(
            id = 1L,
            geoObjects = listOf(GeoObject.Point(x = 50f, y = 50f, radius = 12f, color = Color.BLACK)),
            bounds = RectF(20f, 20f, 100f, 100f),
            storageRole = MathWidgetStorageRole.NOTE_PAGE,
            pageIndex = notePageIndexToStoredMathPageIndex(0),
        )

        val result = generator.generate(noteId, strokes = emptyList(), mathWidgets = listOf(widget))

        assertNotNull(result)
        val preview = fileStore.previewFile(noteId)
        assertTrue(preview.isFile)
        assertTrue(preview.length() > 0L)
        assertEquals(preview.absolutePath, result)
    }
}
