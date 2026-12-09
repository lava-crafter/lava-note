// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.app

import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.lavacrafter.notes.data.PdfImportPreview
import com.lavacrafter.notes.data.PdfSourcePageSize
import com.lavacrafter.notes.data.StagedAsset
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfImportPreviewViewModelTest {
    private lateinit var root: File
    private val store = ViewModelStore()
    private val staged = mutableListOf<PdfImportPreview>()
    private val pageCounts = mutableMapOf<Uri, Int>()
    private val pending = mutableMapOf<Uri, CompletableDeferred<Unit>>()

    private val first = Uri.parse("content://documents/first.pdf")
    private val second = Uri.parse("content://documents/second.pdf")
    private val broken = Uri.parse("content://documents/broken.pdf")

    @Before
    fun setUp() {
        root = Files.createTempDirectory("pdf-preview-vm").toFile()
        pageCounts[first] = 3
        pageCounts[second] = 2
    }

    @After
    fun tearDown() {
        store.clear()
        root.deleteRecursively()
    }

    private fun viewModel(): PdfImportPreviewViewModel =
        ViewModelProvider(store, PdfImportPreviewViewModel.factory(::stage))[PdfImportPreviewViewModel::class.java]

    private suspend fun stage(uri: Uri): PdfImportPreview? {
        pending[uri]?.await()
        val count = pageCounts[uri] ?: return null
        val file = File(root, "${staged.size}.tmp").apply { writeText(uri.toString()) }
        return PdfImportPreview(StagedAsset(file, "sha"), List(count) { PdfSourcePageSize(600f, 800f) }, uri, uri.lastPathSegment)
            .also { staged += it }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun PdfImportPreviewViewModel.ready() = state.value as PdfImportPreviewUiState.Ready

    @Test
    fun everyPageStartsSelectedAndCanBeClearedAndPicked() {
        val viewModel = viewModel()
        viewModel.open(listOf(first))
        idle()

        assertEquals(setOf(0, 1, 2), viewModel.ready().selected)
        assertTrue(viewModel.ready().allSelected)

        viewModel.selectNone()
        assertTrue(viewModel.ready().selected.isEmpty())
        assertNull("nothing to import", viewModel.take())

        viewModel.toggle(2)
        viewModel.toggle(0)
        viewModel.toggle(7)
        assertEquals(setOf(0, 2), viewModel.ready().selected)
        viewModel.toggle(2)
        assertEquals(setOf(0), viewModel.ready().selected)
        viewModel.selectAll()
        assertTrue(viewModel.ready().allSelected)
    }

    @Test
    fun takeHandsOverThePagesInPdfOrderAndMovesToTheNextFile() {
        val viewModel = viewModel()
        viewModel.open(listOf(first, second))
        idle()
        assertEquals(1 to 2, viewModel.ready().let { it.fileIndex to it.fileCount })
        viewModel.selectNone()
        viewModel.toggle(2)
        viewModel.toggle(0)

        val choice = requireNotNull(viewModel.take())
        idle()

        assertEquals(listOf(0, 2), choice.sourcePageIndexes)
        assertEquals(first, choice.preview.sourceUri)
        assertTrue("the receiver owns the copy now", choice.preview.file.exists())
        assertEquals(second, viewModel.ready().preview.sourceUri)
        assertEquals(2 to 2, viewModel.ready().let { it.fileIndex to it.fileCount })

        requireNotNull(viewModel.take())
        assertEquals(PdfImportPreviewUiState.Idle, viewModel.state.value)
        store.clear()
        assertTrue("handed-over copies are not closed by the ViewModel", staged.all { it.file.exists() })
    }

    @Test
    fun skipClosesTheCurrentFileAndAnUnreadableOneShowsAsFailed() {
        val viewModel = viewModel()
        viewModel.open(listOf(first, broken))
        idle()
        val skipped = viewModel.ready().preview

        viewModel.skip()
        idle()

        assertFalse(skipped.file.exists())
        assertEquals(PdfImportPreviewUiState.Failed(broken, 2, 2), viewModel.state.value)
        viewModel.skip()
        assertEquals(PdfImportPreviewUiState.Idle, viewModel.state.value)
    }

    @Test
    fun cancellingAndClearingCloseWhatWasNotHandedOver() {
        val viewModel = viewModel()
        viewModel.open(listOf(first, second))
        idle()
        viewModel.cancelAll()
        assertEquals(PdfImportPreviewUiState.Idle, viewModel.state.value)

        viewModel.open(listOf(second))
        idle()
        store.clear()

        assertEquals(2, staged.size)
        assertTrue(staged.none { it.file.exists() })
    }

    @Test
    fun cancellingWhileACopyIsMadeStopsIt() {
        pending[first] = CompletableDeferred()
        val viewModel = viewModel()
        viewModel.open(listOf(first))
        idle()
        assertEquals(PdfImportPreviewUiState.Loading(1, 1), viewModel.state.value)

        viewModel.cancelAll()
        pending.getValue(first).complete(Unit)
        idle()

        assertEquals(PdfImportPreviewUiState.Idle, viewModel.state.value)
        assertTrue("the staging was cancelled before it copied", staged.isEmpty())
    }
}
