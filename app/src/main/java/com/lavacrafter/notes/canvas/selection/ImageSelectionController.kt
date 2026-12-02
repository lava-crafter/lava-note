// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.selection

import com.lavacrafter.notes.data.ImageObjectData

internal class ImageSelectionController(
    private val imageObjects: MutableList<ImageObjectData>,
) {
    fun selectedImageObject(selectedImageObjectId: Long?): ImageObjectData? {
        val selectedId = selectedImageObjectId ?: return null
        return imageObjects.firstOrNull { it.id == selectedId }
    }

    fun replaceImageObject(updated: ImageObjectData) {
        val index = imageObjects.indexOfFirst { it.id == updated.id }
        if (index != -1) {
            imageObjects[index] = updated
        }
    }

    fun removeSelectedImage(selectedImageObjectId: Long?): ImageObjectData? {
        val selectedId = selectedImageObjectId ?: return null
        val removedImage = imageObjects.firstOrNull { it.id == selectedId } ?: return null
        imageObjects.removeAll { it.id == selectedId }
        return removedImage
    }
}
