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
            composeRule.onAllNodesWithTag("note-card:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("note-card:$noteId").performClick()
        composeRule.waitUntil(timeoutMillis = 30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText("正在加载笔记...").fetchSemanticsNodes().isEmpty()
        }

        installTestImageInClipboard(fixture.context)
        composeRule.onNodeWithContentDescription("Lasso").performClick()
        val surface = composeRule.onAllNodesWithTag("canvas-surface")[0]

        assertNoPasteAction("selecting lasso must not open paste")
        tapAtCenter(surface.fetchSemanticsNode().boundsInRoot.center)
        composeRule.waitForIdle()
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 250L)
        composeRule.waitForIdle()
        assertNoPasteAction("finger tap in lasso must not open paste")

        longPressAtCenter(surface.fetchSemanticsNode().boundsInRoot.center)
        composeRule.onNodeWithText("粘贴").assertIsDisplayed().performClick()
        waitForImageCount(fixture, noteId, 1)
        assertSelectionMenuDisplayed()

        composeRule.onNodeWithText("复制").performClick()
        waitForReadableClipboardImage(fixture.context)
        assertEquals(1, fixture.imageObjects(noteId).size)
        assertSelectionMenuDisplayed()

        composeRule.onNodeWithText("粘贴").performClick()
        waitForImageCount(fixture, noteId, 2)
        assertSelectionMenuDisplayed()

        composeRule.onNodeWithText("剪切").performClick()
        waitForImageCount(fixture, noteId, 1)
        assertTrue(composeRule.onAllNodesWithText("剪切").fetchSemanticsNodes().isEmpty())
        waitForReadableClipboardImage(fixture.context)

        longPressAtCenter(surface.fetchSemanticsNode().boundsInRoot.center)
        composeRule.onNodeWithText("粘贴").performClick()
        waitForImageCount(fixture, noteId, 2)
        assertSelectionMenuDisplayed()

        composeRule.onNodeWithContentDescription("Undo").performClick()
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
        listOf("剪切", "复制", "粘贴", "删除").forEach { label ->
            composeRule.onNodeWithText(label).assertIsDisplayed()
        }
    }

    private fun assertNoPasteAction(message: String) {
        assertTrue(message, composeRule.onAllNodesWithText("粘贴").fetchSemanticsNodes().isEmpty())
    }

    private fun tapAtCenter(centerInRoot: androidx.compose.ui.geometry.Offset) {
        val point = screenPoint(centerInRoot)
        assertTrue(UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).click(point.first, point.second))
    }

    private fun longPressAtCenter(centerInRoot: androidx.compose.ui.geometry.Offset) {
        val point = screenPoint(centerInRoot)
        assertTrue(
            UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
                .swipe(point.first, point.second, point.first, point.second, 150),
        )
    }

    private fun screenPoint(centerInRoot: androidx.compose.ui.geometry.Offset): Pair<Int, Int> {
        val location = IntArray(2)
        composeRule.activity.window.decorView.getLocationOnScreen(location)
        return (location[0] + centerInRoot.x.toInt()) to (location[1] + centerInRoot.y.toInt())
    }
}
