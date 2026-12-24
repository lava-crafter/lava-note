// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.MainActivity
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.DocumentPageDemand
import com.lavacrafter.notes.data.DocumentPageState
import com.lavacrafter.notes.data.DocumentViewportMotion
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.backup.NoteLibraryBackupService
import com.lavacrafter.notes.manager.StrokeManager
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Storage smoke test through the real app. The two halves run in separate processes, without
 * the orchestrator (its clearPackageData would wipe the notes in between):
 *
 *   ./gradlew deviceAcceptance -Psuite=storage-smoke
 *
 * `-Psuite=storage-upgrade` runs [prepare] from an older build and [assertAfterRestart] from this
 * one, on the same data (see CONTRIBUTING.md).
 *
 * [prepare]: import a PDF and an image, the image twice (data layer: the system pickers cannot be driven), open
 * the note in the canvas, write with the stylus, insert / duplicate / delete / move pages from the
 * page sidebar, then export a library backup and import it as a second note, duplicate the
 * edited note's branch, and copy the edited note. It records what each note should contain.
 * [assertAfterRestart], in a new process: the notes' pages, ink and images, and the duplicated
 * branch's, match the record in the
 * page store, read through a document session (real Ink) and page by page from the stored files, and
 * the edited note opens in the canvas without the
 * unreadable-page placeholder.
 */
