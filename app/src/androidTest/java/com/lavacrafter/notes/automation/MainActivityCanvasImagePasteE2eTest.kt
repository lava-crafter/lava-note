package com.lavacrafter.notes.automation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.ViewConfiguration
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.content.FileProvider
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SelectionHandle
import com.lavacrafter.notes.SelectionOverlayView
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@LargeTest
class MainActivityCanvasImagePasteE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun lassoRequiresLongPressAndCopiedOrCutImageCanBePastedAgain() {
        val fixture = DeviceTestFixture()
        val testId = "CANVAS-IMAGE-PASTE-E2E-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Clipboard image automation note")

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }

        installTestImageInClipboard(fixture.context)
        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_lasso)).performClick()
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0]

        assertNoPasteAction("selecting lasso must not open paste")
        tapAtCenter(surface.fetchSemanticsNode().boundsInRoot.center)
        composeRule.waitForIdle()
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 250L)
        composeRule.waitForIdle()
        assertNoPasteAction("finger tap in lasso must not open paste")

        longPressAtCenter(surface.fetchSemanticsNode().boundsInRoot.center)
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText(text(R.string.canvas_paste)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(text(R.string.canvas_paste)).assertIsDisplayed().performClick()
        waitForImageCount(fixture, noteId, 1)
        assertSelectionMenuDisplayed()

        val imageBeforeRotation = fixture.imageObjects(noteId).single()
        rotateSelectedImageWithStylus()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            runCatching { kotlin.math.abs(fixture.imageObjects(noteId).single().rotationDegrees) > 110f }
                .getOrDefault(false)
        }
        val imageAfterInitialRotation = fixture.imageObjects(noteId).single()
        assertEquals(imageBeforeRotation.width, imageAfterInitialRotation.width, 0.01f)
        assertEquals(imageBeforeRotation.height, imageAfterInitialRotation.height, 0.01f)
        assertSelectionFrameFollowsDiagonalRotation()
        assertSelectionMenuDisplayed()
        assertSelectionMenuAvoidsAllHandles()

        rotateSelectedImageUsingExpandedTarget()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            runCatching {
                kotlin.math.abs(
                    fixture.imageObjects(noteId).single().rotationDegrees - imageAfterInitialRotation.rotationDegrees,
                ) > 10f
            }.getOrDefault(false)
        }
        val imageAfterRotation = fixture.imageObjects(noteId).single()
        assertSelectionMenuAvoidsAllHandles()

        resizeSelectedImageAlongRotatedWidthAxis()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            runCatching {
                fixture.imageObjects(noteId).single().width > imageAfterRotation.width * 1.2f
            }.getOrDefault(false)
        }
        val imageAfterResize = fixture.imageObjects(noteId).single()
        assertEquals(imageAfterRotation.height, imageAfterResize.height, 0.01f)
        assertEquals(imageAfterRotation.rotationDegrees, imageAfterResize.rotationDegrees, 0.5f)

        moveSelectedImageAfterRotation()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            runCatching {
                val moved = fixture.imageObjects(noteId).single()
                kotlin.math.abs(moved.xOnPage - imageAfterResize.xOnPage) > 5f ||
                    kotlin.math.abs(moved.yOnPage - imageAfterResize.yOnPage) > 5f
            }.getOrDefault(false)
        }
        val imageAfterMove = fixture.imageObjects(noteId).single()
        assertEquals(imageAfterResize.width, imageAfterMove.width, 0.01f)
        assertEquals(imageAfterResize.height, imageAfterMove.height, 0.01f)
        assertEquals(imageAfterResize.rotationDegrees, imageAfterMove.rotationDegrees, 0.5f)
        assertSelectionMenuDisplayed()

        composeRule.onNodeWithText(text(R.string.canvas_copy)).performClick()
        waitForReadableClipboardImage(fixture.context)
        assertEquals(1, fixture.imageObjects(noteId).size)
        assertSelectionMenuDisplayed()

        composeRule.onNodeWithText(text(R.string.canvas_paste)).performClick()
        waitForImageCount(fixture, noteId, 2)
        assertSelectionMenuDisplayed()

        composeRule.onNodeWithText(text(R.string.canvas_cut)).performClick()
        waitForImageCount(fixture, noteId, 1)
        assertTrue(composeRule.onAllNodesWithText(text(R.string.canvas_cut)).fetchSemanticsNodes().isEmpty())
        waitForReadableClipboardImage(fixture.context)

        longPressAtCenter(surface.fetchSemanticsNode().boundsInRoot.center)
        composeRule.onNodeWithText(text(R.string.canvas_paste)).performClick()
        waitForImageCount(fixture, noteId, 2)
        assertSelectionMenuDisplayed()

        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_undo)).performClick()
        waitForImageCount(fixture, noteId, 1)
        assertTrue(fixture.fileStore.imageAssetsDir(noteId).listFiles().orEmpty().isNotEmpty())
        fixture.writeStateSnapshot(TestRun.runId, testId, "canvas-image-paste-e2e")
    }

    private fun installTestImageInClipboard(context: Context) {
        val directory = File(context.cacheDir, "canvas_clipboard").apply { mkdirs() }
        val file = File(directory, "device-e2e-source.png")
        val bitmap = Bitmap.createBitmap(80, 50, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.argb(210, 230, 70, 40))
        file.outputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
        bitmap.recycle()
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.clipboard-files",
            file,
        )
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newUri(context.contentResolver, "Device E2E image", uri))
    }

    private fun waitForImageCount(fixture: DeviceTestFixture, noteId: Long, expected: Int) {
        val deadline = SystemClock.uptimeMillis() + 20_000L
        var lastCount: Int? = null
        var lastFailure: Throwable? = null
        while (SystemClock.uptimeMillis() < deadline) {
            composeRule.waitForIdle()
            val result = runCatching { fixture.imageObjects(noteId).size }
            lastCount = result.getOrNull()
            lastFailure = result.exceptionOrNull()
            if (lastCount == expected) return
            SystemClock.sleep(50L)
        }
        throw AssertionError(
            "Expected $expected persisted images, last count=$lastCount",
            lastFailure,
        )
    }

    private fun waitForReadableClipboardImage(context: Context) {
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val uri = runCatching { clipboard.primaryClip?.getItemAt(0)?.uri }.getOrNull()
            uri != null && runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.read() >= 0 } == true
            }.getOrDefault(false)
        }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertNotNull(clipboard.primaryClip?.getItemAt(0)?.uri)
    }

    private fun assertSelectionMenuDisplayed() {
        listOf(
            R.string.canvas_cut,
            R.string.canvas_copy,
            R.string.canvas_paste,
            R.string.canvas_delete,
        ).map(::text).forEach { label ->
            composeRule.onNodeWithText(label).assertIsDisplayed()
        }
    }

    private fun assertNoPasteAction(message: String) {
        assertTrue(message, composeRule.onAllNodesWithText(text(R.string.canvas_paste)).fetchSemanticsNodes().isEmpty())
    }

    private fun text(resourceId: Int): String = composeRule.activity.getString(resourceId)

    private fun tapAtCenter(centerInRoot: androidx.compose.ui.geometry.Offset) {
        val point = screenPoint(centerInRoot)
        assertTrue(UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).click(point.first, point.second))
    }

    private fun longPressAtCenter(centerInRoot: androidx.compose.ui.geometry.Offset) {
        val point = screenPoint(centerInRoot)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val downTime = SystemClock.uptimeMillis()
        injectFingerEvent(
            instrumentation = instrumentation,
            downTime = downTime,
            eventTime = downTime,
            action = android.view.MotionEvent.ACTION_DOWN,
            point = point,
        )
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 250L)
        injectFingerEvent(
            instrumentation = instrumentation,
            downTime = downTime,
            eventTime = SystemClock.uptimeMillis(),
            action = android.view.MotionEvent.ACTION_UP,
            point = point,
        )
        composeRule.waitForIdle()
    }

    private fun rotateSelectedImageWithStylus() {
        val start = selectionHandleScreenPoint(SelectionHandle.ROTATE)
        val center = selectionHandleScreenPoint(SelectionHandle.MOVE)
        val radius = (center.y - start.y).coerceAtLeast(48f)
        val diagonal = radius / kotlin.math.sqrt(2f)
        injectInputPath(
            start = start,
            end = androidx.compose.ui.geometry.Offset(center.x + diagonal, center.y + diagonal),
            toolType = android.view.MotionEvent.TOOL_TYPE_STYLUS,
            source = android.view.InputDevice.SOURCE_STYLUS,
        )
    }

    private fun rotateSelectedImageUsingExpandedTarget() {
        val center = selectionHandleScreenPoint(SelectionHandle.MOVE)
        val handle = selectionHandleScreenPoint(SelectionHandle.ROTATE)
        val dx = handle.x - center.x
        val dy = handle.y - center.y
        val length = kotlin.math.hypot(dx, dy)
        val start = androidx.compose.ui.geometry.Offset(
            handle.x + dx / length * 20f,
            handle.y + dy / length * 20f,
        )
        val radians = Math.toRadians(20.0)
        val rotatedX = (start.x - center.x) * kotlin.math.cos(radians) -
            (start.y - center.y) * kotlin.math.sin(radians)
        val rotatedY = (start.x - center.x) * kotlin.math.sin(radians) +
            (start.y - center.y) * kotlin.math.cos(radians)
        injectInputPath(
            start = start,
            end = androidx.compose.ui.geometry.Offset(
                center.x + rotatedX.toFloat(),
                center.y + rotatedY.toFloat(),
            ),
            toolType = android.view.MotionEvent.TOOL_TYPE_STYLUS,
            source = android.view.InputDevice.SOURCE_STYLUS,
        )
    }

    private fun resizeSelectedImageAlongRotatedWidthAxis() {
        val center = selectionHandleScreenPoint(SelectionHandle.MOVE)
        val handle = selectionHandleScreenPoint(SelectionHandle.RIGHT_CENTER)
        val dx = handle.x - center.x
        val dy = handle.y - center.y
        val length = kotlin.math.hypot(dx, dy)
        val start = androidx.compose.ui.geometry.Offset(
            handle.x + dx / length * 20f,
            handle.y + dy / length * 20f,
        )
        injectInputPath(
            start = start,
            end = androidx.compose.ui.geometry.Offset(
                center.x + dx * 1.6f,
                center.y + dy * 1.6f,
            ),
            toolType = android.view.MotionEvent.TOOL_TYPE_STYLUS,
            source = android.view.InputDevice.SOURCE_STYLUS,
        )
    }

    private fun assertSelectionFrameFollowsDiagonalRotation() {
        val center = selectionHandleScreenPoint(SelectionHandle.MOVE)
        val topCenter = selectionHandleScreenPoint(SelectionHandle.TOP_CENTER)
        val dx = kotlin.math.abs(topCenter.x - center.x)
        val dy = kotlin.math.abs(topCenter.y - center.y)
        assertTrue(
            "selection frame returned to screen axes: center=$center topCenter=$topCenter",
            dx > 10f && dy > 10f,
        )
    }

    private fun assertSelectionMenuAvoidsAllHandles() {
        composeRule.waitForIdle()
        val menuInRoot = composeRule.onNodeWithTag("selection-action-menu").fetchSemanticsNode().boundsInRoot
        val decorLocation = IntArray(2)
        composeRule.activity.window.decorView.getLocationOnScreen(decorLocation)
        val menuOnScreen = androidx.compose.ui.geometry.Rect(
            menuInRoot.left + decorLocation[0],
            menuInRoot.top + decorLocation[1],
            menuInRoot.right + decorLocation[0],
            menuInRoot.bottom + decorLocation[1],
        )
        SelectionHandle.entries.filter { it != SelectionHandle.NONE }.forEach { handle ->
            val point = selectionHandleScreenPoint(handle)
            assertTrue("selection menu covers $handle at $point: $menuOnScreen", !menuOnScreen.contains(point))
        }
    }

    private fun moveSelectedImageAfterRotation() {
        val center = selectionHandleScreenPoint(SelectionHandle.MOVE)
        injectInputPath(
            start = center,
            end = androidx.compose.ui.geometry.Offset(center.x + 80f, center.y + 60f),
            toolType = android.view.MotionEvent.TOOL_TYPE_STYLUS,
            source = android.view.InputDevice.SOURCE_STYLUS,
        )
    }

    private fun selectionHandleScreenPoint(handle: SelectionHandle): androidx.compose.ui.geometry.Offset {
        var result: androidx.compose.ui.geometry.Offset? = null
        composeRule.runOnUiThread {
            val view = findSelectionOverlayView(composeRule.activity.window.decorView)
                ?: error("SelectionOverlayView is absent")
            val localPoint = view.selectionHandleScreenPoint(handle)
                ?: error("Selection handle $handle is absent")
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            result = androidx.compose.ui.geometry.Offset(
                location[0] + localPoint.x,
                location[1] + localPoint.y,
            )
        }
        return requireNotNull(result)
    }

    private fun injectInputPath(
        start: androidx.compose.ui.geometry.Offset,
        end: androidx.compose.ui.geometry.Offset,
        toolType: Int,
        source: Int,
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val downTime = SystemClock.uptimeMillis()
        for (step in 0..8) {
            val fraction = step / 8f
            val action = when (step) {
                0 -> android.view.MotionEvent.ACTION_DOWN
                8 -> android.view.MotionEvent.ACTION_UP
                else -> android.view.MotionEvent.ACTION_MOVE
            }
            injectFingerEvent(
                instrumentation = instrumentation,
                downTime = downTime,
                eventTime = downTime + step * 16L,
                action = action,
                point = (
                    start.x + (end.x - start.x) * fraction
                    ).toInt() to (
                    start.y + (end.y - start.y) * fraction
                    ).toInt(),
                toolType = toolType,
                source = source,
            )
        }
        composeRule.waitForIdle()
    }

    private fun injectFingerEvent(
        instrumentation: android.app.Instrumentation,
        downTime: Long,
        eventTime: Long,
        action: Int,
        point: Pair<Int, Int>,
        toolType: Int = android.view.MotionEvent.TOOL_TYPE_FINGER,
        source: Int = android.view.InputDevice.SOURCE_TOUCHSCREEN,
    ) {
        val properties = android.view.MotionEvent.PointerProperties().apply {
            id = 0
            this.toolType = toolType
        }
        val coordinates = android.view.MotionEvent.PointerCoords().apply {
            x = point.first.toFloat()
            y = point.second.toFloat()
            pressure = if (action == android.view.MotionEvent.ACTION_UP) 0f else 0.7f
            size = 0.1f
        }
        val event = android.view.MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            1,
            arrayOf(properties),
            arrayOf(coordinates),
            0,
            0,
            1f,
            1f,
            0,
            0,
            source,
            0,
        )
        try {
            assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }

    private fun screenPoint(centerInRoot: androidx.compose.ui.geometry.Offset): Pair<Int, Int> {
        val location = IntArray(2)
        composeRule.activity.window.decorView.getLocationOnScreen(location)
        return (location[0] + centerInRoot.x.toInt()) to (location[1] + centerInRoot.y.toInt())
    }

    private fun findSelectionOverlayView(root: View): SelectionOverlayView? {
        if (root is SelectionOverlayView) return root
        if (root !is ViewGroup) return null
        for (index in 0 until root.childCount) {
            findSelectionOverlayView(root.getChildAt(index))?.let { return it }
        }
        return null
    }
}
