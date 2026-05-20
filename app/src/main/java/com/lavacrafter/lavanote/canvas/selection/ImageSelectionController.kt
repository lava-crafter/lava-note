package com.lavacrafter.notes.canvas.selection

/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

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