@LargeTest
class StorageSmokeRestartTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val fixture = DeviceTestFixture()
    private val branch = DEFAULT_NOTE_BRANCH_ID
    private val record get() = File(fixture.context.filesDir, "test-artifacts/storage-smoke.json")

    @Test
    fun prepare() {
        val testId = "STORAGE-SMOKE-PREPARE"
        fixture.reset(TestRun.runId, testId)
        // reset() clears every table, including the task configuration a real install always has;
        // the library backup refuses to export without it.
        fixture.database.openHelper.writableDatabase.run {
            beginTransaction()
            try {
                com.lavacrafter.notes.data.tasks.TaskSchema.initialize(this)
                setTransactionSuccessful()
            } finally {
                endTransaction()
            }
        }
        val noteId = fixture.seedNote(TestRun.runId, testId, "Storage smoke")
        runBlocking {
            val repository = NoteContentRepository(fixture.context, StrokeManager())
            repository.loadNote(noteId, branch)
            repository.importPdf(noteId, branch, Uri.fromFile(pdf(3)), insertAtPageIndex = 0)
            val blank = repository.loadPageContents(noteId, branch).maxBy { it.pageIndex }
            val png = png()
            val images = List(2) {
                requireNotNull(repository.importImage(
                    noteId, branch, Uri.fromFile(png), blank.pageIndex, blank.pageSize.width, blank.pageSize.height,
                    pageId = blank.pageId,
                ))
            }
            assertEquals("an image imported twice is stored once", 1, images.map { it.sourcePath }.toSet().size)
            assertEquals(1, NoteContentFileStore(fixture.context).imageAssetsDir(noteId).listFiles().orEmpty().size)
        }
        assertEquals(4, pageIds(noteId).size)

        openNote(noteId)
        // The pen is the default tool; tapping it again would open its settings panel.
        val surface = canvasScreenBounds()
        repeat(3) { index ->
            val y = surface.top + surface.height * (0.25f + index * 0.08f)
            // The first page is centred in landscape; stay well inside it.
            injectStylus(listOf(Offset(surface.left + surface.width * 0.42f, y), Offset(surface.left + surface.width * 0.58f, y)))
        }
        screenshot("after-draw")
        composeRule.waitUntil(20_000L) { fixture.strokeCount(noteId) == 3 }

        composeRule.onNodeWithContentDescription(text(R.string.canvas_toggle_sidebar)).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(text(R.string.canvas_sidebar_pages)).fetchSemanticsNodes().let { nodes ->
            if (nodes.isNotEmpty()) composeRule.onAllNodesWithText(text(R.string.canvas_sidebar_pages))[0].performClick()
        }
        composeRule.waitForIdle()
        SystemClock.sleep(500L)
        screenshot("sidebar")
        val first = pageIds(noteId).first()
        pageAction(first, "insert-after")
        waitPages(noteId, "insert") { it.size == 5 }
        val inserted = pageIds(noteId)[1]
        pageAction(first, "duplicate")
        waitPages(noteId, "duplicate") { it.size == 6 }
        pageAction(inserted, "delete")
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText(text(R.string.canvas_delete_page_title)).fetchSemanticsNodes().isNotEmpty()
        }
        // The dialog's confirm button; the menu item with the same label is gone by now.
        composeRule.onAllNodesWithText(text(R.string.canvas_delete)).fetchSemanticsNodes().also { check(it.size == 1) { "delete buttons: ${it.size}" } }
        composeRule.onAllNodesWithText(text(R.string.canvas_delete))[0].performClick()
        waitPages(noteId, "delete $inserted") { it.size == 5 && inserted !in it }

        // Drag the first page's thumbnail onto the second, beside or below it.
        val beforeMove = pageIds(noteId)
        val from = thumbnail(beforeMove[0]).fetchSemanticsNode().boundsInRoot
        val onto = composeRule.onNodeWithTag("page-thumbnail:${beforeMove[1]}").fetchSemanticsNode().boundsInRoot
        composeRule.onNodeWithTag("page-thumbnail:${beforeMove[0]}").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200)
            repeat(12) { moveBy((onto.center - from.center) / 12f); advanceEventTime(16) }
            up()
        }
        waitPages(noteId, "move ${beforeMove[0]} below ${beforeMove[1]}") { it[0] == beforeMove[1] && it[1] == beforeMove[0] }
        composeRule.waitForIdle()

        // The app's repository, as AppContainer wires it: each note is captured under its lock.
        val appRepository = (fixture.context.applicationContext as com.lavacrafter.notes.LavaNoteApplication)
            .appContainer.noteContentRepository
        val bytes = runBlocking {
            ByteArrayOutputStream().also {
                NoteLibraryBackupService(fixture.context, noteFiles = appRepository).exportTo(it)
            }.toByteArray()
        }
        val imported = runBlocking {
            NoteLibraryBackupService(fixture.context).importFrom(ByteArrayInputStream(bytes))
        }
        assertEquals(1, imported.noteCount)
        val restoredId = runBlocking { fixture.database.noteDao().getAllNotesSnapshot() }
            .single { it.id != noteId && it.title == "Storage smoke" }.id

        val expected = content(noteId)
        assertEquals("3 PDF + 1 blank, +insert +duplicate -insert = 5 pages", 5, expected.getJSONArray("pages").length())
        assertEquals("the restored copy has the same pages, ink and images", shape(expected), shape(content(restoredId)))
        val restoredContent = content(restoredId)
        // The app records the branch it is on; another writer of branches.bin does not change it.
        val localBranch = runBlocking {
            appRepository.createEmptyNoteBranch(restoredId, "Smoke").branchId.also {
                NoteContentRepository(fixture.context, StrokeManager()).setActiveNoteBranch(restoredId, branch)
                assertEquals(it, appRepository.loadNoteBranches(restoredId).single { meta -> meta.isActive }.branchId)
            }
        }
        // A branch copy is the branch's files as they are, page IDs included; the note stays on its branch.
        val copiedBranch = runBlocking {
            appRepository.duplicateNoteBranch(noteId, branch, "Smoke copy").branchId.also {
                appRepository.setActiveNoteBranch(noteId, branch)
            }
        }
        assertEquals("the copied branch has the branch's content", expected.toString(), content(noteId, copiedBranch).toString())
        // A note copy goes through a staging directory and is put in place with its row.
        val library = com.lavacrafter.notes.library.LibraryRepository(
            fixture.database.noteDao(), NoteContentFileStore(fixture.context), com.lavacrafter.notes.data.AppPreferences(fixture.context),
            fixture.database, com.lavacrafter.notes.data.tasks.TaskTargetLifecycle(fixture.database), noteFiles = appRepository,
        )
        runBlocking { library.duplicateNote(requireNotNull(fixture.database.noteDao().getNoteById(noteId))) }
        val copiedNoteId = runBlocking { fixture.database.noteDao().getAllNotesSnapshot() }
            .single { it.title == "Storage smoke (Copy)" }.id
        assertEquals("the copied note has the note's content", expected.toString(), content(copiedNoteId).toString())
        assertNoUnfinishedPlacements()
        record.parentFile!!.mkdirs()
        record.writeText(JSONObject()
            .put("noteId", noteId).put("restoredId", restoredId).put("copiedNoteId", copiedNoteId)
            .put("original", expected).put("restored", restoredContent)
            .put("localBranch", localBranch).put("copiedBranch", copiedBranch)
            .put("pid", android.os.Process.myPid()).toString())
        DebugTestDiagnostics.record(fixture.context, TestRun.runId, testId, "storage-smoke", "prepared",
            mapOf("noteId" to noteId, "restoredId" to restoredId))
        println("STORAGE_SMOKE_PREPARED pid=${android.os.Process.myPid()} ${record.readText()}")
    }

    @Test
    fun assertAfterRestart() {
        val saved = JSONObject(record.readText())
        assertTrue("must run in a new process", saved.getInt("pid") != android.os.Process.myPid())
        // Both notes, read by a new process through document sessions (real Ink) and from the stored pages.
        for ((idKey, contentKey) in listOf("noteId" to "original", "restoredId" to "restored")) {
            assertEquals(idKey, saved.getJSONObject(contentKey).toString(), content(saved.getLong(idKey)).toString())
        }
        // Each note has its own UUID, whether it was created by this build or the upgrade gave it one.
        val notes = runBlocking { fixture.database.noteDao().getAllNotesSnapshot() }
        val uuids = listOf("noteId", "restoredId").map { key -> notes.single { it.id == saved.getLong(key) }.uuid }
        assertEquals("distinct UUIDs $uuids", 2, uuids.toSet().size)
        uuids.forEach { assertEquals(it, java.util.UUID.fromString(it).toString()) }
        // Absent when an older build prepared the notes.
        saved.optString("copiedBranch").takeIf { it.isNotEmpty() }?.let { copied ->
            assertEquals("the copied branch", saved.getJSONObject("original").toString(), content(saved.getLong("noteId"), copied).toString())
        }
        // Absent when an older build prepared the notes.
        saved.optLong("copiedNoteId").takeIf { it != 0L }?.let { copied ->
            assertEquals("the copied note", saved.getJSONObject("original").toString(), content(copied).toString())
            assertNoUnfinishedPlacements()
        }
        saved.optString("localBranch").takeIf { it.isNotEmpty() }?.let { expected ->
            val app = fixture.context.applicationContext as com.lavacrafter.notes.LavaNoteApplication
            val branches = runBlocking { app.appContainer.noteContentRepository.loadNoteBranches(saved.getLong("restoredId")) }
            assertEquals("the active branch survives the restart", expected, branches.single { it.isActive }.branchId)
        }
        // And the edited note in the real canvas.
        openNote(saved.getLong("noteId"))
        SystemClock.sleep(1_500L)
        assertTrue(
            "no page shows the unreadable placeholder",
            composeRule.onAllNodesWithText(text(R.string.canvas_page_unreadable)).fetchSemanticsNodes().isEmpty(),
        )
        println("STORAGE_SMOKE_ASSERTED pid=${android.os.Process.myPid()}")
    }

    /** Every restore and copy finished: no staging directory is left and no note directory keeps the marker. */
    private fun assertNoUnfinishedPlacements() {
        val files = NoteContentFileStore(fixture.context)
        assertEquals("staging directories", emptyList<String>(), files.noteStagingRoot().list().orEmpty().toList())
        val marked = files.noteDirectoryIds().filter { File(files.noteDir(it), com.lavacrafter.notes.data.NoteDirStaging.MARKER_NAME).exists() }
        assertEquals("note directories with the marker", emptyList<Long>(), marked)
    }

    /**
     * Pages in order with their kind, the ink ids on each page as a document session loads them (real
     * Ink) and as the stored pages hold them, and image counts per page. The second set keeps the key
     * `legacyInk`, which older builds' [prepare] write and this build's [assertAfterRestart] compares.
     */
    private fun content(noteId: Long, branchId: String = branch): JSONObject = runBlocking {
        val repository = NoteContentRepository(fixture.context, StrokeManager())
        val pages = repository.loadPageContents(noteId, branchId).sortedBy { it.pageIndex }
        val stored = fixture.strokeData(noteId, branchId).groupBy({ it.pageId }, { it.id })
        val session = repository.openDocumentSession(noteId, branchId)
        val states = try {
            session.updateDemand(DocumentPageDemand("smoke", pages.map { it.pageId }.toSet(),
                motion = DocumentViewportMotion.PowerSaver, adjacentPageCount = 0)).states
        } finally {
            session.close()
        }
        val array = JSONArray()
        pages.forEach { page ->
            val ready = states[page.pageId] as? DocumentPageState.Ready
                ?: error("page ${page.pageId} of note $noteId is ${states[page.pageId]}")
            array.put(JSONObject()
                .put("kind", page.pageKind.name)
                .put("pdfSource", page.background.pdfSourcePageIndex ?: -1)
                .put("ink", JSONArray(ready.snapshot.strokes.map { it.id }.sorted()))
                .put("legacyInk", JSONArray(stored[page.pageId].orEmpty().sorted()))
                .put("images", ready.snapshot.imageObjects.size))
        }
        JSONObject().put("pages", array)
    }

    /** Content without stroke ids, which a copied page renumbers. */
    private fun shape(content: JSONObject): String {
        val pages = content.getJSONArray("pages")
        return (0 until pages.length()).joinToString { index ->
            val page = pages.getJSONObject(index)
            "${page.getString("kind")}/${page.getInt("pdfSource")}/ink=${page.getJSONArray("ink").length()}" +
                "/legacy=${page.getJSONArray("legacyInk").length()}/images=${page.getInt("images")}"
        }
    }

    private fun waitPages(noteId: Long, step: String, condition: (List<Long>) -> Boolean) {
        try {
            composeRule.waitUntil(15_000L) { condition(pageIds(noteId)) }
        } catch (timeout: Throwable) {
            screenshot("failed")
            throw AssertionError("$step: pages now ${pageIds(noteId)}", timeout)
        }
    }

    private fun pageIds(noteId: Long): List<Long> = runBlocking {
        NoteContentRepository(fixture.context, StrokeManager()).loadPageContents(noteId, branch)
            .sortedBy { it.pageIndex }.map { it.pageId }
    }

    private fun thumbnail(pageId: Long) = composeRule.onNodeWithTag("page-thumbnail:$pageId").also {
        composeRule.onNodeWithTag("pages-list").performScrollToNode(hasTestTag("page-thumbnail:$pageId"))
    }

    private fun pageAction(pageId: Long, action: String) {
        // The list is lazy: a page outside the visible part has no thumbnail until it is scrolled to.
        try {
            composeRule.waitUntil(10_000L) { runCatching { thumbnail(pageId) }.isSuccess }
        } catch (timeout: Throwable) {
            screenshot("failed-$action")
            throw AssertionError("$action: no thumbnail for page $pageId", timeout)
        }
        composeRule.onNodeWithTag("page-thumbnail:$pageId").performTouchInput { longClick() }
        composeRule.waitUntil(5_000L) { composeRule.onAllNodesWithTag("lava-menu-item:$action").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("lava-menu-item:$action").performClick()
    }

    private fun openNote(noteId: Long) {
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag("library-entry:note:$noteId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library-entry:note:$noteId").performClick()
        composeRule.waitUntil(30_000L) {
            composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(text(R.string.canvas_note_loading)).fetchSemanticsNodes().isEmpty()
        }
    }

    private data class ScreenRect(val left: Float, val top: Float, val width: Float, val height: Float)

    private fun canvasScreenBounds(): ScreenRect {
        val bounds = composeRule.onAllNodesWithTag("canvas-surface").fetchSemanticsNodes().first().boundsInWindow
        val origin = IntArray(2)
        composeRule.runOnUiThread { composeRule.activity.window.decorView.getLocationOnScreen(origin) }
        return ScreenRect(bounds.left + origin[0], bounds.top + origin[1], bounds.width, bounds.height)
    }

    private fun injectStylus(points: List<Offset>) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = SystemClock.uptimeMillis()
        val sampled = buildList {
            add(points.first())
            points.zipWithNext().forEach { (a, b) ->
                for (step in 1..12) add(Offset(a.x + (b.x - a.x) * step / 12f, a.y + (b.y - a.y) * step / 12f))
            }
        }
        sampled.forEachIndexed { index, point ->
            val action = when (index) {
                0 -> MotionEvent.ACTION_DOWN
                sampled.lastIndex -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }
            val coordinates = MotionEvent.PointerCoords().apply {
                x = point.x; y = point.y
                pressure = if (action == MotionEvent.ACTION_UP) 0f else 0.7f
                size = 0.1f
            }
            val event = MotionEvent.obtain(downTime, downTime + index * 12L, action, 1, arrayOf(properties), arrayOf(coordinates),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
            assertTrue(automation.injectInputEvent(event, true))
            event.recycle()
        }
        SystemClock.sleep(200L)
    }

    private fun pdf(pages: Int): File {
        val file = File(fixture.context.cacheDir, "smoke-$pages.pdf")
        val document = PdfDocument()
        try {
            repeat(pages) { index ->
                val page = document.startPage(PdfDocument.PageInfo.Builder(612, 792, index + 1).create())
                page.canvas.drawColor(Color.WHITE)
                page.canvas.drawText("Smoke ${index + 1}", 80f, 120f, android.graphics.Paint().apply { textSize = 48f })
                document.finishPage(page)
            }
            file.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
        return file
    }

    private fun png(): File {
        val file = File(fixture.context.cacheDir, "smoke.png")
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.BLUE)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return file
    }

    private fun screenshot(name: String) {
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        File(fixture.context.filesDir, "test-artifacts/storage-smoke-$name.png").apply { parentFile!!.mkdirs() }
            .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun text(resourceId: Int): String = composeRule.activity.getString(resourceId)
}
