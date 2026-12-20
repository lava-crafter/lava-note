// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.tasks

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.R
import com.lavacrafter.notes.SettingsViewModel
import com.lavacrafter.notes.app.*
import com.lavacrafter.notes.tasks.domain.*
import com.lavacrafter.notes.tasks.editor.*
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File

/** Host-driven real-entry acceptance; force-stop between prepare/assert, without clearing app data. */
class TaskEditorProcessRecoveryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val args get() = InstrumentationRegistry.getArguments()
    private val token get() = requireNotNull(args.getString("draftRunId")).also { require(it.matches(Regex("[a-zA-Z0-9-]{1,80}"))) }
    private val metadata get() = File(context.noBackupFilesDir, "phase4-process-$token.fixture")
    private val source get() = "# Markdown raw 📝\n\n- [x] retained\n".repeat(30)
    private lateinit var container: AppContainer
    private lateinit var nav: AppNavigator
    private val entryOwners = mutableMapOf<AppKey, androidx.lifecycle.ViewModelStoreOwner>()
    private fun text(id: Int) = compose.activity.getString(id)
    private fun fixture() = Json.parseToJsonElement(metadata.readText()).jsonObject
    private fun field(key: String) = fixture().getValue(key).jsonPrimitive.content
    private fun browser() = ViewModelProvider(entryOwners.getValue(AppKey.Tasks), container.viewModelFactory)[TasksViewModel::class.java]
    private fun editor(): TaskEditorViewModel {
        val request = requireNotNull(browser().state.value.session.editor)
        return ViewModelProvider(entryOwners.getValue(AppKey.Tasks), container.viewModelFactory.taskEditorFactory(request))[
            "task-editor:${request.sessionId}", TaskEditorViewModel::class.java]
    }
    private fun launchNormalEntry() {
        compose.setContent {
            MaterialTheme {
                nav = rememberAppNavigator()
                val provider = ViewModelProvider(compose.activity, container.viewModelFactory)
                Box(Modifier.fillMaxSize().testTag("phase4-app")) {
                    AppNavHost(nav, LavaWindowClass.Compact, provider[SettingsViewModel::class.java],
                        provider[WorkspaceViewModel::class.java], container, emptySet(), { _, _ -> }, {}, { _, _ -> },
                        entryOwners = entryOwners)
                }
            }
        }
        compose.runOnUiThread { compose.activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        compose.waitForIdle()
        compose.onNodeWithTag("phase4-app").performTouchInput { swipeRight(startX = 1f, endX = width * .75f) }
        compose.onNodeWithText(text(R.string.task_entry_title)).performClick()
        compose.waitUntil(15_000) { nav.current == AppKey.Tasks && AppKey.Tasks in entryOwners && !browser().state.value.loading }
    }
    private fun openNew() {
        compose.onNodeWithTag("task-new").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("task-editor-title").fetchSemanticsNodes().isNotEmpty() && editor().state.value.session != null }
    }
    private fun openExisting(id: String) {
        compose.onNodeWithTag("task-card-$id").performScrollTo().performClick()
        compose.waitUntil(15_000) { editor().state.value.session != null &&
            (compose.onAllNodesWithTag("task-detail-title").fetchSemanticsNodes().isNotEmpty() || compose.onAllNodesWithTag("task-editor-title").fetchSemanticsNodes().isNotEmpty()) }
        if (!editor().state.value.editing) compose.onNodeWithTag("task-editor-edit").performClick()
    }
    private fun close() {
        compose.onNodeWithText(text(R.string.task_editor_close)).performScrollTo().performClick()
        compose.waitUntil(15_000) { browser().state.value.session.editor == null }
    }
    private fun editInvalid(description: String) {
        // Invalid first, so intermediate UI input cannot become a formal autosave.
        compose.onNodeWithTag("task-editor-title").performTextClearance()
        compose.onNodeWithTag("task-editor-date").performScrollTo().performTextReplacement("2026-")
        compose.onNodeWithTag("task-editor-time").performScrollTo().performTextReplacement("unapplied")
        compose.onNodeWithTag("task-editor-description").performScrollTo().performTextReplacement(description)
    }
    @Test fun prepareDraftBeforeHostTerminatesProcess() = runBlocking {
        assumeTrue(args.getString("draftRecoveryStep") == "prepare")
        container = AppContainer(context)
        val previous = container.taskViewPreferences.values.first()
        val board = container.taskRepository.createBoard("Recovery $token", TaskScopes.tags("status"))
        val id = container.taskRepository.create(NewTask("Process recovery baseline $token"), board)
        metadata.writeText(buildJsonObject {
            put("board", board); put("task", id); put("preferences", Json.encodeToString(previous))
        }.toString())
        container.taskViewPreferences.selectBoard(board)
        launchNormalEntry()
        openExisting(id)
        editInvalid(source)
        close()
        // Leaving the real tasks route must retain the draft too.
        compose.onNodeWithTag("task-back").performClick()
        compose.waitUntil(15_000) { nav.current != AppKey.Tasks }
        compose.onNodeWithTag("phase4-app").performTouchInput { swipeRight(startX = 1f, endX = width * .75f) }
        compose.onNodeWithText(text(R.string.task_entry_title)).performClick()
        compose.waitUntil(15_000) { nav.current == AppKey.Tasks && AppKey.Tasks in entryOwners && !browser().state.value.loading }
        openExisting(id)
        assertEquals(source, editor().state.value.session!!.value.description)
        close()
        openNew()
        editInvalid("new $source")
        val session = editor().state.value.session!!
        metadata.writeText(JsonObject(fixture() + mapOf("creation" to JsonPrimitive(session.creationId), "session" to JsonPrimitive(session.sessionId))).toString())
        close()
        openNew()
        assertEquals(session.creationId, editor().state.value.session!!.creationId)
        assertEquals("new $source", editor().state.value.session!!.value.description)
        compose.onNodeWithTag("task-editor-save").assertDoesNotExist()
        assertEquals("Process recovery baseline $token", container.taskRepository.snapshot().tasks.getValue(id).title)
        compose.onNodeWithTag("task-editor-save-status").performScrollTo().assertIsDisplayed()
        val screenshots = File(context.getExternalFilesDir(null), "ui-phase4").apply { mkdirs() }
        check(androidx.test.uiautomator.UiDevice.getInstance(instrumentation).takeScreenshot(File(screenshots, "draft-retained.png")))
        // Also exercise ON_STOP while the recovered editor is open.
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        instrumentation.sendStatus(0, android.os.Bundle().apply {
            putString("stream", "PHASE3_DRAFT_PREPARED pid=${android.os.Process.myPid()} entry=normal new=${session.creationId}\n")
        })
    }
    @Test fun assertDraftAfterHostRestartsProcess() = runBlocking {
        assumeTrue(args.getString("draftRecoveryStep") == "assert")
        assertTrue(metadata.exists())
        container = AppContainer(context)
        launchNormalEntry()
        openNew()
        val restored = editor().state.value.session!!
        assertEquals(field("creation"), restored.creationId)
        assertEquals("new $source", restored.value.description)
        assertEquals("2026-", restored.value.dueDateInput)
        assertEquals("unapplied", restored.value.dueTimeInput)
        assertNotEquals("Normal entry must supply a fresh navigation request", field("session"), browser().state.value.session.editor!!.sessionId)
        compose.onNodeWithTag("task-editor-time").performScrollTo().performTextClearance()
        compose.onNodeWithTag("task-editor-date").performScrollTo().performTextReplacement("2026-10-20")
        compose.onNodeWithTag("task-editor-title").performScrollTo().performTextInput("Created once $token")
        compose.waitUntil(15_000) { !editor().state.value.dirty && !editor().state.value.saving }
        assertEquals(field("creation"), editor().state.value.session!!.taskId)
        close()
        val id = field("task")
        openExisting(id)
        assertEquals(source, editor().state.value.session!!.value.description)
        assertEquals("", editor().state.value.session!!.value.title)
        compose.onNodeWithTag("task-editor-time").performScrollTo().performTextClearance()
        compose.onNodeWithTag("task-editor-date").performScrollTo().performTextClearance()
        compose.onNodeWithTag("task-editor-title").performScrollTo().performTextInput("Recovered task $token")
        close() // Immediate close flushes without waiting for the debounce.
        assertEquals("Recovered task $token", container.taskRepository.snapshot().tasks.getValue(id).title)
        openExisting(id)
        compose.onNodeWithTag("task-editor-title").assertTextContains("Recovered task $token")
        assertEquals(source, editor().state.value.session!!.value.description)
        close()
        openNew()
        assertEquals("", editor().state.value.session!!.value.title)
        assertEquals("", editor().state.value.session!!.value.description)
        val blankId = editor().state.value.session!!.creationId
        close()
        assertFalse(blankId in container.taskRepository.snapshot().tasks)
        assertEquals(2, container.taskRepository.snapshot().memberships.count { it.boardId == field("board") })
        instrumentation.sendStatus(0, android.os.Bundle().apply {
            putString("stream", "PHASE3_DRAFT_RECOVERED pid=${android.os.Process.myPid()} entry=normal\n")
        })
    }
    @Test fun cleanupFailedDraftRecovery() = runBlocking {
        assumeTrue(args.getString("draftRecoveryStep") == "cleanup")
        if (!metadata.exists()) return@runBlocking
        container = AppContainer(context)
        val repo = container.taskRepository
        val drafts = container.taskDraftStore
        listOfNotNull(fixture()["task"]?.jsonPrimitive?.content, fixture()["creation"]?.jsonPrimitive?.content).forEach { id ->
            drafts.recover(id, null, null)?.let { drafts.clear(it.sessionId, Long.MAX_VALUE) }
            repo.snapshot().tasks[id]?.let {
                check(it.title.contains(token)) { "Refusing to clean unrelated task $id" }
                if (it.deletedAtUtcMillis == null) repo.delete(setOf(id))
                repo.permanentlyDelete(setOf(id))
            }
        }
        drafts.recover(null, field("board"), null)?.let { drafts.clear(it.sessionId, Long.MAX_VALUE) }
        repo.snapshot().boards[field("board")]?.let { check(it.name == "Recovery $token"); repo.deleteBoard(it.id) }
        val previous = Json.decodeFromString<TaskViewPreferences>(field("preferences"))
        previous.selectedBoardId?.let { container.taskViewPreferences.selectBoard(it) }
        metadata.delete()
    }
}
