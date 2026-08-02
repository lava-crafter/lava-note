package com.lavacrafter.notes.canvas.scene

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.CanvasViewportTransform
import java.io.FileOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CanvasDocumentContentViewTest {
    @Test
    fun movedImageSceneRendersAtNewPosition() {
        val context = RuntimeEnvironment.getApplication()
        val noteId = 91_001L
        val fileStore = NoteContentFileStore(context)
        val imageFile = fileStore.imageAssetsDir(noteId).resolve("move-test.png")
        imageFile.parentFile?.mkdirs()
        val source = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.RED)
        }
        FileOutputStream(imageFile).use {
            source.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        source.recycle()

        val view = CanvasDocumentContentView(context)
        view.layout(0, 0, 120, 120)
        val coordinator = CanvasSceneCoordinator()
        val initialImage = image(x = 10f, y = 10f)
        view.applyScene(snapshot(coordinator, noteId, fileStore, initialImage))

        val initialFrame = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(initialFrame))
        assertEquals(Color.RED, initialFrame.getPixel(15, 15))

        val movedImage = initialImage.copy(xOnPage = 70f, yOnPage = 60f)
        view.applyScene(snapshot(coordinator, noteId, fileStore, movedImage))
        val movedFrame = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(movedFrame))

        assertEquals(Color.TRANSPARENT, movedFrame.getPixel(15, 15))
        assertEquals(Color.RED, movedFrame.getPixel(75, 65))
        initialFrame.recycle()
        movedFrame.recycle()
        fileStore.deleteNoteFiles(noteId)
    }

    @Test
    fun contentRevisionDuringViewportPresentationRendersLatestImageSnapshot() {
        val context = RuntimeEnvironment.getApplication()
        val noteId = 91_002L
        val fileStore = NoteContentFileStore(context)
        val imageFile = fileStore.imageAssetsDir(noteId).resolve("move-test.png")
        imageFile.parentFile?.mkdirs()
        Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).also { source ->
            source.eraseColor(Color.RED)
            FileOutputStream(imageFile).use {
                source.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            source.recycle()
        }

        val view = CanvasDocumentContentView(context)
        view.layout(0, 0, 120, 120)
        val coordinator = CanvasSceneCoordinator()
        view.applyScene(snapshot(coordinator, noteId, fileStore, image(10f, 10f)))

        val presented = snapshot(
            coordinator = coordinator,
            noteId = noteId,
            fileStore = fileStore,
            image = image(70f, 60f),
            isInteracting = true,
        )
        view.applyScene(presented)
        view.setViewportTransformPresentation(presented.viewport.presentationTransform)

        val frame = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(frame))
        assertEquals(Color.TRANSPARENT, frame.getPixel(15, 15))
        assertEquals(Color.RED, frame.getPixel(75, 65))
        frame.recycle()
        fileStore.deleteNoteFiles(noteId)
    }

    private fun snapshot(
        coordinator: CanvasSceneCoordinator,
        noteId: Long,
        fileStore: NoteContentFileStore,
        image: ImageObjectData,
        isInteracting: Boolean = false,
    ): CanvasSceneSnapshot {
        return coordinator.snapshot(
            CanvasSceneInput(
                noteId = noteId,
                branchId = "main",
                drawingData = DrawingData(),
                layoutRevision = 0L,
                canvasConfig = CanvasConfig(),
                canvasDimensions = null,
                pageLayout = null,
                pageGapPx = 0f,
                pageContents = emptyList(),
                imageObjects = listOf(image),
                mathWidgets = emptyList(),
                noteContentFileStore = fileStore,
                viewportTransform = CanvasViewportTransform(1f, 0f, 0f),
                viewportRect = RectF(0f, 0f, 120f, 120f),
                isInteracting = isInteracting,
            )
        )
    }

    private fun image(x: Float, y: Float): ImageObjectData {
        return ImageObjectData(
            id = 1L,
            pageIndex = 0,
            sourcePath = "images/move-test.png",
            xOnPage = x,
            yOnPage = y,
            width = 20f,
            height = 20f,
        )
    }
}
