// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.history

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.HistoryAction
import com.lavacrafter.notes.data.ImageObjectData
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryAvailabilityStateRobolectricTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun documentChangesOutsideTheHistoryAreReRead() {
        val images = mutableListOf(image(1))
        val coordinator = CanvasHistoryCoordinator()
        val history = coordinator.register("main", CanvasHistoryState())
        val controller = CanvasHistoryController(
            drawingData = DrawingData(),
            imageObjects = images,
            historyStateProvider = { history },
            currentBranchId = { "main" },
            coordinator = coordinator,
        )
        controller.addUndoAction(HistoryAction.AddImageObject(image(1)))
        var documentRevision by mutableLongStateOf(0L)
        var readAvailability = { HistoryAvailability.None }

        var callerCompositions = 0

        composeRule.setContent {
            callerCompositions += 1
            val state = rememberHistoryAvailability(controller, "main") { documentRevision }
            SideEffect { readAvailability = { state.value } }
        }
        composeRule.runOnIdle { assertEquals(HistoryAvailability(canUndo = true, canRedo = false), readAvailability()) }

        // The image's page unloads (or is deleted): the entry no longer applies, the history is untouched.
        composeRule.runOnIdle {
            images.clear()
            documentRevision += 1
        }
        composeRule.runOnIdle { assertEquals(HistoryAvailability.None, readAvailability()) }

        // The page loads again.
        composeRule.runOnIdle {
            images += image(1)
            documentRevision += 1
        }
        composeRule.runOnIdle { assertEquals(HistoryAvailability(canUndo = true, canRedo = false), readAvailability()) }
        // The caller is the whole canvas screen, and the revision also advances with every stroke.
        composeRule.runOnIdle { assertEquals(1, callerCompositions) }
    }

    private fun image(id: Long) = ImageObjectData(
        id = id,
        pageIndex = 0,
        sourcePath = "images/$id.png",
        xOnPage = 0f,
        yOnPage = 0f,
        width = 10f,
        height = 10f,
    )
}
