// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.ink.pdf

import android.graphics.Bitmap
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfBitmapSnapshotTest {
    @Test
    fun snapshotRetainsEffectiveRasterScale() {
        val identity = PdfPageIdentity(1L, "document.pdf", 0)
        val revision = PdfSourceRevision(File("document.pdf").absolutePath, 10L, 20L)
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)

        val snapshot = PdfBitmapSnapshot(PdfHighTileKey(identity, revision, PdfScaleBucketId(1_000), 0, 0), bitmap, renderScale = 0.5f)

        assertEquals(0.5f, snapshot.renderScale, 0f)
        bitmap.recycle()
    }
}
