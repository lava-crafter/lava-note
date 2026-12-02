// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.math

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.NotePdfExporter
import com.lavacrafter.notes.NotePdfExportOptions
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.DrawingData
import com.lavacrafter.notes.data.MathSnapshot
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.model.CanvasConfig
import com.lavacrafter.notes.model.PageLayout
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalSerializationApi::class)
@RunWith(AndroidJUnit4::class)
class MathMigrationBaselineDeviceTest {
    @Test
    fun actualArchivedV7FixtureRetainsOriginalBytesAndStableIdsOnFirstSave() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val base = instrumentation.targetContext
        val scratch = File(base.cacheDir, "math-p5c-v7-${UUID.randomUUID()}").apply { mkdirs() }
        val isolated = isolatedContext(base, scratch)
        val files = NoteContentFileStore(isolated)
        val noteId = 7001L
        val directory = files.noteDir(noteId).apply { mkdirs() }
        try {
            ZipInputStream(instrumentation.context.assets.open("math-migration/legacy-v7-fixture.zip")).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val target = File(directory, entry.name).canonicalFile
                    require(target.path.startsWith(directory.canonicalPath + File.separator))
                    target.parentFile!!.mkdirs()
                    target.outputStream().use { zip.copyTo(it) }
                    zip.closeEntry(); entry = zip.nextEntry
                }
            }
            val source = files.mathSnapshotFile(noteId)
            val original = source.readBytes()
            assertEquals(7, readSnapshot(source).version)
            val repository = NoteContentRepository(isolated, StrokeManager())
            val workspace = repository.loadMathWorkspaces(noteId).first()
            val pages = repository.loadMathWorkspacePages(noteId, workspace.workspaceId)
            val widgets = repository.loadMathWorkspaceWidgets(noteId, workspace.workspaceId, pages.first().workspacePageId)
            val ids = widgets.flatMap { it.geoObjects }.map { requireNotNull(it.metadata).id }
            assertEquals(ids.size, ids.distinct().size)
            assertTrue(widgets.flatMap { it.geoObjects }.all { it.metadata!!.approximateCoordinates })
            org.junit.Assert.assertArrayEquals(original, source.readBytes())
            repository.saveMathWorkspaceWidgets(noteId, workspace.workspaceId, pages.first().workspacePageId, widgets)
            assertEquals(9, readSnapshot(source).version)
            org.junit.Assert.assertArrayEquals(original, File(source.path + ".v7-original").readBytes())
            assertEquals(ids, repository.loadMathWorkspaceWidgets(noteId, workspace.workspaceId, pages.first().workspacePageId)
                .flatMap { it.geoObjects }.map { it.metadata!!.id })
            val artifacts = File(base.getExternalFilesDir(null), "plugin-p5c").apply { mkdirs() }
            File(artifacts, "v7-migration.json").writeText(JSONObject().put("api", 24).put("from", 7).put("to", 8)
                .put("retainedSha256", sha256(File(source.path + ".v7-original"))).put("originalBytes", original.size)
                .put("objectIds", JSONArray(ids)).put("stableAfterSave", true).toString(2))
        } finally { scratch.deleteRecursively() }
    }

    @Test
    fun sourceAndBranchPlacementsRestoreAndExportWithoutEditor() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val scratch = File(base.cacheDir, "math-plugin-p0-${UUID.randomUUID()}").apply { mkdirs() }
        val artifacts = File(base.getExternalFilesDir(null), "test-artifacts/math-plugin-p0-${System.currentTimeMillis()}")
            .apply { mkdirs() }
        val noteId = 7001L
        try {
            val sourceContext = isolatedContext(base, File(scratch, "source"))
            val repository = NoteContentRepository(sourceContext, StrokeManager())
            val store = NoteContentFileStore(sourceContext)
            val page = repository.loadPageContents(noteId).single()
            val first = requireNotNull(repository.ensureDefaultMathWorkspacePage(noteId))
            val second = requireNotNull(repository.createMathWorkspacePage(noteId, first.workspaceId, "Second paper"))
            val graph = MathWidget(
                id = 1001L,
                bounds = RectF(-4f, -4f, 4f, 4f),
                geoObjects = listOf(GeoObject.FunctionGraph("x * x - 2", color = Color.RED)),
                workspaceId = first.workspaceId,
                workspacePageId = first.workspacePageId,
                storageRole = MathWidgetStorageRole.WORKSPACE,
                gridVisible = false,
                axisVisible = false,
                showMeasurements = false,
            )
            repository.saveMathWorkspaceWidgets(noteId, first.workspaceId, first.workspacePageId, listOf(graph))
            repository.saveMathWorkspaceWidgets(noteId, first.workspaceId, second.workspacePageId, listOf(
                graph.copy(id = 1002L, workspacePageId = second.workspacePageId,
                    geoObjects = listOf(GeoObject.Point(16_777_217.125, 1.0 / 3.0))),
            ))
            val embed = MathWidget(
                id = 2001L,
                bounds = RectF(40f, 40f, 440f, 440f),
                contentViewport = RectF(-4f, -4f, 4f, 4f),
                notePageId = page.pageId,
                pageIndex = notePageIndexToStoredMathPageIndex(page.pageIndex),
                workspaceId = first.workspaceId,
                workspacePageId = first.workspacePageId,
                embedSourceWidgetIds = listOf(graph.id),
                storageRole = MathWidgetStorageRole.EMBED,
                interactionMode = MathWidgetInteractionMode.EMBED,
                gridVisible = false,
                axisVisible = false,
                showMeasurements = false,
            )
            repository.saveMathWidgets(noteId, DEFAULT_NOTE_BRANCH_ID, page.pageIndex, listOf(embed))
            val branch = repository.duplicateNoteBranch(noteId, DEFAULT_NOTE_BRANCH_ID, "P0 branch")
            val copiedPage = repository.loadPageContents(noteId, branch.branchId).single()
            assertTrue(page.pageId != copiedPage.pageId)
            repository.saveMathWidgets(noteId, branch.branchId, copiedPage.pageIndex,
                listOf(embed.copy(notePageId = copiedPage.pageId, bounds = RectF(80f, 80f, 480f, 480f))))

            val sourceSnapshot = readSnapshot(store.mathSnapshotFile(noteId))
            assertEquals(9, sourceSnapshot.version)
            assertEquals(2, sourceSnapshot.workspacePages.size)
            val noteDir = store.noteDir(noteId)
            val hashes = noteDir.walkTopDown().filter(File::isFile).associate {
                it.relativeTo(noteDir).invariantSeparatorsPath to sha256(it)
            }
            val archive = File(artifacts, "workspace-fixture.zip")
            ZipOutputStream(archive.outputStream()).use { zip ->
                hashes.keys.sorted().forEach { relative ->
                    zip.putNextEntry(ZipEntry(relative))
                    File(noteDir, relative).inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }

            val restoredContext = isolatedContext(base, File(scratch, "restored"))
            val restoredStore = NoteContentFileStore(restoredContext)
            val restoredDir = restoredStore.noteDir(noteId).apply { mkdirs() }
            ZipInputStream(archive.inputStream()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val target = File(restoredDir, entry.name).canonicalFile
                    require(target.path.startsWith(restoredDir.canonicalPath + File.separator))
                    target.parentFile!!.mkdirs()
                    target.outputStream().use { zip.copyTo(it) }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
            hashes.forEach { (relative, hash) -> assertEquals(relative, hash, sha256(File(restoredDir, relative))) }
            assertEquals(sourceSnapshot, readSnapshot(restoredStore.mathSnapshotFile(noteId)))
            val restored = NoteContentRepository(restoredContext, StrokeManager())
            assertEquals(2, restored.loadMathWorkspacePages(noteId, first.workspaceId).size)
            val restoredPoint = restored.loadMathWorkspaceWidgets(noteId, first.workspaceId, second.workspacePageId)
                .single().geoObjects.single() as GeoObject.Point
            assertEquals(16_777_217.125, restoredPoint.x, 0.0)
            assertEquals(1.0 / 3.0, restoredPoint.y, 0.0)
            val mainPage = restored.loadPage(noteId, DEFAULT_NOTE_BRANCH_ID, page.pageIndex)
            val branchPage = restored.loadPage(noteId, branch.branchId, copiedPage.pageIndex)
            assertEquals(page.pageId, mainPage.pageId)
            assertEquals(copiedPage.pageId, branchPage.pageId)
            assertEquals(40f, mainPage.mathWidgets.single().bounds.left, 0f)
            assertEquals(80f, branchPage.mathWidgets.single().bounds.left, 0f)
            assertEquals(copiedPage.pageId, branchPage.mathWidgets.single().notePageId)
            assertEquals(first.workspacePageId, branchPage.mathWidgets.single().workspacePageId)
            assertEquals(first.workspacePageId, mainPage.mathWidgets.single().workspacePageId)
            assertFalse(mainPage.mathWidgets.single().embedSourceMissing)

            val pages = restored.loadPageContents(noteId)
            val layout = PageLayout.build(pages, 512f, 512f, 0f)
            val pdf = File(artifacts, "restored-math.pdf")
            NotePdfExporter(restoredContext).exportToUri(
                targetUri = Uri.fromFile(pdf), noteId = noteId, drawingData = DrawingData(),
                mathWidgets = mainPage.mathWidgets, pageLayout = layout, canvasConfig = CanvasConfig(),
                pageContents = pages, imageObjects = emptyList(), noteContentFileStore = restoredStore,
                options = NotePdfExportOptions(pageIndices = listOf(page.pageIndex), dpi = 96),
            )
            var redPixels = 0
            PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
                assertEquals(1, renderer.pageCount)
                renderer.openPage(0).use { pdfPage ->
                    val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(Color.WHITE)
                        pdfPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val pixels = IntArray(bitmap.width * bitmap.height)
                        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        redPixels = pixels.count { Color.red(it) > 180 && Color.green(it) < 100 && Color.blue(it) < 100 }
                        File(artifacts, "restored-math.png").outputStream().use {
                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                        }
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
            assertTrue("Restored source curve must be visible in exported PDF: redPixels=$redPixels", redPixels > 50)
            File(artifacts, "manifest.json").writeText(JSONObject()
                .put("schemaVersion", 7).put("noteId", noteId).put("notePageId", page.pageId)
                .put("workspaceId", first.workspaceId)
                .put("workspacePageIds", JSONArray(listOf(first.workspacePageId, second.workspacePageId)))
                .put("branchIds", JSONArray(listOf(DEFAULT_NOTE_BRANCH_ID, branch.branchId)))
                .put("notePageIdsByBranch", JSONObject(mapOf(DEFAULT_NOTE_BRANCH_ID to page.pageId, branch.branchId to copiedPage.pageId)))
                .put("sourceWidgetIds", JSONArray(listOf(1001L, 1002L))).put("embedId", embed.id)
                .put("source", "synthetic-test-only").put("archiveSha256", sha256(archive))
                .put("fileSha256", JSONObject(hashes)).put("restoreVerified", true)
                .put("pdfRedPixels", redPixels).put("pdfSha256", sha256(pdf)).toString(2))
        } finally {
            scratch.deleteRecursively()
        }
    }

    private fun isolatedContext(base: Context, root: File): Context = object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = File(root, "files").apply { mkdirs() }
        override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
    }

    private fun readSnapshot(file: File): MathSnapshot = GZIPInputStream(file.inputStream()).use {
        ProtoBuf.decodeFromByteArray(MathSnapshot.serializer(), it.readBytes())
    }

    private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256")
        .digest(file.readBytes()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
