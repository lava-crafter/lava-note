// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CanvasClipboardReaderTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var root: File
    private lateinit var clipboard: ClipboardManager

    @Before
    fun setUp() {
        root = Files.createTempDirectory("canvas-clipboard").toFile()
        clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clearClipboard()
    }

    @After
    fun tearDown() {
        clearClipboard()
        root.deleteRecursively()
    }

    @Test
    fun newestCandidateWinsAcrossReservedSources() {
        val system = PasteCandidate.SystemImage(Uri.EMPTY, copiedAtMillis = 100L)
        val app = PasteCandidate.AppElements(copiedAtMillis = 200L)

        assertEquals(app, newestPasteCandidate(listOf(system, app)))
    }

    @Test
    fun readerIgnoresTextAndFindsFirstReadableImageUri() {
        val image = File(root, "source.png")
        createPng(image)
        val clip = ClipData.newPlainText("text", "not an image").apply {
            addItem(ClipData.Item(Uri.fromFile(File(root, "missing.png"))))
            addItem(ClipData.Item(Uri.fromFile(image)))
        }
        clipboard.setPrimaryClip(clip)
        val reader = CanvasClipboardReader(context) { 123L }
        reader.start()
        try {
            val candidate = reader.currentSystemImage()
            assertEquals(Uri.fromFile(image), candidate?.uri)
            assertTrue(requireNotNull(candidate).copiedAtMillis > 0L)
        } finally {
            reader.stop()
        }
    }

    @Test
    fun readerDoesNotCoerceClipboardTextIntoUri() {
        clipboard.setPrimaryClip(ClipData.newPlainText("text", Uri.fromFile(File(root, "image.png")).toString()))
        val reader = CanvasClipboardReader(context)

        assertNull(reader.currentSystemImage())
    }

    @Test
    @Config(sdk = [25])
    fun preApi26UsesObservedTimeWhenFrameworkTimestampIsUnavailable() {
        val image = File(root, "legacy.png")
        createPng(image)
        clipboard.setPrimaryClip(ClipData("image", arrayOf("image/png"), ClipData.Item(Uri.fromFile(image))))
        val reader = CanvasClipboardReader(context) { 456L }
        reader.start()
        try {
            assertEquals(456L, reader.currentSystemImage()?.copiedAtMillis)
        } finally {
            reader.stop()
        }
    }

    private fun createPng(file: File) {
        val bitmap = Bitmap.createBitmap(8, 6, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.TRANSPARENT)
            FileOutputStream(file).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun clearClipboard() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            clipboard.clearPrimaryClip()
        } else {
            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
        }
    }
}
