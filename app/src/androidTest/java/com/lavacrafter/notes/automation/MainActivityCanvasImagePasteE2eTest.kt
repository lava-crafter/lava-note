package com.lavacrafter.notes.automation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.ViewConfiguration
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

    private fun injectFingerEvent(
        instrumentation: android.app.Instrumentation,
        downTime: Long,
        eventTime: Long,
        action: Int,
        point: Pair<Int, Int>,
    ) {
        val properties = android.view.MotionEvent.PointerProperties().apply {
            id = 0
            toolType = android.view.MotionEvent.TOOL_TYPE_FINGER
        }
        val coordinates = android.view.MotionEvent.PointerCoords().apply {
            x = point.first.toFloat()
            y = point.second.toFloat()
            pressure = if (action == android.view.MotionEvent.ACTION_UP) 0f else 1f
            size = 1f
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
            android.view.InputDevice.SOURCE_TOUCHSCREEN,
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
}
