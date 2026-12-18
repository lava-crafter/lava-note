// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.view.ViewConfiguration
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.FileProvider
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.lifecycle.ViewModelProvider
import com.lavacrafter.notes.LavaNoteApplication
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.workspace.PaneId
import com.lavacrafter.notes.workspace.SplitDirection
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SelectionHandle
import com.lavacrafter.notes.SelectionOverlayView
import com.lavacrafter.notes.canvas.clipboard.CanvasClipboardTestHooks
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.Before
import org.junit.After
import com.lavacrafter.notes.data.AppPreferences
import com.lavacrafter.notes.data.ThemeMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

@LargeTest
class MainActivityCanvasImagePasteE2eTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()
    private var originalThemeMode: ThemeMode? = null

    @Before fun applyRequestedTheme() = runBlocking {
        com.lavacrafter.notes.prepareUiPhase2Orientation()
        composeRule.waitForIdle()
        com.lavacrafter.notes.assertUiPhase2Orientation()
        val arguments = InstrumentationRegistry.getArguments()
        arguments.getString("cropFontScale")?.toFloat()?.let { expected ->
            assertEquals("Test font scale", expected, InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.fontScale, 0.01f)
        }
        val theme = arguments.getString("cropTheme") ?: return@runBlocking
        val preferences = AppPreferences(InstrumentationRegistry.getInstrumentation().targetContext)
        originalThemeMode = preferences.themeMode.first()
        preferences.setThemeMode(if (theme == "dark") ThemeMode.DARK else ThemeMode.LIGHT)
        composeRule.waitForIdle()
    }

    @After fun restoreTheme() {
        runBlocking {
            originalThemeMode?.let { AppPreferences(InstrumentationRegistry.getInstrumentation().targetContext).setThemeMode(it) }
        }
    }

    @After fun verifyRequestedOrientation() {
        com.lavacrafter.notes.assertUiPhase2Orientation()
    }

    @Test
    fun rotatedImageCropIsDraftUntilDoneSupportsUndoRedoExpansionAndBackCancellation() {
        val fixture = DeviceTestFixture()
        val testId = "CANVAS-IMAGE-CROP-E2E-01"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Crop image automation note")
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }
        installTestImageInClipboard(fixture.context)
        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_lasso)).performClick()
        longPressAtCenter(composeRule.onAllNodesWithTag("canvas-surface")[0].fetchSemanticsNode().boundsInRoot.center)
        composeRule.waitUntil(5_000L) { composeRule.onAllNodesWithText(text(R.string.canvas_paste)).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText(text(R.string.canvas_paste)).performClick()
        waitForImageCount(fixture, noteId, 1)
        rotateSelectedImageWithStylus()
        val original = fixture.imageObjects(noteId).single()
        composeRule.onNodeWithTag("image-crop").performClick()
        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_undo)).assertIsNotEnabled()
        val left = selectionHandleScreenPoint(SelectionHandle.LEFT_CENTER)
        val right = selectionHandleScreenPoint(SelectionHandle.RIGHT_CENTER)
        injectInputPath(left, left + (right - left) * 0.25f, android.view.MotionEvent.TOOL_TYPE_STYLUS, android.view.InputDevice.SOURCE_STYLUS)
        captureCrop("preview")
        assertEquals("preview must not persist", original, fixture.imageObjects(noteId).single())
        composeRule.onNodeWithTag("image-crop-done").performClick()
        composeRule.waitUntil(15_000L) { fixture.imageObjects(noteId).single().crop.left > 0.1f }
        val cropped = fixture.imageObjects(noteId).single()
        captureCrop("committed")
        assertEquals(original.rotationDegrees, cropped.rotationDegrees, 0.01f)
        assertEquals(original.height, cropped.height, 0.01f)
        assertEquals(original.width * 0.75f, cropped.width, original.width * 0.04f)
        val selectedCenter = selectionHandleScreenPoint(SelectionHandle.MOVE)
        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_undo)).performClick()
        composeRule.waitUntil(15_000L) { fixture.imageObjects(noteId).single() == original }
        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_redo)).performClick()
        composeRule.waitUntil(15_000L) { fixture.imageObjects(noteId).single() == cropped }
        injectInputPath(selectedCenter, selectedCenter, android.view.MotionEvent.TOOL_TYPE_STYLUS, android.view.InputDevice.SOURCE_STYLUS)
        composeRule.onNodeWithTag("image-crop").performClick()
        val cropLeft = selectionHandleScreenPoint(SelectionHandle.LEFT_CENTER)
        val cropRight = selectionHandleScreenPoint(SelectionHandle.RIGHT_CENTER)
        injectInputPath(cropLeft, cropLeft - (cropRight - cropLeft), android.view.MotionEvent.TOOL_TYPE_STYLUS, android.view.InputDevice.SOURCE_STYLUS)
        composeRule.onNodeWithTag("image-crop-done").performClick()
        composeRule.waitUntil(15_000L) { fixture.imageObjects(noteId).single().crop.left == 0f }
        val restored = fixture.imageObjects(noteId).single()
        assertEquals(original.width, restored.width, 0.02f)
        composeRule.onNodeWithTag("image-crop").performClick()
        val top = selectionHandleScreenPoint(SelectionHandle.TOP_CENTER)
        val bottom = selectionHandleScreenPoint(SelectionHandle.BOTTOM_CENTER)
        SystemClock.sleep(500L)
        injectInputPath(top, top + (bottom - top) * 0.2f, android.view.MotionEvent.TOOL_TYPE_FINGER, android.view.InputDevice.SOURCE_TOUCHSCREEN)
        assertTrue("finger must move the crop edge", (selectionHandleScreenPoint(SelectionHandle.TOP_CENTER) - top).getDistance() > (bottom - top).getDistance() * 0.1f)
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("image-crop").assertIsDisplayed()
        assertEquals(restored, fixture.imageObjects(noteId).single())
        fixture.writeStateSnapshot(TestRun.runId, testId, "canvas-image-crop-e2e")
    }

    @Test
    fun cropCornersMoveWindowAndTwoFingerNavigationKeepDraftAndCancellationSafe() {
        val fixture = DeviceTestFixture()
        val testId = "CANVAS-IMAGE-CROP-GESTURES-02"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Crop gesture automation note")
        composeRule.waitUntil(15_000L) { composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }
        installTestImageInClipboard(fixture.context, width = 400, height = 240)
        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_lasso)).performClick()
        longPressAtCenter(composeRule.onAllNodesWithTag("canvas-surface")[0].fetchSemanticsNode().boundsInRoot.center)
        composeRule.waitUntil(5_000L) { composeRule.onAllNodesWithText(text(R.string.canvas_paste)).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText(text(R.string.canvas_paste)).performClick()
        waitForImageCount(fixture, noteId, 1)
        val original = fixture.imageObjects(noteId).single()
        composeRule.onNodeWithTag("image-crop").performClick()
        val fullX = selectionHandleScreenPoint(SelectionHandle.RIGHT_CENTER) - selectionHandleScreenPoint(SelectionHandle.LEFT_CENTER)
        val fullY = selectionHandleScreenPoint(SelectionHandle.BOTTOM_CENTER) - selectionHandleScreenPoint(SelectionHandle.TOP_CENTER)
        val topLeft = selectionHandleScreenPoint(SelectionHandle.TOP_LEFT)
        injectInputPath(topLeft, topLeft + fullX * 0.2f + fullY * 0.15f, android.view.MotionEvent.TOOL_TYPE_STYLUS, android.view.InputDevice.SOURCE_STYLUS)
        val bottomRight = selectionHandleScreenPoint(SelectionHandle.BOTTOM_RIGHT)
        injectInputPath(bottomRight, bottomRight - fullX * 0.2f - fullY * 0.15f, android.view.MotionEvent.TOOL_TYPE_STYLUS, android.view.InputDevice.SOURCE_STYLUS)
        val beforeMove = selectionHandleScreenPoint(SelectionHandle.TOP_LEFT)
        val center = (beforeMove + selectionHandleScreenPoint(SelectionHandle.BOTTOM_RIGHT)) * 0.5f
        injectInputPath(center, center + fullX * 0.05f + fullY * 0.05f, android.view.MotionEvent.TOOL_TYPE_FINGER, android.view.InputDevice.SOURCE_TOUCHSCREEN)
        val afterMove = selectionHandleScreenPoint(SelectionHandle.TOP_LEFT)
        assertTrue("frame interior must translate the crop window", afterMove.x > beforeMove.x + fullX.getDistance() * 0.025f)
        val widthBeforeZoom = (selectionHandleScreenPoint(SelectionHandle.RIGHT_CENTER) - selectionHandleScreenPoint(SelectionHandle.LEFT_CENTER)).getDistance()
        injectTwoFingerZoom((afterMove + selectionHandleScreenPoint(SelectionHandle.BOTTOM_RIGHT)) * 0.5f)
        composeRule.onNodeWithTag("image-crop-done").assertIsDisplayed()
        val widthAfterZoom = (selectionHandleScreenPoint(SelectionHandle.RIGHT_CENTER) - selectionHandleScreenPoint(SelectionHandle.LEFT_CENTER)).getDistance()
        assertTrue("two fingers must zoom the viewport while retaining the crop draft", widthAfterZoom > widthBeforeZoom * 1.02f)
        assertEquals(original, fixture.imageObjects(noteId).single())
        captureCrop("gestures-preview")
        composeRule.onNodeWithTag("image-crop-done").performClick()
        composeRule.waitUntil(15_000L) { fixture.imageObjects(noteId).single().crop.width < 0.8f }
        val committed = fixture.imageObjects(noteId).single()
        assertEquals(original.width * 0.6f, committed.width, 2f)
        assertEquals(original.height * 0.7f, committed.height, 2f)
        assertEquals(0.25f, committed.crop.left, 0.015f)
        assertEquals(0.2f, committed.crop.top, 0.015f)
        composeRule.onNodeWithTag("image-crop").performClick()
        val top = selectionHandleScreenPoint(SelectionHandle.TOP_CENTER)
        injectInputPath(top, top + fullY * 0.1f, android.view.MotionEvent.TOOL_TYPE_FINGER, android.view.InputDevice.SOURCE_TOUCHSCREEN)
        composeRule.onNodeWithTag("image-crop-cancel").performClick()
        assertEquals(committed, fixture.imageObjects(noteId).single())
        composeRule.onNodeWithTag("image-crop").performClick()
        composeRule.onNodeWithTag("canvas-action-pen").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithTag("image-crop-done").fetchSemanticsNodes().isEmpty())
        assertEquals(committed, fixture.imageObjects(noteId).single())
        composeRule.activityRule.scenario.recreate()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(committed, fixture.imageObjects(noteId).single())
        captureCrop("reopened")
    }

    /**
     * Cutting the only image keeps its asset until the note unloads; the paste still works
     * from the clipboard copy, and leaving the note (workspace prune, the UI unload path) collects
     * both assets and clears the pending marker.
     */
    @Test
    fun cuttingOnlyCroppedImageCanPasteAndUnloadCollectsAssets() {
        val fixture = DeviceTestFixture()
        val testId = "CANVAS-IMAGE-CUT-GC"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Cut image after GC")
        composeRule.waitUntil(15_000L) { composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }
        installTestImageInClipboard(fixture.context, width = 400, height = 240)
        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_lasso)).performClick()
        val center = composeRule.onAllNodesWithTag("canvas-surface")[0].fetchSemanticsNode().boundsInRoot.center
        longPressAtCenter(center)
        composeRule.onNodeWithText(text(R.string.canvas_paste)).performClick()
        waitForImageCount(fixture, noteId, 1)
        composeRule.onNodeWithTag("image-crop").performClick()
        val left = selectionHandleScreenPoint(SelectionHandle.LEFT_CENTER)
        val right = selectionHandleScreenPoint(SelectionHandle.RIGHT_CENTER)
        injectInputPath(left, left + (right - left) * 0.25f, android.view.MotionEvent.TOOL_TYPE_STYLUS, android.view.InputDevice.SOURCE_STYLUS)
        composeRule.onNodeWithTag("image-crop-done").performClick()
        composeRule.waitUntil(15_000L) { fixture.imageObjects(noteId).single().crop.left > 0.1f }
        val before = fixture.imageObjects(noteId).single()
        val originalAsset = File(fixture.fileStore.noteDir(noteId), before.sourcePath)
        assertTrue(originalAsset.isFile)
        val originalBytes = originalAsset.readBytes()
        val originalsDirectory = File(fixture.context.noBackupFilesDir, "canvas_clipboard")
        val previousCopies = originalsDirectory.listFiles().orEmpty().toSet()
        val gcPending = fixture.fileStore.assetGcPendingFile(noteId)
        composeRule.onNodeWithText(text(R.string.canvas_cut)).performClick()
        composeRule.waitUntil(15_000L) { fixture.imageObjects(noteId).isEmpty() }
        // The open document's undo history can still restore the image, so nothing is collected yet.
        assertTrue("cut must defer the asset GC while the note is open", originalAsset.isFile)
        assertTrue("cut must mark the note for asset GC", gcPending.isFile)
        val clipboardOriginal = originalsDirectory.listFiles().orEmpty().single { it !in previousCopies }
        longPressAtCenter(center)
        composeRule.onNodeWithText(text(R.string.canvas_paste)).performClick()
        waitForImageCount(fixture, noteId, 1)
        val pasted = fixture.imageObjects(noteId).single()
        val pastedAsset = File(fixture.fileStore.noteDir(noteId), pasted.sourcePath)
        assertTrue("paste must import a live document asset", pastedAsset.isFile)
        org.junit.Assert.assertArrayEquals(originalBytes, pastedAsset.readBytes())
        assertEquals(before.crop, pasted.crop)
        assertEquals(before.width, pasted.width, 0.01f)
        assertEquals(before.height, pasted.height, 0.01f)
        assertEquals(before.rotationDegrees, pasted.rotationDegrees, 0.01f)
        composeRule.onNodeWithText(text(R.string.canvas_delete)).performClick()
        composeRule.waitUntil(15_000L) { !clipboardOriginal.exists() && fixture.imageObjects(noteId).isEmpty() }
        assertTrue("assets must stay until the note unloads", originalAsset.isFile && pastedAsset.isFile)
        leaveToHome()
        composeRule.waitUntil(30_000L) { !originalAsset.exists() && !pastedAsset.exists() && !gcPending.exists() }
    }

    /**
     * Leaving right after an undo restored a deleted image. The
     * unload must not collect the asset before the undo's queued save names it again.
     */
    @Test
    fun leavingRightAfterUndoingADeleteKeepsTheRestoredImageAsset() {
        val fixture = DeviceTestFixture()
        val testId = "CANVAS-IMAGE-UNDO-UNLOAD-GC"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Undo delete then leave")
        composeRule.waitUntil(15_000L) { composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }
        installTestImageInClipboard(fixture.context, width = 400, height = 240)
        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_lasso)).performClick()
        longPressAtCenter(composeRule.onAllNodesWithTag("canvas-surface")[0].fetchSemanticsNode().boundsInRoot.center)
        composeRule.onNodeWithText(text(R.string.canvas_paste)).performClick()
        waitForImageCount(fixture, noteId, 1)
        val image = fixture.imageObjects(noteId).single()
        val asset = File(fixture.fileStore.noteDir(noteId), image.sourcePath)
        val gcPending = fixture.fileStore.assetGcPendingFile(noteId)
        assertTrue(asset.isFile)

        composeRule.onNodeWithText(text(R.string.canvas_delete)).performClick()
        composeRule.waitUntil(15_000L) { fixture.imageObjects(noteId).isEmpty() && gcPending.isFile }
        // Undo, then leave at once: the restoring save is still queued when the workspace prunes the note.
        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_undo)).performClick()
        leaveToHome()

        composeRule.waitUntil(30_000L) { !gcPending.exists() }
        assertEquals("the undo's save must reach storage", listOf(image.id), fixture.imageObjects(noteId).map { it.id })
        assertEquals(image.sourcePath, fixture.imageObjects(noteId).single().sourcePath)
        assertTrue("the GC must keep the asset the restored image names", asset.isFile)
    }

    /** Back out of the canvas until Home shows; the workspace prune then unloads the document. */
    private fun leaveToHome() {
        repeat(4) {
            if (composeRule.onAllNodesWithTag("home-root").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("workspace-root").fetchSemanticsNodes().isEmpty()
            ) return
            composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
            composeRule.waitForIdle()
        }
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("home-root").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("workspace-root").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun cropDraftSurvivesTwoFingerPanAcrossVisiblePageBoundary() {
        val fixture = DeviceTestFixture()
        val testId = "CROP-CROSS-PAGE-PAN"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedMultiPageNote(TestRun.runId, testId, "Crop crossing page boundary", 2)
        composeRule.waitUntil(15_000L) { composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }
        installTestImageInClipboard(fixture.context, width = 320, height = 200)
        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_lasso)).performClick()
        val center = composeRule.onAllNodesWithTag("canvas-surface")[0].fetchSemanticsNode().boundsInRoot.center
        longPressAtCenter(center)
        composeRule.onNodeWithText(text(R.string.canvas_paste)).performClick()
        waitForImageCount(fixture, noteId, 1)
        val before = fixture.imageObjects(noteId).single()
        composeRule.onNodeWithTag("image-crop").performClick()
        val left = selectionHandleScreenPoint(SelectionHandle.LEFT_CENTER)
        val right = selectionHandleScreenPoint(SelectionHandle.RIGHT_CENTER)
        injectInputPath(left, left + (right - left) * 0.25f, android.view.MotionEvent.TOOL_TYPE_STYLUS, android.view.InputDevice.SOURCE_STYLUS)
        SystemClock.sleep(600)
        injectTwoFingerZoom(center, panY = -2200f, zoomFactor = 0f, steps = 24, onMoved = {
            composeRule.onNodeWithText("2/2").assertIsDisplayed()
        })
        assertEquals("navigation must not save the crop draft", before, fixture.imageObjects(noteId).single())
        injectTwoFingerZoom(center)
        composeRule.onNodeWithTag("image-crop-done").assertIsDisplayed().performClick()
        composeRule.waitUntil(15_000L) { fixture.imageObjects(noteId).single().crop.left > 0.1f }
        val after = fixture.imageObjects(noteId).single()
        assertEquals(before.pageId, after.pageId)
        assertEquals(before.pageIndex, after.pageIndex)
        assertEquals(before.height, after.height, 0.01f)
    }

    @Test
    fun slowMoveResizeAndClipboardWithStylus() = verifySlowMoveResizeAndClipboard(cropFirst = false, finger = false)

    @Test
    fun fingerDoesNotDeformSelectedImage() = verifySlowMoveResizeAndClipboard(cropFirst = false, finger = true)

    @Test
    fun croppedImageSlowMoveResizeAndClipboardWithStylus() = verifySlowMoveResizeAndClipboard(cropFirst = true, finger = false)

    @Test
    fun fingerDoesNotDeformCroppedImage() = verifySlowMoveResizeAndClipboard(cropFirst = true, finger = true)

    @Test
    fun rotatedImageSlowMoveResizeAndClipboard() = verifySlowMoveResizeAndClipboard(cropFirst = false, finger = false, rotated = true)

    @Test
    fun croppedRotatedImageSlowMoveResizeAndClipboard() = verifySlowMoveResizeAndClipboard(cropFirst = true, finger = false, rotated = true)

    private fun verifySlowMoveResizeAndClipboard(cropFirst: Boolean, finger: Boolean, rotated: Boolean = false) {
        val fixture = DeviceTestFixture()
        val testId = "IMAGE-SLOW-TRANSFORM-$cropFirst-$finger-$rotated"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Slow image transform")
        composeRule.waitUntil(15_000L) { composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }
        installTestImageInClipboard(fixture.context, width = 320, height = 200)
        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_lasso)).performClick()
        longPressAtCenter(composeRule.onAllNodesWithTag("canvas-surface")[0].fetchSemanticsNode().boundsInRoot.center)
        composeRule.onNodeWithText(text(R.string.canvas_paste)).performClick()
        waitForImageCount(fixture, noteId, 1)
        if (cropFirst) {
            composeRule.onNodeWithTag("image-crop").performClick()
            val left = selectionHandleScreenPoint(SelectionHandle.LEFT_CENTER)
            val right = selectionHandleScreenPoint(SelectionHandle.RIGHT_CENTER)
            injectInputPath(left, left + (right - left) * 0.25f,
                android.view.MotionEvent.TOOL_TYPE_STYLUS, android.view.InputDevice.SOURCE_STYLUS)
            composeRule.onNodeWithTag("image-crop-done").performClick()
            composeRule.waitUntil(15_000L) { fixture.imageObjects(noteId).single().crop.left > 0.1f }
        }
        if (rotated) {
            rotateSelectedImageWithStylus()
            composeRule.waitUntil(15_000L) { kotlin.math.abs(fixture.imageObjects(noteId).single().rotationDegrees) > 100f }
        }
        val before = fixture.imageObjects(noteId).single()
        val originalBytes = File(fixture.fileStore.noteDir(noteId), before.sourcePath).readBytes()
        val displayScale = (selectionHandleScreenPoint(SelectionHandle.RIGHT_CENTER) -
            selectionHandleScreenPoint(SelectionHandle.LEFT_CENTER)).getDistance() / before.width
        val center = selectionHandleScreenPoint(SelectionHandle.MOVE)
        val delta = androidx.compose.ui.geometry.Offset(72f, 54f)
        injectSlowTransform(center, center + delta, finger)
        if (finger) {
            assertEquals("ordinary lasso fingers navigate and must not deform the image", before, fixture.imageObjects(noteId).single())
            return
        }
        composeRule.waitUntil(15_000L) { fixture.imageObjects(noteId).single() != before }
        val moved = fixture.imageObjects(noteId).single()
        assertEquals("move width", before.width, moved.width, 0.1f)
        assertEquals("move height", before.height, moved.height, 0.1f)
        assertEquals("move x", before.xOnPage + delta.x / displayScale, moved.xOnPage, 2f)
        assertEquals("move y", before.yOnPage + delta.y / displayScale, moved.yOnPage, 2f)
        val topLeft = selectionHandleScreenPoint(SelectionHandle.TOP_LEFT)
        val bottomRight = selectionHandleScreenPoint(SelectionHandle.BOTTOM_RIGHT)
        injectSlowTransform(bottomRight, bottomRight + (bottomRight - topLeft) * 0.2f, finger)
        composeRule.waitUntil(15_000L) { fixture.imageObjects(noteId).single() != moved }
        val resized = fixture.imageObjects(noteId).single()
        captureCrop("slow-transform-$cropFirst-$finger-$rotated")
        assertEquals("corner resize width", moved.width * 1.2f, resized.width, 2f)
        assertEquals("corner resize height", moved.height * 1.2f, resized.height, 2f)
        assertEquals("resize aspect ratio", moved.width / moved.height, resized.width / resized.height, 0.01f)
        val centerDelta = (bottomRight - topLeft) * 0.1f
        assertEquals("opposite anchor x", moved.xOnPage + centerDelta.x / displayScale - moved.width * 0.1f, resized.xOnPage, 2f)
        assertEquals("opposite anchor y", moved.yOnPage + centerDelta.y / displayScale - moved.height * 0.1f, resized.yOnPage, 2f)
        assertEquals(before.rotationDegrees, resized.rotationDegrees, 0.01f)
        assertEquals(before.crop, resized.crop)
        val reselectCenter = selectionHandleScreenPoint(SelectionHandle.MOVE)
        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_undo)).performClick()
        composeRule.waitUntil(15_000L) { fixture.imageObjects(noteId).single() == moved }
        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_redo)).performClick()
        composeRule.waitUntil(15_000L) { fixture.imageObjects(noteId).single() == resized }
        injectInputPath(reselectCenter, reselectCenter,
            android.view.MotionEvent.TOOL_TYPE_STYLUS, android.view.InputDevice.SOURCE_STYLUS)
        verifyAllResizeHandles(fixture, noteId, resized)
        val clipBeforeCopy = currentClipboardUri(fixture.context)
        composeRule.onNodeWithText(text(R.string.canvas_copy)).performClick()
        waitForAppImageCopy(fixture.context, clipBeforeCopy)
        composeRule.onNodeWithText(text(R.string.canvas_paste)).performClick()
        waitForImageCount(fixture, noteId, 2)
        val pasted = fixture.imageObjects(noteId).single { it.id != resized.id }
        assertEquals(resized.crop, pasted.crop)
        assertEquals(resized.width, pasted.width, 0.1f)
        assertEquals(resized.height, pasted.height, 0.1f)
        assertEquals(resized.rotationDegrees, pasted.rotationDegrees, 0.01f)
        org.junit.Assert.assertArrayEquals(originalBytes, File(fixture.fileStore.noteDir(noteId), pasted.sourcePath).readBytes())
    }

    private fun verifyAllResizeHandles(fixture: DeviceTestFixture, noteId: Long, before: com.lavacrafter.notes.data.ImageObjectData) {
        val pairs = listOf(
            SelectionHandle.TOP_LEFT to SelectionHandle.BOTTOM_RIGHT,
            SelectionHandle.TOP_RIGHT to SelectionHandle.BOTTOM_LEFT,
            SelectionHandle.BOTTOM_RIGHT to SelectionHandle.TOP_LEFT,
            SelectionHandle.BOTTOM_LEFT to SelectionHandle.TOP_RIGHT,
            SelectionHandle.TOP_CENTER to SelectionHandle.BOTTOM_CENTER,
            SelectionHandle.BOTTOM_CENTER to SelectionHandle.TOP_CENTER,
            SelectionHandle.LEFT_CENTER to SelectionHandle.RIGHT_CENTER,
            SelectionHandle.RIGHT_CENTER to SelectionHandle.LEFT_CENTER,
        )
        val center = selectionHandleScreenPoint(SelectionHandle.MOVE)
        for ((handle, opposite) in pairs) {
            val start = selectionHandleScreenPoint(handle)
            val anchor = selectionHandleScreenPoint(opposite)
            val sx = if (handle == SelectionHandle.TOP_CENTER || handle == SelectionHandle.BOTTOM_CENTER) 1f else 0.85f
            val sy = if (handle == SelectionHandle.LEFT_CENTER || handle == SelectionHandle.RIGHT_CENTER) 1f else 0.85f
            injectSlowTransform(start, anchor + (start - anchor) * 0.85f, finger = false)
            try { composeRule.waitUntil(15_000L) { fixture.imageObjects(noteId).single() != before } }
            catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
                throw AssertionError("$handle did not resize: start=$start opposite=$anchor", failure)
            }
            val after = fixture.imageObjects(noteId).single()
            assertEquals("$handle width", before.width * sx, after.width, 2f)
            assertEquals("$handle height", before.height * sy, after.height, 2f)
            assertEquals("$handle rotation", before.rotationDegrees, after.rotationDegrees, 0.01f)
            assertEquals("$handle crop", before.crop, after.crop)
            val actualAnchor = selectionHandleScreenPoint(opposite)
            assertTrue("$handle must keep its opposite anchor: $anchor -> $actualAnchor", (actualAnchor - anchor).getDistance() < 4f)
            composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_undo)).performClick()
            composeRule.waitUntil(15_000L) { fixture.imageObjects(noteId).single() == before }
            injectInputPath(center, center, android.view.MotionEvent.TOOL_TYPE_STYLUS, android.view.InputDevice.SOURCE_STYLUS)
        }
    }

    private fun injectSlowTransform(start: androidx.compose.ui.geometry.Offset, end: androidx.compose.ui.geometry.Offset, finger: Boolean) {
        if (finger) SystemClock.sleep(600)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val downTime = SystemClock.uptimeMillis()
        for (step in 0..21) {
            val fraction = minOf(step, 20) / 20f
            injectFingerEvent(instrumentation, downTime, SystemClock.uptimeMillis(),
                when (step) { 0 -> android.view.MotionEvent.ACTION_DOWN; 21 -> android.view.MotionEvent.ACTION_UP; else -> android.view.MotionEvent.ACTION_MOVE },
                (start.x + (end.x - start.x) * fraction).toInt() to (start.y + (end.y - start.y) * fraction).toInt(),
                toolType = if (finger) android.view.MotionEvent.TOOL_TYPE_FINGER else android.view.MotionEvent.TOOL_TYPE_STYLUS,
                source = if (finger) android.view.InputDevice.SOURCE_TOUCHSCREEN else android.view.InputDevice.SOURCE_STYLUS)
            composeRule.waitForIdle()
            SystemClock.sleep(16)
        }
    }

    /**
     * Tapping Paste right after Copy, before the copy has published, must paste the copied
     * image with its crop, not whatever the system clipboard held before the copy.
     */
    @Test
    fun pasteImmediatelyAfterCopyKeepsCrop() {
        val fixture = DeviceTestFixture()
        val testId = "IMAGE-PASTE-RIGHT-AFTER-COPY"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Paste right after copy")
        openNote(noteId)
        val cropped = pasteAndCropImage(fixture, noteId)
        val originalBytes = File(fixture.fileStore.noteDir(noteId), cropped.sourcePath).readBytes()
        CanvasClipboardTestHooks.snapshotDelayMillis = 500L
        try {
            composeRule.onNodeWithText(text(R.string.canvas_copy)).performClick()
            composeRule.onNodeWithText(text(R.string.canvas_paste)).performClick()
            waitForImageCount(fixture, noteId, 2)
        } finally {
            CanvasClipboardTestHooks.snapshotDelayMillis = 0L
        }
        val pasted = fixture.imageObjects(noteId).single { it.id != cropped.id }
        assertPastedCopyOf(cropped, originalBytes, pasted, File(fixture.fileStore.noteDir(noteId), pasted.sourcePath))
    }

    /**
     * Paste tapped twice while a Cut is still writing its snapshot. The
     * paste must not be dropped when the cut clears the selection, and it must run only once.
     */
    @Test
    fun pasteTappedTwiceDuringCutPastesOnceWithCrop() {
        val fixture = DeviceTestFixture()
        val testId = "IMAGE-PASTE-DURING-CUT"
        fixture.reset(TestRun.runId, testId)
        val noteId = fixture.seedNote(TestRun.runId, testId, "Paste during cut")
        openNote(noteId)
        val cropped = pasteAndCropImage(fixture, noteId)
        val originalBytes = File(fixture.fileStore.noteDir(noteId), cropped.sourcePath).readBytes()
        CanvasClipboardTestHooks.snapshotDelayMillis = 500L
        try {
            composeRule.onNodeWithText(text(R.string.canvas_cut)).performClick()
            composeRule.onNodeWithText(text(R.string.canvas_paste)).performClick()
            composeRule.onNodeWithText(text(R.string.canvas_paste)).performClick()
            composeRule.waitUntil(20_000L) {
                runCatching { fixture.imageObjects(noteId).let { it.size == 1 && it.single().id != cropped.id } }
                    .getOrDefault(false)
            }
        } finally {
            CanvasClipboardTestHooks.snapshotDelayMillis = 0L
        }
        // A second queued paste would land within this wait.
        SystemClock.sleep(2_000L)
        composeRule.waitForIdle()
        val images = fixture.imageObjects(noteId)
        assertEquals("paste must run once, got ${images.map { it.id }}", 1, images.size)
        val pasted = images.single()
        assertPastedCopyOf(cropped, originalBytes, pasted, File(fixture.fileStore.noteDir(noteId), pasted.sourcePath))
    }

    /** Our snapshot still pastes as the cropped app image in another note. */
    @Test
    fun croppedCopyPastesWithCropInAnotherNote() {
        val fixture = DeviceTestFixture()
        val testId = "IMAGE-PASTE-OTHER-NOTE"
        fixture.reset(TestRun.runId, testId)
        val sourceNote = fixture.seedNote(TestRun.runId, testId, "Copy from this note")
        val targetNote = fixture.seedNote(TestRun.runId, testId, "Paste into this note")
        openNote(sourceNote)
        val cropped = pasteAndCropImage(fixture, sourceNote)
        val originalBytes = File(fixture.fileStore.noteDir(sourceNote), cropped.sourcePath).readBytes()
        val clipBeforeCopy = currentClipboardUri(fixture.context)
        composeRule.onNodeWithText(text(R.string.canvas_copy)).performClick()
        waitForReadableClipboardImage(fixture.context, clipBeforeCopy)
        leaveToHome()

        openNote(targetNote)
        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_lasso)).performClick()
        longPressAtCenter(composeRule.onAllNodesWithTag("canvas-surface")[0].fetchSemanticsNode().boundsInRoot.center)
        composeRule.onNodeWithText(text(R.string.canvas_paste)).performClick()
        waitForImageCount(fixture, targetNote, 1)
        val pasted = fixture.imageObjects(targetNote).single()
        assertPastedCopyOf(cropped, originalBytes, pasted, File(fixture.fileStore.noteDir(targetNote), pasted.sourcePath))
    }

    /**
     * Panes share one clipboard writer. Pane B copied image Z, pane A then
     * copied cropped image X, and B deleting Z must not free X's original: A still pastes X as the
     * app image, with its crop and the original bytes.
     */
    @Test
    fun deleteInOtherPaneKeepsCopiedCropPastable() {
        val fixture = DeviceTestFixture()
        val testId = "IMAGE-PASTE-TWO-PANES"
        fixture.reset(TestRun.runId, testId)
        val noteB = fixture.seedNote(TestRun.runId, testId, "Other pane")
        val noteA = fixture.seedNote(TestRun.runId, testId, "Copying pane")
        openNote(noteB)
        val workspace = ViewModelProvider(
            composeRule.activity,
            (composeRule.activity.application as LavaNoteApplication).appContainer.viewModelFactory,
        )[WorkspaceViewModel::class.java]
        val paneB = workspace.state.value.focusedPaneId

        installTestImageInClipboard(fixture.context)
        ensureLasso()
        longPressAtCenter(paneSurfaceCenter(paneB))
        paneNode(paneB, hasText(text(R.string.canvas_paste))).performClick()
        waitForImageCount(fixture, noteB, 1)

        // Split first: re-hosting B's canvas would clear an app clipboard copied before it.
        var splitPane: PaneId? = null
        composeRule.runOnIdle { splitPane = runBlocking { workspace.splitPaneWithNote(paneB, SplitDirection.Right, noteA) } }
        val paneA = requireNotNull(splitPane) { "split failed" }
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodes(inPane(paneA, hasTestTag("canvas-surface"))).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }
        composeRule.runOnIdle { workspace.focusPane(paneA) }
        val cropped = pasteAndCropImage(fixture, noteA, paneA)
        val originalBytes = File(fixture.fileStore.noteDir(noteA), cropped.sourcePath).readBytes()

        // B copies its image Z, then A copies its cropped image X.
        var clip = currentClipboardUri(fixture.context)
        selectPaneImage(workspace, paneB, R.string.canvas_copy).performClick()
        waitForReadableClipboardImage(fixture.context, clip)
        clip = currentClipboardUri(fixture.context)
        selectPaneImage(workspace, paneA, R.string.canvas_copy).performClick()
        waitForReadableClipboardImage(fixture.context, clip)

        // B deletes Z, which clears B's app clipboard.
        selectPaneImage(workspace, paneB, R.string.canvas_delete).performClick()
        waitForImageCount(fixture, noteB, 0)
        SystemClock.sleep(500L)
        composeRule.waitForIdle()

        selectPaneImage(workspace, paneA, R.string.canvas_paste).performClick()
        waitForImageCount(fixture, noteA, 2)
        val pasted = fixture.imageObjects(noteA).single { it.id != cropped.id }
        assertPastedCopyOf(cropped, originalBytes, pasted, File(fixture.fileStore.noteDir(noteA), pasted.sourcePath))
    }

    /** Focuses [pane] and returns its selection-menu [action], selecting the pane's image if needed. */
    private fun selectPaneImage(workspace: WorkspaceViewModel, pane: PaneId, action: Int) =
        inPane(pane, hasText(text(action))).let { matcher ->
            composeRule.runOnIdle { workspace.focusPane(pane) }
            composeRule.waitForIdle()
            if (composeRule.onAllNodes(matcher).fetchSemanticsNodes().isEmpty()) {
                // A stylus down on an image in lasso mode selects it; the image sits at the surface centre.
                ensureLasso()
                val (x, y) = screenPoint(paneSurfaceCenter(pane))
                val imageCenter = androidx.compose.ui.geometry.Offset(x.toFloat(), y.toFloat())
                injectInputPath(imageCenter, imageCenter,
                    android.view.MotionEvent.TOOL_TYPE_STYLUS, android.view.InputDevice.SOURCE_STYLUS)
                composeRule.waitUntil(5_000L) { composeRule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
            }
            composeRule.onNode(matcher)
        }

    private fun inPane(pane: PaneId?, matcher: SemanticsMatcher): SemanticsMatcher =
        if (pane == null) matcher else matcher and hasAnyAncestor(hasTestTag(AutomationTags.workspacePane(pane.value)))

    private fun paneNode(pane: PaneId?, matcher: SemanticsMatcher) = composeRule.onNode(inPane(pane, matcher))

    private fun paneSurfaceCenter(pane: PaneId?): androidx.compose.ui.geometry.Offset =
        composeRule.onAllNodes(inPane(pane, hasTestTag("canvas-surface")))[0].fetchSemanticsNode().boundsInRoot.center

    /** The lasso button toggles back to the pen, so press it only when the lasso is not active. */
    private fun ensureLasso() {
        val lasso = hasContentDescription(text(R.string.canvas_tool_lasso))
        if (composeRule.onAllNodes(lasso and isSelected()).fetchSemanticsNodes().isEmpty()) {
            composeRule.onNode(lasso).performClick()
        }
    }

    private fun openNote(noteId: Long) {
        composeRule.waitUntil(15_000L) { composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }
    }

    /** Pastes the test image, crops its left quarter and leaves it selected with the menu open. */
    private fun pasteAndCropImage(
        fixture: DeviceTestFixture,
        noteId: Long,
        pane: PaneId? = null,
    ): com.lavacrafter.notes.data.ImageObjectData {
        installTestImageInClipboard(fixture.context, width = 320, height = 200)
        if (pane == null) composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_lasso)).performClick() else ensureLasso()
        longPressAtCenter(paneSurfaceCenter(pane))
        paneNode(pane, hasText(text(R.string.canvas_paste))).performClick()
        waitForImageCount(fixture, noteId, 1)
        paneNode(pane, hasTestTag("image-crop")).performClick()
        val left = selectionHandleScreenPoint(SelectionHandle.LEFT_CENTER, pane)
        val right = selectionHandleScreenPoint(SelectionHandle.RIGHT_CENTER, pane)
        injectInputPath(left, left + (right - left) * 0.25f,
            android.view.MotionEvent.TOOL_TYPE_STYLUS, android.view.InputDevice.SOURCE_STYLUS)
        paneNode(pane, hasTestTag("image-crop-done")).performClick()
        composeRule.waitUntil(15_000L) { fixture.imageObjects(noteId).single().crop.left > 0.1f }
        val copyInPane = inPane(pane, hasText(text(R.string.canvas_copy)))
        if (composeRule.onAllNodes(copyInPane).fetchSemanticsNodes().isEmpty()) {
            val center = selectionHandleScreenPoint(SelectionHandle.MOVE, pane)
            injectInputPath(center, center,
                android.view.MotionEvent.TOOL_TYPE_STYLUS, android.view.InputDevice.SOURCE_STYLUS)
        }
        composeRule.waitUntil(5_000L) { composeRule.onAllNodes(copyInPane).fetchSemanticsNodes().isNotEmpty() }
        return fixture.imageObjects(noteId).single()
    }

    private fun assertPastedCopyOf(
        cropped: com.lavacrafter.notes.data.ImageObjectData,
        originalBytes: ByteArray,
        pasted: com.lavacrafter.notes.data.ImageObjectData,
        pastedAsset: File,
    ) {
        assertEquals(cropped.crop, pasted.crop)
        assertEquals(cropped.width, pasted.width, 0.1f)
        assertEquals(cropped.height, pasted.height, 0.1f)
        assertEquals(cropped.rotationDegrees, pasted.rotationDegrees, 0.01f)
        org.junit.Assert.assertArrayEquals(originalBytes, pastedAsset.readBytes())
    }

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

        val clipBeforeCopy = currentClipboardUri(fixture.context)
        composeRule.onNodeWithText(text(R.string.canvas_copy)).performClick()
        waitForAppImageCopy(fixture.context, clipBeforeCopy)
        assertEquals(1, fixture.imageObjects(noteId).size)
        assertSelectionMenuDisplayed()

        composeRule.onNodeWithText(text(R.string.canvas_paste)).performClick()
        waitForImageCount(fixture, noteId, 2)
        assertSelectionMenuDisplayed()

        val clipBeforeCut = currentClipboardUri(fixture.context)
        composeRule.onNodeWithText(text(R.string.canvas_cut)).performClick()
        waitForImageCount(fixture, noteId, 1)
        assertTrue(composeRule.onAllNodesWithText(text(R.string.canvas_cut)).fetchSemanticsNodes().isEmpty())
        waitForAppImageCopy(fixture.context, clipBeforeCut)

        longPressAtCenter(surface.fetchSemanticsNode().boundsInRoot.center)
        composeRule.onNodeWithText(text(R.string.canvas_paste)).performClick()
        waitForImageCount(fixture, noteId, 2)
        assertSelectionMenuDisplayed()

        composeRule.onNodeWithContentDescription(text(R.string.canvas_tool_undo)).performClick()
        waitForImageCount(fixture, noteId, 1)
        assertTrue(fixture.fileStore.imageAssetsDir(noteId).listFiles().orEmpty().isNotEmpty())
        fixture.writeStateSnapshot(TestRun.runId, testId, "canvas-image-paste-e2e")
    }

    private fun installTestImageInClipboard(context: Context, width: Int = 80, height: Int = 50) {
        // A subdirectory: publishing a canvas copy deletes every other file at the top level.
        val directory = File(context.cacheDir, "canvas_clipboard/e2e").apply { mkdirs() }
        val file = File(directory, "device-e2e-source.png")
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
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

    private fun currentClipboardUri(context: Context): Uri? {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return runCatching { clipboard.primaryClip?.getItemAt(0)?.uri }.getOrNull()
    }

    /**
     * Waits until the app's own image copy (copy or cut) can be pasted.
     *
     * A readable image on the system clipboard is not enough: the clipboard may still hold the test image
     * installed at the start or an earlier copy, and then a paste races the copy and picks the old image.
     * So the clip must be a new URI, and CanvasClipboardWriter must have finished its IO step, whose last
     * action is deleting every other file in cacheDir/canvas_clipboard. The app records its own clipboard
     * entry in the main-thread continuation right after that step; waitForIdle plus a short settle cover
     * that hop (there is no test-visible signal for it).
     */
    private fun waitForAppImageCopy(context: Context, previousUri: android.net.Uri?) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val directory = File(context.cacheDir, "canvas_clipboard")
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            val uri = runCatching { clipboard.primaryClip?.getItemAt(0)?.uri }.getOrNull()
            uri != null && uri != previousUri &&
                runCatching { context.contentResolver.openInputStream(uri)?.use { it.read() >= 0 } == true }
                    .getOrDefault(false) &&
                directory.listFiles().orEmpty().filter(File::isFile).all { it.name == uri.lastPathSegment }
        }
        composeRule.waitForIdle()
        SystemClock.sleep(APP_CLIPBOARD_SETTLE_MS)
        composeRule.waitForIdle()
        assertNotNull(clipboard.primaryClip?.getItemAt(0)?.uri)
    }

    /**
     * Waits for the copy to publish a new clipboard image. The clipboard already holds a
     * readable image (the test source) before the copy, so readability alone returns too early.
     */
    private fun waitForReadableClipboardImage(context: Context, previousUri: Uri?) {
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            val uri = currentClipboardUri(context)
            uri != null && uri != previousUri && runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.read() >= 0 } == true
            }.getOrDefault(false)
        }
        assertNotNull(currentClipboardUri(context))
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

    /**
     * The selection is a precondition here, not the thing under test. After an import, the image row is in the
     * database before the main-thread continuation adds it to the scene and selects it, and waitForIdle does
     * not wait for that IO coroutine, so wait for the handle to appear.
     */
    private fun selectionHandleScreenPoint(handle: SelectionHandle, pane: PaneId? = null): androidx.compose.ui.geometry.Offset {
        composeRule.waitForIdle()
        // With two panes, take the overlay that covers this pane's centre.
        val paneCenter = pane?.let {
            val (x, y) = screenPoint(composeRule.onNode(hasTestTag(AutomationTags.workspacePane(it.value))).fetchSemanticsNode().boundsInRoot.center)
            x to y
        }
        var result: androidx.compose.ui.geometry.Offset? = null
        var absence = "SelectionOverlayView is absent"
        val deadline = SystemClock.uptimeMillis() + SELECTION_HANDLE_TIMEOUT_MS
        while (result == null && SystemClock.uptimeMillis() < deadline) {
            composeRule.runOnUiThread {
                val view = if (paneCenter == null) {
                    findSelectionOverlayView(composeRule.activity.window.decorView)
                } else {
                    findSelectionOverlayViews(composeRule.activity.window.decorView).firstOrNull { candidate ->
                        val rect = android.graphics.Rect()
                        candidate.getGlobalVisibleRect(rect) && rect.contains(paneCenter.first, paneCenter.second)
                    }
                }
                val localPoint = view?.selectionHandleScreenPoint(handle)
                if (view == null) {
                    absence = "SelectionOverlayView is absent"
                } else if (localPoint == null) {
                    absence = "Selection handle $handle is absent"
                } else {
                    val location = IntArray(2)
                    view.getLocationOnScreen(location)
                    result = androidx.compose.ui.geometry.Offset(
                        location[0] + localPoint.x,
                        location[1] + localPoint.y,
                    )
                }
            }
            if (result == null) {
                SystemClock.sleep(50L)
                composeRule.waitForIdle()
            }
        }
        return result ?: error(absence)
    }

    private fun captureCrop(label: String) {
        composeRule.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = File(instrumentation.targetContext.filesDir, "test-artifacts/crop").apply { mkdirs() }
        File(directory, "${TestRun.runId}-$label.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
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

    private fun injectTwoFingerZoom(center: androidx.compose.ui.geometry.Offset, panY: Float = 32f, zoomFactor: Float = 0.6f, steps: Int = 8, onMoved: (() -> Unit)? = null) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val downTime = SystemClock.uptimeMillis()
        fun event(action: Int, count: Int, step: Int, fraction: Float) {
            val separation = 80f * (1f + fraction * zoomFactor)
            val motion = android.view.MotionEvent.obtain(
                downTime, downTime + step * 16L, action, count,
                Array(count) { index -> android.view.MotionEvent.PointerProperties().apply { id = index; toolType = android.view.MotionEvent.TOOL_TYPE_FINGER } },
                Array(count) { index -> android.view.MotionEvent.PointerCoords().apply {
                    x = center.x + fraction * 48f + if (index == 0) -separation else separation
                    y = center.y + fraction * panY
                    pressure = 0.5f
                    size = 0.1f
                } },
                0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            try { assertTrue(instrumentation.uiAutomation.injectInputEvent(motion, true)) } finally { motion.recycle() }
        }
        event(android.view.MotionEvent.ACTION_DOWN, 1, 0, 0f)
        event(android.view.MotionEvent.ACTION_POINTER_DOWN or (1 shl android.view.MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, 1, 0f)
        try {
            for (step in 1..steps) event(android.view.MotionEvent.ACTION_MOVE, 2, step + 1, step.toFloat() / steps)
            if (onMoved != null) { composeRule.waitForIdle(); onMoved() }
        } finally {
            event(android.view.MotionEvent.ACTION_POINTER_UP or (1 shl android.view.MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, steps + 2, 1f)
            event(android.view.MotionEvent.ACTION_UP, 1, steps + 3, 1f)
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

    private fun findSelectionOverlayViews(root: View): List<SelectionOverlayView> = when (root) {
        is SelectionOverlayView -> listOf(root)
        is ViewGroup -> (0 until root.childCount).flatMap { findSelectionOverlayViews(root.getChildAt(it)) }
        else -> emptyList()
    }

    private fun findSelectionOverlayView(root: View): SelectionOverlayView? {
        if (root is SelectionOverlayView) return root
        if (root !is ViewGroup) return null
        for (index in 0 until root.childCount) {
            findSelectionOverlayView(root.getChildAt(index))?.let { return it }
        }
        return null
    }

    private companion object {
        const val SELECTION_HANDLE_TIMEOUT_MS = 5_000L
        const val APP_CLIPBOARD_SETTLE_MS = 200L
    }
}
