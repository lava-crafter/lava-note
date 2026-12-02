// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas

import com.lavacrafter.notes.data.ImageObjectData
import com.lavacrafter.notes.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class CanvasImageInteractionTest {
    @Test
    fun importedImageActivatesLassoBeforeSelection() {
        val image = ImageObjectData(
            id = 7L,
            pageIndex = 0,
            sourcePath = "images/7.png",
            xOnPage = 10f,
            yOnPage = 20f,
            width = 100f,
            height = 80f,
        )
        val events = mutableListOf<String>()
        var selectedTool = ToolType.PEN
        var selectedImage: ImageObjectData? = null

        activateImportedImageInteraction(
            imageObject = image,
            selectTool = {
                selectedTool = it
                events += "tool"
            },
            selectImageObject = {
                selectedImage = it
                events += "image"
            },
        )

        assertEquals(ToolType.LASSO, selectedTool)
        assertSame(image, selectedImage)
        assertEquals(listOf("tool", "image"), events)
    }
}
