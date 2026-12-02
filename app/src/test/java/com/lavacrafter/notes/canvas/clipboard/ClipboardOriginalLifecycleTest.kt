// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.clipboard

import com.lavacrafter.notes.LavaNoteApplication
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = LavaNoteApplication::class)
class ClipboardOriginalLifecycleTest {
    @Test fun applicationStartupDeletesLegacyAndNoBackupOrphans() {
        val context = RuntimeEnvironment.getApplication()
        val legacy = File(context.filesDir, "canvas_clipboard/old-original.png")
        val orphan = File(context.noBackupFilesDir, "canvas_clipboard/orphan.png")
        for (file in listOf(legacy, orphan)) {
            file.parentFile!!.mkdirs()
            file.writeBytes(byteArrayOf(1, 2, 3))
        }
        (context as LavaNoteApplication).onCreate()
        assertFalse("startup must delete originals from the previous process", orphan.exists())
        assertFalse("startup must remove legacy backup-eligible originals", legacy.exists())
    }

    @Test fun copiedOriginalIsStoredOutsideBackupEligibleFiles() {
        val context = RuntimeEnvironment.getApplication()
        val source = File(context.cacheDir, "test-source.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val copy = ClipboardOriginal.copy(context, source)
        val original = copy.file
        try {
            assertTrue(original.isFile)
            assertEquals(File(context.noBackupFilesDir, "canvas_clipboard").canonicalFile, original.parentFile!!.canonicalFile)
            assertFalse(original.toPath().startsWith(context.filesDir.toPath()))
        } finally { copy.close(); source.delete() }
        assertFalse(original.exists())
    }

    @Test fun retiredOriginalIsDeletedAfterLastPasteLeaseAndCloseIsIdempotent() {
        val context = RuntimeEnvironment.getApplication()
        val source = File(context.cacheDir, "lease-source.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val original = ClipboardOriginal.copy(context, source)
        val first = requireNotNull(original.acquire())
        val second = requireNotNull(original.acquire())
        try {
            original.close()
            original.close()
            assertTrue(original.file.isFile)
            org.junit.Assert.assertNull(original.acquire())
            first.close()
            first.close()
            assertTrue(original.file.isFile)
            second.close()
            assertFalse(original.file.exists())
        } finally { first.close(); second.close(); original.close(); source.delete() }
    }

    @Test fun separateClipboardOwnersDoNotDeleteEachOthersOriginals() {
        val context = RuntimeEnvironment.getApplication()
        val source = File(context.cacheDir, "owners-source.png").apply { writeBytes(byteArrayOf(1)) }
        val first = ClipboardOriginal.copy(context, source)
        val second = ClipboardOriginal.copy(context, source)
        try {
            first.close()
            assertFalse(first.file.exists())
            assertTrue(second.file.isFile)
        } finally { first.close(); second.close(); source.delete() }
    }
}
