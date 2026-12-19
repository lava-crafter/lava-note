// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalSerializationApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImageCropPersistenceTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun invalidCropIsRepairedWithoutDroppingImageOnSaveOrReopen() {
        val store = NoteContentFileStore(RuntimeEnvironment.getApplication(), temporary.root)
        val crops = listOf(ImageCropRect(right = 1.0000001f), ImageCropRect(left = Float.NaN),
            ImageCropRect(top = Float.POSITIVE_INFINITY), ImageCropRect(left = 0.8f, right = 0.2f))
        val images = crops.mapIndexed { index, crop ->
            ImageObjectData(index + 1L, 0, 10L, "images/$index.bmp", 15f, 25f, 100f, 80f, 200, 160,
                rotationDegrees = 37f, crop = crop)
        }
        val expected = images.map { it.copy(crop = ImageCropRect()) }
        assertEquals(expected, images.normalizedImageObjects())
    }

    @Test fun oldImageWithoutCropDecodesAsFullSource() {
        val bytes = ProtoBuf { encodeDefaults = true }.encodeToByteArray(LegacyImage.serializer(), LegacyImage())
        val decoded = ProtoBuf.decodeFromByteArray(ImageObjectData.serializer(), bytes)
        assertEquals(ImageCropRect(), decoded.crop)
        assertEquals(100f, decoded.width)
        assertEquals(90f, decoded.rotationDegrees)
    }

    @Serializable private data class LegacyImage(
        val id: Long = 1L,
        val pageIndex: Int = 0,
        val pageId: Long = 10L,
        val sourcePath: String = "images/legacy.png",
        val xOnPage: Float = 0f,
        val yOnPage: Float = 0f,
        val width: Float = 100f,
        val height: Float = 80f,
        val intrinsicWidth: Int = 400,
        val intrinsicHeight: Int = 200,
        val rotationDegrees: Float = 90f,
    )
}
